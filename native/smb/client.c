// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
#include "client.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#include "smb2.h"
#include "libsmb2.h"
#include "libsmb2-raw.h"
#include "smb2-errors.h"

/* Of the answers to one listing: a server can go on for ever (F135). */
#define MAX_LISTING_BYTES (64 * 1024 * 1024)
/* Of what client_list gives. The app takes more than four times as much for it, and takes 64 MB at the most (B915). */
#define MAX_ENTRIES_BYTES (16 * 1024 * 1024)
#define LISTING_PIECE 65536
#define MAX_NAME 1024
#define MAX_READ (1024 * 1024)

struct client {
    pthread_mutex_t lock;
    pthread_cond_t changed;
    /* Only with the lock. libsmb2 isn't for several threads, and its callbacks come from the thread that serves it. */
    struct smb2_context *smb2;
    struct op *ops;
    int reads; /* under way */
    int64_t heard, heard_at; /* how many times, and when last */
    bool stopped, broken;
    bool connected; /* it took the connection at least */
    bool freeing;
    pthread_t thread;
    int wake[2];
};

struct file {
    struct client *c;
    struct smb2fh *fh;
    int reads; /* that libsmb2 hasn't answered: it writes in [fh] when it does */
    bool stopped, left;
};

enum kind { CONNECT, LIST, OPEN, READ, CLOSE };

/* One call to libsmb2. It outlives whoever waits for it: libsmb2 writes in it until it calls back. */
struct op {
    struct client *c;
    struct op *next, **prev;
    enum kind kind;
    bool done, left;
    int result;
    struct smb2fh *fh;   /* OPEN */
    struct file *file;   /* READ */
    uint8_t *bytes;      /* READ and LIST: the caller's once done */
    struct {
        smb2_file_id id;
        int most, n;
        size_t length, room, received;
        size_t taken; /* as [length], with what is left out (B915) */
        int64_t first_at; /* when the first of them came; 0: not yet */
        int quiet_ms;
        bool some;
    } list;
};

/* [status]: of NT. */
static int reason(uint32_t status)
{
    switch (status) {
    case SMB2_STATUS_LOGON_FAILURE: case SMB2_STATUS_WRONG_PASSWORD: case SMB2_STATUS_NO_SUCH_USER: case SMB2_STATUS_ACCOUNT_RESTRICTION:
    case SMB2_STATUS_INVALID_LOGON_HOURS: case SMB2_STATUS_PASSWORD_EXPIRED: case SMB2_STATUS_PASSWORD_MUST_CHANGE:
    case SMB2_STATUS_ACCOUNT_DISABLED: case SMB2_STATUS_ACCOUNT_EXPIRED: case SMB2_STATUS_ACCOUNT_LOCKED_OUT:
    case SMB2_STATUS_LOGON_TYPE_NOT_GRANTED: return SMB_SIGN_IN;
    case SMB2_STATUS_BAD_NETWORK_NAME: case SMB2_STATUS_BAD_NETWORK_PATH: case SMB2_STATUS_NO_SUCH_FILE: case SMB2_STATUS_NOT_A_DIRECTORY:
    case SMB2_STATUS_OBJECT_NAME_NOT_FOUND: case SMB2_STATUS_OBJECT_PATH_NOT_FOUND: case SMB2_STATUS_OBJECT_NAME_INVALID:
    case SMB2_STATUS_OBJECT_PATH_INVALID: case SMB2_STATUS_OBJECT_PATH_SYNTAX_BAD: case SMB2_STATUS_FILE_IS_A_DIRECTORY: return SMB_NOT_FOUND;
    case SMB2_STATUS_ACCESS_DENIED: case SMB2_STATUS_NETWORK_ACCESS_DENIED: return SMB_NO_PERMISSION;
    case SMB2_STATUS_SHUTDOWN: case SMB2_STATUS_CANCELLED: case SMB2_STATUS_NETWORK_NAME_DELETED: case SMB2_STATUS_USER_SESSION_DELETED: return SMB_UNREACHABLE;
    default: return SMB_FAILED;
    }
}

static void op_free(struct op *op)
{
    *op->prev = op->next;
    if (op->next) op->next->prev = op->prev;
    free(op->bytes);
    free(op);
}

