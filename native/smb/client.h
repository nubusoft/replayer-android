// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
/* One connection to an SMB server on top of libsmb2's asynchronous API, for several threads at once and never for longer than asked. */
#ifndef REPLAYER_SMB_CLIENT_H
#define REPLAYER_SMB_CLIENT_H
#include <stddef.h>
#include <stdint.h>

/* What is said of a failure. SmbNative (Smb.kt) has the same numbers. */
enum {
    SMB_UNREACHABLE = -1, /* no connection, no answer in time, or closed */
    SMB_NOT_FOUND = -2,
    SMB_NO_PERMISSION = -3,
    SMB_REFUSED = -4,     /* the server is there but doesn't speak this version */
    SMB_FAILED = -5,
    SMB_SIGN_IN = -6,
    SMB_TOO_LARGE = -7,   /* more in the folder than there is room for */
};

struct client;
struct file;

/*
 * Signs in and connects to [share]. [server]: a numeric address, with its port unless it is 445. [version]: libsmb2's, one or a range.
 */
int client_open(const char *server, const char *share, const char *user, const char *password, const char *domain, int version, int timeout_ms, struct client **out);
/* Every call under way, and any later one, ends with SMB_UNREACHABLE. */
void client_stop(struct client *c);
/* Only once stopped, with no call under way and no file left. */
void client_free(struct client *c);
/* Grows each time that the server sends something. */
int64_t client_heard(struct client *c);

/*
 * Paths are from the share, by `/`, without one at the start. Up to [most] entries as `kind (1 folder, 0 file), size (8 bytes, big
 * endian), last change (8, seconds since 1970, 0 unknown), length (2), name`, which the caller frees.
 * [first_ms]: until the first of them, as the server's disks may be waking up. [timeout_ms]: from there until there is one whose name
 * doesn't start with a dot, which the app leaves out, and then from the last that the server sent (F136).
 */
int client_list(struct client *c, const char *path, int most, int first_ms, int timeout_ms, uint8_t **out, size_t *length);

int file_open(struct client *c, const char *path, int timeout_ms, struct file **out, int64_t *size);
/* The bytes read, [length] at most, 0 at the end. They are in [*out], which the caller frees. */
int file_read(struct file *f, int64_t position, int length, int timeout_ms, uint8_t **out);
/* As client_stop, for the reads of this file. */
void file_stop(struct file *f);
/* Only with no read under way. */
void file_free(struct file *f);
#endif
