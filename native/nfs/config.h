// SPDX-License-Identifier: GPL-3.0-or-later OR LGPL-2.1-or-later
// Copyright the Replayer authors
/* What libnfs's CMake checks would find on Android API 24, written by hand: the build has no CMake. Without HAVE_LIBKRB5,
 * HAVE_TLS, HAVE_RDMA, HAVE_NFS4_2 and HAVE_MULTITHREADING on purpose: none is used, and client.c gives libnfs one thread. */
#define HAVE_ARPA_INET_H 1
#define HAVE_CLOCK_MONOTONIC 1
#define HAVE_INTTYPES_H 1
#define HAVE_NETDB_H 1
#define HAVE_NETINET_IN_H 1
#define HAVE_NETINET_TCP_H 1
#define HAVE_NET_IF_H 1
#define HAVE_POLL_H 1
#define HAVE_PWD_H 1
#define HAVE_SIGNAL_H 1
#define HAVE_SOCKADDR_STORAGE 1
#define HAVE_STDINT_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRINGS_H 1
#define HAVE_STRING_H 1
#define HAVE_SYS_IOCTL_H 1
#define HAVE_SYS_SOCKET_H 1
#define HAVE_SYS_STATVFS_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_SYS_UIO_H 1
#define HAVE_UNISTD_H 1
#define HAVE_UTIME_H 1
#ifdef __APPLE__ /* the same code on the Mac, for NfsServerTest (mac.sh) */
#define HAVE_SOCKADDR_LEN 1
#define HAVE_SYS_FILIO_H 1
#define HAVE_SYS_SOCKIO_H 1
#else
#define HAVE_CLOCK_GETTIME 1 /* and its CLOCK_MONOTONIC_COARSE */
#define HAVE_SO_BINDTODEVICE 1
#define HAVE_STRUCT_STAT_ST_MTIM_TV_NSEC 1
#define HAVE_SYS_SYSMACROS_H 1
#define HAVE_SYS_VFS_H 1
#endif
