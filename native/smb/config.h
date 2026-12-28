// SPDX-License-Identifier: GPL-3.0-or-later OR LGPL-2.1-or-later
// Copyright the Replayer authors
/* What libsmb2's CMake checks would find on Android API 24, written by hand: the build has no CMake.
 * No Kerberos, no OpenSSL. */
#define CONFIGURE_OPTION_TCP_LINGER 1
#define HAVE_ARPA_INET_H 1
#define HAVE_DLFCN_H 1
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_LINGER 1
#define HAVE_NETDB_H 1
#define HAVE_NETINET_IN_H 1
#define HAVE_NETINET_TCP_H 1
#define HAVE_POLL_H 1
#define HAVE_SOCKADDR_STORAGE 1
#define HAVE_STDINT_H 1
#define HAVE_STDIO_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRINGS_H 1
#define HAVE_STRING_H 1
#define HAVE_SYS_ERRNO_H 1
#define HAVE_SYS_FCNTL_H 1
#define HAVE_SYS_IOCTL_H 1
#define HAVE_SYS_POLL_H 1
#define HAVE_SYS_SOCKET_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_SYS_UIO_H 1
#define HAVE_SYS_UNISTD_H 1
#define HAVE_TIME_H 1
#define HAVE_UNISTD_H 1
#define STDC_HEADERS 1
/* The random source of the NTLM challenge and the nonces; Android has it since API 21. */
#define HAVE_ARC4RANDOM_BUF 1
#ifdef __APPLE__ /* the same wrapper on the Mac: mac.sh */
#define HAVE_SOCKADDR_LEN 1
#endif