static struct op *op_new(struct client *c, enum kind kind)
{
    struct op *op = calloc(1, sizeof(*op));
    if (!op) return NULL;
    op->c = c;
    op->kind = kind;
    op->next = c->ops;
    op->prev = &c->ops;
    if (c->ops) c->ops->prev = &op->next;
    c->ops = op;
    return op;
}

static void ended(struct op *op, int result)
{
    op->result = result;
    op->done = true;
    pthread_cond_broadcast(&op->c->changed);
    if (op->left) op_free(op);
}

static void closed(struct smb2_context *smb2, int status, void *data, void *private_data) { ended(private_data, 0); }

/* Nobody waits for it. If it can't be sent, what is open goes with the connection. */
static void close_later(struct client *c, struct smb2fh *fh)
{
    struct op *op = c->freeing || c->broken ? NULL : op_new(c, CLOSE);
    if (!op) return;
    op->left = true;
    if (smb2_close_async(c->smb2, fh, closed, op) < 0) op_free(op);
}

/*
 * A server may refuse guests its signature or its encryption, or fail to prove its own: libsmb2 says EACCES and no status. What
 * hangs up, or answers with something else, before there is a version is one of SMB 1's time.
 */
static int connect_reason(struct client *c, int error)
{
    uint32_t status = (uint32_t)smb2_get_nterror(c->smb2);
    if (!c->connected) return SMB_UNREACHABLE;
    if (!smb2_get_dialect(c->smb2)) return status == SMB2_STATUS_SHUTDOWN && c->stopped ? SMB_UNREACHABLE : SMB_REFUSED;
    if (status) return reason(status);
    return error == -EACCES ? SMB_SIGN_IN : SMB_UNREACHABLE;
}

static void connected(struct smb2_context *smb2, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    ended(op, status ? connect_reason(op->c, status) : 0);
}

static void opened(struct smb2_context *smb2, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    if (status || !data) return ended(op, op->c->freeing ? SMB_UNREACHABLE : reason((uint32_t)smb2_get_nterror(smb2)));
    if (op->left) close_later(op->c, data);
    else op->fh = data;
    ended(op, 0);
}

static void let_go(struct file *f)
{
    if (!f->left || f->reads) return;
    close_later(f->c, f->fh);
    free(f);
}

static void was_read(struct smb2_context *smb2, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    struct file *f = op->file;
    op->c->reads--;
    f->reads--;
    ended(op, status >= 0 ? status : op->c->freeing ? SMB_UNREACHABLE : reason((uint32_t)smb2_get_nterror(smb2)));
    let_go(f);
}

/* Listing: its own requests, as libsmb2's opendir takes all that a server sends before it says anything. */

static uint32_t number(const uint8_t *from, int bytes)
{
    uint32_t value = 0;
    while (bytes--) value = value << 8 | from[bytes];
    return value;
}

static void put(uint8_t **to, uint64_t value, int bytes)
{
    for (int i = bytes - 1; i >= 0; i--) *(*to)++ = (uint8_t)(value >> (8 * i));
}

/* The name in UTF-8, in [to] of MAX_NAME. Its length, or 0 if it can't be shown or asked for (F135). */
static size_t name_of(const uint8_t *from, size_t units, uint8_t *to)
{
    size_t n = 0;
    for (size_t i = 0; i < units; i++) {
        uint32_t c = number(from + 2 * i, 2);
        if (c >= 0xd800 && c < 0xe000) {
            uint32_t low = ++i < units ? number(from + 2 * i, 2) : 0;
            if (c >= 0xdc00 || low < 0xdc00 || low >= 0xe000) return 0;
            c = 0x10000 + ((c - 0xd800) << 10) + (low - 0xdc00);
        }
        if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || n + 4 > MAX_NAME) return 0;
        if (c < 0x80) to[n++] = (uint8_t)c;
        else if (c < 0x800) { to[n++] = (uint8_t)(0xc0 | c >> 6); to[n++] = (uint8_t)(0x80 | (c & 0x3f)); }
        else if (c < 0x10000) { to[n++] = (uint8_t)(0xe0 | c >> 12); to[n++] = (uint8_t)(0x80 | (c >> 6 & 0x3f)); to[n++] = (uint8_t)(0x80 | (c & 0x3f)); }
        else { to[n++] = (uint8_t)(0xf0 | c >> 18); to[n++] = (uint8_t)(0x80 | (c >> 12 & 0x3f)); to[n++] = (uint8_t)(0x80 | (c >> 6 & 0x3f)); to[n++] = (uint8_t)(0x80 | (c & 0x3f)); }
    }
    if ((n == 1 && to[0] == '.') || (n == 2 && to[0] == '.' && to[1] == '.')) return 0;
    return n;
}

