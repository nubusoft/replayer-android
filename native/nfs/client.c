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
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "libnfs.h"
#include "libnfs-raw.h"
#include "libnfs-raw-nfs.h"
#include "libnfs-raw-nfs4.h"

/* What nfs_get_fh gives, which libnfs's public headers only name. */
struct nfs_fh { int len; char *val; };

/* Of the answers to one listing: a server can go on for ever (F135). */
#define MAX_LISTING_BYTES (64 * 1024 * 1024)
/* Of what client_list gives. The app takes more than four times as much for it, and takes 64 MB at the most (B915). */
#define MAX_ENTRIES_BYTES (16 * 1024 * 1024)
#define MAX_NAME 1024
#define MAX_READ (1024 * 1024)
#define LISTING_PIECE 65536
#define MAX_DEPTH 256

struct client {
    pthread_mutex_t lock;
    pthread_cond_t changed;
    /* Only with the lock. libnfs isn't for several threads, and its callbacks come from the thread that serves it. */
    struct nfs_context *nfs;
    struct op *ops;
    int64_t received; /* the answers so far, without what was read of the files */
    int64_t heard, heard_at; /* how many times, and when last */
    int version;
    char *root; /* what is mounted */
    bool stopped, broken;
    pthread_t thread;
    int wake[2];
};

struct file {
    struct client *c;
    struct nfsfh *fh;
    bool stopped;
};

enum kind { MOUNT, LIST, OPEN, STAT, READ, CLOSE };

/* One call to libnfs. It outlives whoever waits for it: libnfs writes in it until it calls back. */
struct op {
    struct client *c;
    struct op *next, **prev;
    enum kind kind;
    bool done, left;
    int result;
    bool said; /* [result] is a reason already, not libnfs's */
    int64_t received; /* LIST: the client's when it began */
    struct {
        char *path; /* from what is mounted */
        char folder[NFS3_FHSIZE]; /* version 3 */
        int folder_length;
        uint64_t cookie;
        char verifier[8];
        uint8_t *bytes;
        int most, n;
        size_t length, room;
        size_t taken; /* as [length], with what is left out (B915) */
        int64_t first_at; /* when the first of them came; 0: not yet */
        int quiet_ms;
        bool some, whole; /* whole: libnfs's opendir reads it, and says nothing until it has it all */
    } list;
    union {
        struct nfsfh *fh;
        struct { uint64_t mode, size; } stat;
        uint8_t *bytes;
    } got;
};

static int reason(int error)
{
    switch (-error) {
    case ENOENT: case ENOTDIR: case EISDIR: case ESTALE: case ENAMETOOLONG: return NFS_NOT_FOUND;
    case EACCES: case EPERM: return NFS_NO_PERMISSION;
    /* A timeout or a cancelled call, and an RPC that failed: if the connection is still there, the server turned it down. */
    case EINTR: return NFS_UNREACHABLE;
    case EFAULT: return NFS_REFUSED;
    default: return NFS_FAILED;
    }
}

static void op_free(struct op *op)
{
    *op->prev = op->next;
    if (op->next) op->next->prev = op->prev;
    if (op->kind == READ) free(op->got.bytes);
    free(op->list.path);
    free(op->list.bytes);
    free(op);
}

static struct op *op_new(struct client *c, enum kind kind)
{
    struct op *op = calloc(1, sizeof(*op));
    if (!op) return NULL;
    op->c = c;
    op->kind = kind;
    op->received = c->received;
    op->next = c->ops;
    op->prev = &c->ops;
    if (c->ops) c->ops->prev = &op->next;
    c->ops = op;
    return op;
}

static void called_back(int result, struct nfs_context *nfs, void *data, void *private_data);

static void close_later(struct client *c, struct nfsfh *fh)
{
    struct op *op = op_new(c, CLOSE);
    if (!op) return;
    op->left = true;
    /* It takes the file with it even if it fails. */
    if (nfs_close_async(c->nfs, fh, called_back, op) < 0) op_free(op);
}

static void called_back(int result, struct nfs_context *nfs, void *data, void *private_data)
{
    struct op *op = private_data;
    struct client *c = op->c;
    op->result = result;
    if (result >= 0) switch (op->kind) {
    case OPEN: op->got.fh = data; break;
    case STAT:
        op->got.stat.mode = ((struct nfs_stat_64 *)data)->nfs_mode;
        op->got.stat.size = ((struct nfs_stat_64 *)data)->nfs_size;
        break;
    case READ: c->received -= result; break;
    default: break;
    }
    if (!op->left) {
        op->done = true;
        pthread_cond_broadcast(&c->changed);
        return;
    }
    if (result >= 0 && op->kind == OPEN) close_later(c, op->got.fh);
    op_free(op);
}

