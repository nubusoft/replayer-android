// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
/* One connection to an NFS server on top of libnfs's asynchronous API, for several threads at once and never for longer than asked. */
#ifndef REPLAYER_NFS_CLIENT_H
#define REPLAYER_NFS_CLIENT_H
#include <stddef.h>
#include <stdint.h>

/* What is said of a failure. NfsNative (Nfs.kt) has the same numbers. */
enum {
    NFS_UNREACHABLE = -1, /* no connection, no answer in time, or closed */
    NFS_NOT_FOUND = -2,
    NFS_NO_PERMISSION = -3,
    NFS_REFUSED = -4,     /* the server is there but doesn't take the call: another version, or this client */
    NFS_FAILED = -5,
    NFS_TOO_LARGE = -7,   /* more in the folder than there is room for */
};

struct client;
struct file;

/* Mounts [path] of the numeric address [server]. [version] 3 or 4. [mount_port] 0: version 3 asks the port mapper. */
int client_open(const char *server, int port, int mount_port, int version, const char *path, int timeout_ms, struct client **out);
/* Every call under way, and any later one, ends with NFS_UNREACHABLE. */
void client_stop(struct client *c);
/* Only once stopped, with no call under way and no file left. */
void client_free(struct client *c);
/* Grows each time that the server sends something. */
int64_t client_heard(struct client *c);

/*
 * Up to [most] entries as `kind (1 folder, 0 file), size (8 bytes, big endian, -1 unknown), last change
 * (8, seconds since 1970, 0 unknown), length (2), name`, which the caller frees.
 * [first_ms]: until the first of them, as the server's disks may be waking up. [timeout_ms]: from there until there is one whose name
 * doesn't start with a dot, which the app leaves out, and then from the last that the server sent (F136).
 */
int client_list(struct client *c, const char *path, int most, int first_ms, int timeout_ms, uint8_t **out, size_t *length);

int file_open(struct client *c, const char *path, int timeout_ms, struct file **out, int64_t *size);
/* The bytes read, [length] at most, 0 at the end. They are in [*out], which the caller frees. */
int file_read(struct file *f, int64_t position, int length, int timeout_ms, uint8_t **out);
/* As client_stop, for the read of this file. */
void file_stop(struct file *f);
/* Only with no read under way. */
void file_free(struct file *f);
#endif