/* A link the server doesn't follow itself, or something that is no file (F137). The server follows its own mount points. */
static bool special(uint32_t attributes, uint32_t tag)
{
    if (!(attributes & SMB2_FILE_ATTRIBUTE_REPARSE_POINT)) return false;
    switch (tag) {
    case SMB2_REPARSE_TAG_SYMLINK: case SMB2_REPARSE_TAG_LX_SYMLINK: case SMB2_REPARSE_TAG_NFS: case SMB2_REPARSE_TAG_AF_UNIX:
    case SMB2_REPARSE_TAG_LX_FIFO: case SMB2_REPARSE_TAG_LX_CHR: case SMB2_REPARSE_TAG_LX_BLK: return true;
    default: return false;
    }
}

/* 1970 in seconds since 1601, from where Windows counts. */
#define UNIX_EPOCH 11644473600ULL

/* FileIdFullDirectoryInformation (MS-FSCC 2.4.18): 80 bytes and the name. False if it isn't that. */
static bool add_entries(struct op *op, const uint8_t *from, size_t length)
{
    for (;;) {
        if (length < 80) return false;
        uint32_t next = number(from, 4), attributes = number(from + 56, 4), name_bytes = number(from + 60, 4);
        uint64_t size = (uint64_t)number(from + 44, 4) << 32 | number(from + 40, 4);
        uint64_t changed = ((uint64_t)number(from + 28, 4) << 32 | number(from + 24, 4)) / 10000000;
        if (name_bytes > length - 80 || name_bytes % 2) return false;
        uint8_t name[MAX_NAME];
        size_t n = special(attributes, number(from + 64, 4)) ? 0 : name_of(from + 80, name_bytes / 2, name);
        op->list.taken += 19 + name_bytes / 2;
        if (n && op->list.n < op->list.most) {
            if (op->list.room - op->list.length < 19 + n) {
                size_t room = op->list.room * 2 + 19 + MAX_NAME;
                uint8_t *more = realloc(op->bytes, room);
                if (!more) return false;
                op->bytes = more;
                op->list.room = room;
            }
            uint8_t *to = op->bytes + op->list.length;
            put(&to, attributes & SMB2_FILE_ATTRIBUTE_DIRECTORY ? 1 : 0, 1);
            put(&to, size > INT64_MAX ? UINT64_MAX : size, 8);
            put(&to, changed > UNIX_EPOCH ? changed - UNIX_EPOCH : 0, 8);
            put(&to, n, 2);
            memcpy(to, name, n);
            op->list.length += 19 + n;
            op->list.n++;
            if (name[0] != '.') op->list.some = true;
        }
        if (!next) return true;
        if (next < 80 || next > length) return false;
        from += next;
        length -= next;
    }
}

static void listed(struct op *op, int result)
{
    struct client *c = op->c;
    struct op *close = c->freeing || c->broken ? NULL : op_new(c, CLOSE);
    if (close) {
        close->left = true;
        struct smb2_close_request request = { 0 };
        memcpy(request.file_id, op->list.id, SMB2_FD_SIZE);
        struct smb2_pdu *pdu = smb2_cmd_close_async(c->smb2, &request, closed, close);
        if (pdu) smb2_queue_pdu(c->smb2, pdu);
        else op_free(close);
    }
    ended(op, result);
}

/* The first of them is here: who waits has less time from now on, so it is woken (see ends). */
static void begun(struct op *op)
{
    if (op->list.first_at) return;
    op->list.first_at = op->c->heard_at;
    pthread_cond_broadcast(&op->c->changed);
}

static void ask_entries(struct op *op);