static int64_t now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

/*
 * Listing: its own requests, as libnfs's opendir says nothing until it has all of a folder, and then whether there is anything to show
 * can't be known in time (F136). Whatever they don't solve (a link in the way, a server without READDIRPLUS, an entry it says nothing of)
 * is left to opendir, from the start.
 */

static void put(uint8_t **to, uint64_t value, int bytes)
{
    for (int i = bytes - 1; i >= 0; i--) *(*to)++ = (uint8_t)(value >> (8 * i));
}

/* Whether the name can be shown and asked for (F135). */
static bool usable_name(const char *name, size_t n)
{
    if (!n || n > MAX_NAME || (name[0] == '.' && (n == 1 || (n == 2 && name[1] == '.')))) return false;
    for (size_t i = 0; i < n; i++)
        if ((unsigned char)name[i] < 0x20 || name[i] == 0x7f || name[i] == '/') return false;
    return true;
}

/* [real]: a file or a folder; anything else is left out, and so is a name that can't be used, but they count. 0, or a reason. */
static int add_entry(struct op *op, const char *name, size_t n, bool real, bool folder, uint64_t size, int64_t changed)
{
    if (op->list.n >= op->list.most) return 0;
    op->list.taken += 19 + n;
    if (op->list.taken > MAX_ENTRIES_BYTES) return NFS_TOO_LARGE;
    if (!real || !usable_name(name, n)) return 0;
    if (op->list.room - op->list.length < 19 + n) {
        size_t room = op->list.room * 2 + 19 + MAX_NAME;
        uint8_t *more = realloc(op->list.bytes, room);
        if (!more) return NFS_FAILED;
        op->list.bytes = more;
        op->list.room = room;
    }
    uint8_t *to = op->list.bytes + op->list.length;
    put(&to, folder, 1);
    put(&to, size > INT64_MAX ? UINT64_MAX : size, 8);
    put(&to, changed > 0 ? (uint64_t)changed : 0, 8);
    put(&to, n, 2);
    memcpy(to, name, n);
    op->list.length += 19 + n;
    op->list.n++;
    if (name[0] != '.') op->list.some = true;
    return 0;
}

static void ended(struct op *op, int result)
{
    op->result = result;
    op->done = true;
    pthread_cond_broadcast(&op->c->changed);
    if (op->left) op_free(op);
}

/* [result]: 0, or a reason. */
static void listed(struct op *op, int result)
{
    op->said = true;
    ended(op, result);
}

static void folder_read(int result, struct nfs_context *nfs, void *data, void *private_data)
{
    struct op *op = private_data;
    if (result < 0) return ended(op, result);
    struct nfsdirent *e;
    result = 0;
    /* [type] isn't always set by libnfs; [mode] is. */
    while (!op->left && !result && (e = nfs_readdir(nfs, data))) {
        size_t n = strnlen(e->name, MAX_NAME + 1);
        result = add_entry(op, e->name, n, S_ISDIR(e->mode) || S_ISREG(e->mode), S_ISDIR(e->mode), e->size, e->mtime.tv_sec);
    }
    nfs_closedir(nfs, data);
    listed(op, result);
}

/* By libnfs. */
static void read_folder(struct op *op)
{
    op->list.whole = true;
    op->list.n = 0;
    op->list.length = 0;
    op->list.taken = 0;
    if (nfs_opendir_async(op->c->nfs, op->list.path, folder_read, op) < 0 && !op->done) listed(op, NFS_FAILED);
}

/* The first of them is here: who waits has less time from now on, so it is woken (see ends). */
static void begun(struct op *op)
{
    if (op->list.first_at) return;
    op->list.first_at = op->c->heard_at;
    pthread_cond_broadcast(&op->c->changed);
}

static bool ask_entries(struct op *op);

/* After each answer. [last]: the cookie of its last entry. */
static void next_entries(struct op *op, int result, bool end, uint64_t last)
{
    if (result) return listed(op, result);
    if (end || op->list.n >= op->list.most) return listed(op, 0);
    /* The same again, for ever. */
    if (last == op->list.cookie) return listed(op, NFS_FAILED);
    op->list.cookie = last;
    if (!ask_entries(op)) listed(op, NFS_FAILED);
}