static void entries(struct smb2_context *smb2, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    struct smb2_query_directory_reply *reply = data;
    if ((uint32_t)status == SMB2_STATUS_NO_MORE_FILES || (uint32_t)status == SMB2_STATUS_NO_SUCH_FILE) return listed(op, 0);
    if (status) return listed(op, reason((uint32_t)status));
    if (op->left) return listed(op, SMB_UNREACHABLE);
    if (!reply || !reply->output_buffer || reply->output_buffer_length > LISTING_PIECE) return listed(op, SMB_FAILED);
    begun(op);
    op->list.received += reply->output_buffer_length;
    if (op->list.received > MAX_LISTING_BYTES || op->list.taken > MAX_ENTRIES_BYTES) return listed(op, SMB_TOO_LARGE);
    if (!add_entries(op, reply->output_buffer, reply->output_buffer_length)) return listed(op, SMB_FAILED);
    if (op->list.n >= op->list.most) return listed(op, 0);
    ask_entries(op);
}

static void ask_entries(struct op *op)
{
    struct smb2_query_directory_request request = {
        .file_information_class = SMB2_FILE_ID_FULL_DIRECTORY_INFORMATION, .output_buffer_length = LISTING_PIECE, .name = "*",
    };
    memcpy(request.file_id, op->list.id, SMB2_FD_SIZE);
    struct smb2_pdu *pdu = smb2_cmd_query_directory_async(op->c->smb2, &request, entries, op);
    if (pdu) smb2_queue_pdu(op->c->smb2, pdu);
    else listed(op, SMB_FAILED);
}

static void folder_opened(struct smb2_context *smb2, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    struct smb2_create_reply *reply = data;
    if (status || !reply) return ended(op, reason((uint32_t)status));
    memcpy(op->list.id, reply->file_id, SMB2_FD_SIZE);
    if (op->left) return listed(op, SMB_UNREACHABLE);
    ask_entries(op);
}

static int64_t now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static void *serve(void *arg)
{
    struct client *c = arg;
    pthread_mutex_lock(&c->lock);
    while (!c->stopped && !c->broken) {
        /* Without a socket yet, or any more, only the pipe is waited for. */
        struct pollfd fds[2] = {
            { .fd = smb2_get_fd(c->smb2), .events = (short)smb2_which_events(c->smb2) },
            { .fd = c->wake[0], .events = POLLIN },
        };
        pthread_mutex_unlock(&c->lock);
        int n = poll(fds, 2, 1000);
        char drained[64];
        if (n > 0 && fds[1].revents) while (read(c->wake[0], drained, sizeof(drained)) > 0) { }
        pthread_mutex_lock(&c->lock);
        if (c->stopped) break;
        if (n <= 0 || !fds[0].revents) continue;
        if (fds[0].revents & POLLIN) { c->heard++; c->heard_at = now_ms(); }
        struct sockaddr_storage peer;
        socklen_t length = sizeof(peer);
        if (!c->connected && !getpeername(fds[0].fd, (struct sockaddr *)&peer, &length)) c->connected = true;
        if (fds[0].revents & POLLNVAL || smb2_service(c->smb2, fds[0].revents) < 0) {
            c->broken = true;
            pthread_cond_broadcast(&c->changed);
        }
    }
    pthread_mutex_unlock(&c->lock);
    return NULL;
}

/* With the lock held. */
static void wake(struct client *c)
{
    char one = 1;
    if (write(c->wake[1], &one, 1) < 0) { /* full: it is awake already */ }
}

/* After the thread, if there was one. */
static void discard(struct client *c)
{
    c->freeing = true;
    /* It calls back what was under way, as shut down, and frees what was open. */
    if (c->smb2) smb2_destroy_context(c->smb2);
    while (c->ops) op_free(c->ops);
    close(c->wake[0]);
    close(c->wake[1]);
    pthread_cond_destroy(&c->changed);
    pthread_mutex_destroy(&c->lock);
    free(c);
}

static void wait_until(struct client *c, int64_t deadline)
{
    int64_t left = deadline - now_ms();
    if (left <= 0) return;
#ifdef __APPLE__
    struct timespec t = { .tv_sec = left / 1000, .tv_nsec = left % 1000 * 1000000 };
    pthread_cond_timedwait_relative_np(&c->changed, &c->lock, &t);
#else
    struct timespec t = { .tv_sec = deadline / 1000, .tv_nsec = deadline % 1000 * 1000000 };
    pthread_cond_timedwait(&c->changed, &c->lock, &t);
#endif
}

/* When what waits for [op] gives up. A listing that has begun has less, and once it has brought a file or a folder goes on while the server sends (F136). */
static int64_t ends(const struct op *op, int64_t deadline)
{
    if (op->kind != LIST || !op->list.first_at) return deadline;
    return (op->list.some ? op->c->heard_at : op->list.first_at) + op->list.quiet_ms;
}

/*
 * With the lock held. [sent]: whether libsmb2 took the call. Below 0, a reason, and then the op is no longer the caller's; from 0 on
 * it is libsmb2's result, and op_free is the caller's to call.
 */
static int wait_for(struct op *op, bool sent, int64_t deadline, const bool *stopped)
{
    struct client *c = op->c;
    if (!sent && !op->done) {
        op_free(op);
        return c->broken ? SMB_UNREACHABLE : SMB_FAILED;
    }
    wake(c);
    while (!op->done && !c->stopped && !c->broken && !(stopped && *stopped) && now_ms() < ends(op, deadline)) wait_until(c, ends(op, deadline));
    if (!op->done) {
        /* A connection that ended without a word before there was a version: see connect_reason. */
        int result = c->broken && op->kind == CONNECT ? connect_reason(c, 0) : SMB_UNREACHABLE;
        op->left = true;
        /* A server that says nothing: whatever else waits for it would wait in vain. */
        if (!c->stopped && !(stopped && *stopped)) { c->broken = true; wake(c); pthread_cond_broadcast(&c->changed); }
        return result;
    }
    int result = op->result;
    if (result < 0) op_free(op);
    return result == SMB_FAILED && c->broken ? SMB_UNREACHABLE : result;
}

static bool usable(struct client *c) { return !c->stopped && !c->broken; }

static bool set_up(struct client *c)
{
    for (int i = 0; i < 2; i++)
        if (fcntl(c->wake[i], F_SETFL, O_NONBLOCK) || fcntl(c->wake[i], F_SETFD, FD_CLOEXEC)) return false;
    c->smb2 = smb2_init_context();
    return c->smb2 && !pthread_create(&c->thread, NULL, serve, c);
}

int client_open(const char *server, const char *share, const char *user, const char *password, const char *domain, int version, int timeout_ms, struct client **out)
{
    int64_t deadline = now_ms() + timeout_ms;
    struct client *c = calloc(1, sizeof(*c));
    if (!c) return SMB_FAILED;
    if (pipe(c->wake)) { free(c); return SMB_FAILED; }
    pthread_condattr_t attributes;
    pthread_condattr_init(&attributes);
#ifndef __APPLE__
    pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
#endif
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->changed, &attributes);
    pthread_condattr_destroy(&attributes);

    pthread_mutex_lock(&c->lock);
    if (!set_up(c)) {
        pthread_mutex_unlock(&c->lock);
        discard(c);
        return SMB_FAILED;
    }
    /* Signing and encryption are left as libsmb2 has them: only what the server requires (F132). It never sends the password itself. */
    smb2_set_version(c->smb2, (enum smb2_negotiate_version)version);
    smb2_set_authentication(c->smb2, SMB2_SEC_NTLMSSP);
    smb2_set_user(c->smb2, user);
    smb2_set_password(c->smb2, password);
    smb2_set_domain(c->smb2, domain);

    struct op *op = op_new(c, CONNECT);
    int result = op ? wait_for(op, smb2_connect_share_async(c->smb2, server, share, user, connected, op) >= 0, deadline, NULL) : SMB_FAILED;
    if (op && result >= 0) op_free(op);
    pthread_mutex_unlock(&c->lock);
    if (result < 0) {
        client_stop(c);
        client_free(c);
        return result;
    }
    *out = c;
    return 0;
}

void client_stop(struct client *c)
{
    pthread_mutex_lock(&c->lock);
    c->stopped = true;
    wake(c);
    pthread_cond_broadcast(&c->changed);
    pthread_mutex_unlock(&c->lock);
}

int64_t client_heard(struct client *c)
{
    pthread_mutex_lock(&c->lock);
    int64_t heard = c->heard;
    pthread_mutex_unlock(&c->lock);
    return heard;
}

void client_free(struct client *c)
{
    pthread_join(c->thread, NULL);
    discard(c);
}