/* Whether there is an answer to look at; if not, the op may be gone. */
static bool goes_on(struct op *op, int status)
{
    if (op->left || status == RPC_STATUS_CANCEL || status == RPC_STATUS_TIMEOUT) { listed(op, NFS_UNREACHABLE); return false; }
    if (status != RPC_STATUS_SUCCESS) { read_folder(op); return false; }
    return true;
}

static void entries3(struct rpc_context *rpc, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    if (!goes_on(op, status)) return;
    struct READDIRPLUS3res *reply = data;
    if (reply->status != NFS3_OK) return read_folder(op);
    struct READDIRPLUS3resok *ok = &reply->READDIRPLUS3res_u.resok;
    begun(op);
    uint64_t last = op->list.cookie;
    int result = 0;
    for (struct entryplus3 *e = ok->reply.entries; e && !result; e = e->nextentry) {
        last = e->cookie;
        size_t n = strnlen(e->name, MAX_NAME + 1);
        bool known = e->name_attributes.attributes_follow;
        if (!known && usable_name(e->name, n)) return read_folder(op);
        struct fattr3 *about = &e->name_attributes.post_op_attr_u.attributes;
        result = add_entry(op, e->name, n, known && (about->type == NF3DIR || about->type == NF3REG), about->type == NF3DIR, about->size, about->mtime.seconds);
    }
    memcpy(op->list.verifier, ok->cookieverf, sizeof(op->list.verifier));
    next_entries(op, result, ok->reply.eof, last);
}

/* Of version 4, in the order of their numbers, those that the server has. */
static const uint32_t ASKED[2] = { 1 << FATTR4_TYPE | 1 << FATTR4_SIZE, 1 << (FATTR4_TIME_MODIFY - 32) };

struct about { uint32_t type; uint64_t size; int64_t changed; };

static bool number(const attrlist4 *from, uint32_t *at, int bytes, uint64_t *value)
{
    if (from->attrlist4_len - *at < (uint32_t)bytes) return false;
    for (*value = 0; bytes--; (*at)++) *value = *value << 8 | (uint8_t)from->attrlist4_val[*at];
    return true;
}

/* False if it isn't what was asked for, or has no type. */
static bool about4(const struct fattr4 *from, struct about *about)
{
    uint32_t has[2] = { 0, 0 }, at = 0;
    for (uint32_t i = 0; i < from->attrmask.bitmap4_len; i++) {
        uint32_t some = from->attrmask.bitmap4_val[i];
        if (some & ~(i < 2 ? ASKED[i] : 0)) return false;
        if (i < 2) has[i] = some;
    }
    uint64_t type, changed = 0;
    about->size = UINT64_MAX;
    if (!(has[0] & 1 << FATTR4_TYPE) || !number(&from->attr_vals, &at, 4, &type)) return false;
    if (has[0] & 1 << FATTR4_SIZE && !number(&from->attr_vals, &at, 8, &about->size)) return false;
    if (has[1] && !number(&from->attr_vals, &at, 8, &changed)) return false;
    about->type = (uint32_t)type;
    about->changed = (int64_t)changed;
    return true;
}

static void entries4(struct rpc_context *rpc, int status, void *data, void *private_data)
{
    struct op *op = private_data;
    if (!goes_on(op, status)) return;
    struct COMPOUND4res *reply = data;
    uint32_t steps = reply->resarray.resarray_len;
    if (reply->status != NFS4_OK || !steps || reply->resarray.resarray_val[steps - 1].resop != OP_READDIR) return read_folder(op);
    struct READDIR4resok *ok = &reply->resarray.resarray_val[steps - 1].nfs_resop4_u.opreaddir.READDIR4res_u.resok4;
    begun(op);
    uint64_t last = op->list.cookie;
    int result = 0;
    for (struct entry4 *e = ok->reply.entries; e && !result; e = e->nextentry) {
        last = e->cookie;
        struct about about = { 0 };
        bool known = about4(&e->attrs, &about);
        if (!known && usable_name(e->name.utf8string_val, e->name.utf8string_len)) return read_folder(op);
        result = add_entry(op, e->name.utf8string_val, e->name.utf8string_len, known && (about.type == NF4DIR || about.type == NF4REG), about.type == NF4DIR, about.size, about.changed);
    }
    memcpy(op->list.verifier, ok->cookieverf, sizeof(op->list.verifier));
    next_entries(op, result, ok->reply.eof, last);
}