int client_list(struct client *c, const char *path, int most, int first_ms, int timeout_ms, uint8_t **out, size_t *length)
{
    int64_t deadline = now_ms() + first_ms;
    pthread_mutex_lock(&c->lock);
    struct op *op = usable(c) ? op_new(c, LIST) : NULL;
    int result = SMB_UNREACHABLE;
    if (op) {
        op->list.most = most;
        op->list.quiet_ms = timeout_ms;
        struct smb2_create_request request = {
            .requested_oplock_level = SMB2_OPLOCK_LEVEL_NONE, .impersonation_level = SMB2_IMPERSONATION_IMPERSONATION,
            .desired_access = SMB2_FILE_LIST_DIRECTORY | SMB2_FILE_READ_ATTRIBUTES, .file_attributes = SMB2_FILE_ATTRIBUTE_DIRECTORY,
            .share_access = SMB2_FILE_SHARE_READ | SMB2_FILE_SHARE_WRITE | SMB2_FILE_SHARE_DELETE, .create_disposition = SMB2_FILE_OPEN,
            .create_options = SMB2_FILE_DIRECTORY_FILE, .name = path,
        };
        struct smb2_pdu *pdu = smb2_cmd_create_async(c->smb2, &request, folder_opened, op);
        if (pdu) smb2_queue_pdu(c->smb2, pdu);
        result = wait_for(op, pdu != NULL, deadline, NULL);
        if (result >= 0) {
            *out = op->bytes;
            *length = op->list.length;
            op->bytes = NULL;
            op_free(op);
        }
    }
    pthread_mutex_unlock(&c->lock);
    return result;
}

int file_open(struct client *c, const char *path, int timeout_ms, struct file **out, int64_t *size)
{
    int64_t deadline = now_ms() + timeout_ms;
    struct file *f = calloc(1, sizeof(*f));
    if (!f) return SMB_FAILED;
    f->c = c;
    pthread_mutex_lock(&c->lock);
    struct op *op = usable(c) ? op_new(c, OPEN) : NULL;
    int result = op ? wait_for(op, smb2_open_async(c->smb2, path, O_RDONLY, opened, op) >= 0, deadline, NULL) : SMB_UNREACHABLE;
    if (result >= 0) {
        f->fh = op->fh;
        op_free(op);
        /* What opening it said. */
        uint64_t end = 0;
        if (smb2_lseek(c->smb2, f->fh, 0, SEEK_END, &end) < 0 || end > INT64_MAX) {
            result = SMB_FAILED;
            close_later(c, f->fh);
        }
        *size = (int64_t)end;
    }
    pthread_mutex_unlock(&c->lock);
    if (result < 0) { free(f); return result; }
    *out = f;
    return 0;
}

int file_read(struct file *f, int64_t position, int length, int timeout_ms, uint8_t **out)
{
    int64_t deadline = now_ms() + timeout_ms;
    struct client *c = f->c;
    if (position < 0 || length <= 0) return SMB_FAILED;
    if (length > MAX_READ) length = MAX_READ;
    pthread_mutex_lock(&c->lock);
    int result;
    bool again;
    do {
        again = false;
        if (!usable(c) || f->stopped) { result = SMB_UNREACHABLE; break; }
        struct op *op = op_new(c, READ);
        if (op) op->bytes = malloc((size_t)length);
        if (!op || !op->bytes) {
            if (op) op_free(op);
            result = SMB_FAILED;
            break;
        }
        op->file = f;
        /* The server gives each client so many bytes at a time: with other reads under way libsmb2 may have none left, and asks for 0. */
        bool alone = !c->reads;
        c->reads++;
        f->reads++;
        /* It asks for as much as the server gives at a time. */
        bool sent = smb2_pread_async(c->smb2, f->fh, op->bytes, (uint32_t)length, (uint64_t)position, was_read, op) >= 0;
        if (!sent && !op->done) { c->reads--; f->reads--; }
        result = wait_for(op, sent, deadline, &f->stopped);
        if (result < 0) break;
        if (result > length) result = SMB_FAILED;
        else if (result > 0) { *out = op->bytes; op->bytes = NULL; }
        else again = !alone && now_ms() < deadline;
        op_free(op);
    } while (again);
    pthread_mutex_unlock(&c->lock);
    return result;
}

void file_stop(struct file *f)
{
    pthread_mutex_lock(&f->c->lock);
    f->stopped = true;
    pthread_cond_broadcast(&f->c->changed);
    pthread_mutex_unlock(&f->c->lock);
}

void file_free(struct file *f)
{
    struct client *c = f->c;
    pthread_mutex_lock(&c->lock);
    f->left = true;
    let_go(f);
    wake(c);
    pthread_mutex_unlock(&c->lock);
}