static bool ask_entries3(struct op *op)
{
    struct READDIRPLUS3args asked = { .cookie = op->list.cookie, .dircount = LISTING_PIECE, .maxcount = LISTING_PIECE };
    asked.dir.data.data_len = (uint32_t)op->list.folder_length;
    asked.dir.data.data_val = op->list.folder;
    memcpy(asked.cookieverf, op->list.verifier, sizeof(op->list.verifier));
    return rpc_nfs3_readdirplus_task(nfs_get_rpc_context(op->c->nfs), entries3, &asked, op);
}

/* From the server's root each time, as version 4 has no handle for a folder without another round trip. */
static bool ask_entries4(struct op *op)
{
    size_t room = strlen(op->c->root) + strlen(op->list.path) + 2;
    char *path = malloc(room), *rest = path, *part;
    struct nfs_argop4 *steps = calloc(MAX_DEPTH + 2, sizeof(*steps));
    bool sent = false;
    if (path && steps) {
        uint32_t n = 0;
        strcpy(path, op->c->root);
        strcat(path, "/");
        strcat(path, op->list.path);
        steps[n++].argop = OP_PUTROOTFH;
        while (n <= MAX_DEPTH && (part = strsep(&rest, "/"))) {
            if (!*part) continue;
            steps[n].argop = OP_LOOKUP;
            steps[n].nfs_argop4_u.oplookup.objname.utf8string_len = (uint32_t)strlen(part);
            steps[n++].nfs_argop4_u.oplookup.objname.utf8string_val = part;
        }
        steps[n].argop = OP_READDIR;
        struct READDIR4args *asked = &steps[n++].nfs_argop4_u.opreaddir;
        asked->cookie = op->list.cookie;
        memcpy(asked->cookieverf, op->list.verifier, sizeof(op->list.verifier));
        asked->dircount = asked->maxcount = LISTING_PIECE;
        asked->attr_request.bitmap4_len = 2;
        asked->attr_request.bitmap4_val = (uint32_t *)ASKED;
        struct COMPOUND4args all = { 0 };
        all.argarray.argarray_len = n;
        all.argarray.argarray_val = steps;
        sent = !rest && rpc_nfs4_compound_task(nfs_get_rpc_context(op->c->nfs), entries4, &all, op);
    }
    free(path);
    free(steps);
    return sent;
}

static bool ask_entries(struct op *op) { return op->c->version == 3 ? ask_entries3(op) : ask_entries4(op); }

static void folder_opened(int result, struct nfs_context *nfs, void *data, void *private_data)
{
    struct op *op = private_data;
    if (result >= 0) {
        struct nfs_fh *fh = nfs_get_fh(data);
        if (fh->len > 0 && fh->len <= NFS3_FHSIZE) memcpy(op->list.folder, fh->val, (size_t)(op->list.folder_length = fh->len));
        close_later(op->c, data);
    }
    if (op->left || result == -EINTR) return listed(op, NFS_UNREACHABLE);
    if (!op->list.folder_length || !ask_entries(op)) read_folder(op);
}

/* As libnfs's own calls: below 0 if it couldn't be asked. */
static int list(struct op *op)
{
    if (op->c->version == 3) return nfs_open_async(op->c->nfs, op->list.path, O_RDONLY, folder_opened, op);
    if (!ask_entries(op)) read_folder(op);
    return 0;
}

static void answered(struct rpc_context *rpc, struct rpc_pdu_stats *stats, void *private_data)
{
    struct client *c = private_data;
    if (stats->direction == REPLY) c->received += stats->size;
}

static bool lists_too_much(struct client *c)
{
    for (struct op *op = c->ops; op; op = op->next)
        if (op->kind == LIST && c->received - op->received > MAX_LISTING_BYTES) return true;
    return false;
}

static void *serve(void *arg)
{
    struct client *c = arg;
    pthread_mutex_lock(&c->lock);
    while (!c->stopped && !c->broken) {
        struct pollfd fds[2] = {
            { .fd = nfs_get_fd(c->nfs), .events = (short)nfs_which_events(c->nfs) },
            { .fd = c->wake[0], .events = POLLIN },
        };
        pthread_mutex_unlock(&c->lock);
        /* A second at most: libnfs counts its times and renews its lease when it is served. */
        int n = poll(fds, 2, 1000);
        char drained[64];
        if (n > 0 && fds[1].revents) while (read(c->wake[0], drained, sizeof(drained)) > 0) { }
        pthread_mutex_lock(&c->lock);
        if (c->stopped) break;
        int events = n > 0 ? fds[0].revents : 0;
        if (events & POLLIN) { c->heard++; c->heard_at = now_ms(); }
        if (events & POLLNVAL || nfs_service(c->nfs, events) < 0 || lists_too_much(c)) {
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
    /* It calls back what was under way, as cancelled. */
    if (c->nfs) nfs_destroy_context(c->nfs);
    while (c->ops) op_free(c->ops);
    close(c->wake[0]);
    close(c->wake[1]);
    pthread_cond_destroy(&c->changed);
    pthread_mutex_destroy(&c->lock);
    free(c->root);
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

/*
 * When what waits for [op] gives up. A listing that has begun has less, and once it has brought a file or a folder goes on while the
 * server sends, as does one that can't tell yet (F136).
 */
static int64_t ends(const struct op *op, int64_t deadline)
{
    if (op->kind != LIST) return deadline;
    int64_t quiet = op->c->heard_at + op->list.quiet_ms;
    if (op->list.some) return quiet;
    if (op->list.whole) return quiet > deadline ? quiet : deadline;
    return op->list.first_at ? op->list.first_at + op->list.quiet_ms : deadline;
}

/*
 * With the lock held. [sent] is what libnfs answered when the call was made. Below 0, a reason, and then the op is no longer the
 * caller's; from 0 on it is libnfs's result, and op_free is the caller's to call.
 */
static int wait_for(struct op *op, int sent, int64_t deadline, const bool *stopped)
{
    struct client *c = op->c;
    if (sent < 0 && !op->done) {
        op_free(op);
        /* Mounting fails like this only when there is no way to the address. */
        return c->broken || op->kind == MOUNT ? NFS_UNREACHABLE : NFS_FAILED;
    }
    wake(c);
    while (!op->done && !c->stopped && !c->broken && !(stopped && *stopped) && now_ms() < ends(op, deadline)) wait_until(c, ends(op, deadline));
    if (!op->done) {
        op->left = true;
        bool too_large = c->broken && op->kind == LIST && c->received - op->received > MAX_LISTING_BYTES;
        /* A server that says nothing: whatever else waits for it would wait in vain, and a listing can't be called off. */
        if (!c->stopped && !(stopped && *stopped)) { c->broken = true; wake(c); pthread_cond_broadcast(&c->changed); }
        return too_large ? NFS_TOO_LARGE : NFS_UNREACHABLE;
    }
    int result = op->result;
    if (result < 0) {
        if (!op->said) result = reason(result);
        /* It broke meanwhile. */
        if (c->broken && result != NFS_TOO_LARGE) result = NFS_UNREACHABLE;
        op_free(op);
        return result;
    }
    return result;
}

static bool usable(struct client *c) { return !c->stopped && !c->broken; }

static bool set_up(struct client *c, int version, const char *path)
{
    for (int i = 0; i < 2; i++)
        if (fcntl(c->wake[i], F_SETFL, O_NONBLOCK) || fcntl(c->wake[i], F_SETFD, FD_CLOEXEC)) return false;
    c->root = strdup(path);
    c->version = version;
    c->nfs = c->root ? nfs_init_context() : NULL;
    return c->nfs && !pthread_create(&c->thread, NULL, serve, c);
}

int client_open(const char *server, int port, int mount_port, int version, const char *path, int timeout_ms, struct client **out)
{
    int64_t deadline = now_ms() + timeout_ms;
    struct client *c = calloc(1, sizeof(*c));
    if (!c) return NFS_FAILED;
    if (pipe(c->wake)) { free(c); return NFS_FAILED; }
    pthread_condattr_t attributes;
    pthread_condattr_init(&attributes);
#ifndef __APPLE__
    pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
#endif
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->changed, &attributes);
    pthread_condattr_destroy(&attributes);

    pthread_mutex_lock(&c->lock);
    if (!set_up(c, version, path)) {
        pthread_mutex_unlock(&c->lock);
        discard(c);
        return NFS_FAILED;
    }
    nfs_set_version(c->nfs, version);
    nfs_set_nfsport(c->nfs, port);
    nfs_set_mountport(c->nfs, mount_port);
    nfs_set_readonly(c->nfs, 1);
    /* Ours are the ones that count: its own is for a whole message, however slowly it comes. */
    nfs_set_timeout(c->nfs, 0);
    /* A connection that breaks stays broken: Connections opens another. */
    nfs_set_autoreconnect(c->nfs, 0);
    nfs_set_retrans(c->nfs, 0);
    nfs_set_dircache(c->nfs, 0);
    /* With it, one export that refuses, inside another that doesn't, refuses both. */
    nfs_set_auto_traverse_mounts(c->nfs, 0);
    /* Of 8 KB otherwise: many round trips for a big folder. */
    nfs_set_readdir_max_buffer_size(c->nfs, LISTING_PIECE, LISTING_PIECE);
    rpc_set_stats_cb(nfs_get_rpc_context(c->nfs), answered, c);

    struct op *op = op_new(c, MOUNT);
    int result = op ? wait_for(op, nfs_mount_async(c->nfs, server, path, called_back, op), deadline, NULL) : NFS_FAILED;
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
    /* Whoever is still connecting is only told like this; the rest, when the context goes. */
    for (struct op *op = c->ops; op; op = op->next)
        if (op->kind == MOUNT) { nfs_service(c->nfs, -1); break; }
    discard(c);
}

int client_list(struct client *c, const char *path, int most, int first_ms, int timeout_ms, uint8_t **out, size_t *length)
{
    int64_t deadline = now_ms() + first_ms;
    int result = NFS_UNREACHABLE;
    pthread_mutex_lock(&c->lock);
    struct op *op = usable(c) ? op_new(c, LIST) : NULL;
    if (op) {
        op->list.path = strdup(path);
        op->list.most = most;
        op->list.quiet_ms = timeout_ms;
        result = wait_for(op, op->list.path ? list(op) : -ENOMEM, deadline, NULL);
        if (result >= 0) {
            /* By libnfs's opendir it is only known now. */
            if (op->list.whole && !op->list.some && now_ms() >= deadline) result = NFS_UNREACHABLE;
            else if (!(*out = op->list.bytes ? op->list.bytes : malloc(1))) result = NFS_FAILED;
            else { *length = op->list.length; op->list.bytes = NULL; }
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
    if (!f) return NFS_FAILED;
    f->c = c;
    pthread_mutex_lock(&c->lock);
    struct op *op = usable(c) ? op_new(c, OPEN) : NULL;
    int result = op ? wait_for(op, nfs_open_async(c->nfs, path, O_RDONLY, called_back, op), deadline, NULL) : NFS_UNREACHABLE;
    if (result >= 0) {
        f->fh = op->got.fh;
        op_free(op);
        op = usable(c) ? op_new(c, STAT) : NULL;
        result = op ? wait_for(op, nfs_fstat64_async(c->nfs, f->fh, called_back, op), deadline, NULL) : NFS_UNREACHABLE;
        if (result >= 0) {
            if (!S_ISREG(op->got.stat.mode)) result = NFS_NOT_FOUND;
            else if (op->got.stat.size > INT64_MAX) result = NFS_FAILED;
            else *size = (int64_t)op->got.stat.size;
            op_free(op);
        }
        if (result < 0) close_later(c, f->fh);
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
    if (position < 0 || length <= 0) return NFS_FAILED;
    pthread_mutex_lock(&c->lock);
    int result = NFS_UNREACHABLE;
    if (usable(c) && !f->stopped) {
        /* One message: what the server gives at a time. */
        size_t most = nfs_get_readmax(c->nfs);
        if (most == 0 || most > MAX_READ) most = MAX_READ;
        if ((size_t)length < most) most = (size_t)length;
        struct op *op = op_new(c, READ);
        if (op) op->got.bytes = malloc(most);
        if (!op || !op->got.bytes) {
            if (op) op_free(op);
            result = NFS_FAILED;
        } else {
            result = wait_for(op, nfs_pread_async(c->nfs, f->fh, op->got.bytes, most, (uint64_t)position, called_back, op), deadline, &f->stopped);
            if (result >= 0) {
                if ((size_t)result > most) result = NFS_FAILED;
                else { *out = op->got.bytes; op->got.bytes = NULL; }
                op_free(op);
            }
        }
    }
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
    pthread_mutex_lock(&f->c->lock);
    close_later(f->c, f->fh);
    wake(f->c);
    pthread_mutex_unlock(&f->c->lock);
    free(f);
}
