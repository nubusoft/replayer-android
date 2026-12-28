#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# NfsServerTest against real servers (replayer-standard's testservers), with this same code built for the Mac:
#   REPLAYER_NFS_TEST=<host>:<NFS port>:<mount port> native/nfs/mac.sh
# It proves the wrapper, libnfs and the Kotlin on top of them, not the Android libraries themselves.
set -eu
cd "$(dirname "$0")/../.."
: "${REPLAYER_NFS_TEST:?<host>:<NFS port>:<mount port>}"
export REPLAYER_NFS_TEST REPLAYER_NFS_NATIVE="$PWD/app/build/nfs/mac"
./gradlew -q :app:ndkNfs # fetches and checks libnfs's source
nfs=app/build/nfs/libnfs
jdk="${JAVA_HOME:-$(/usr/libexec/java_home)}"
mkdir -p "$REPLAYER_NFS_NATIVE"
cc -shared -O2 -w -o "$REPLAYER_NFS_NATIVE/libreplayer_nfs.dylib" -DHAVE_CONFIG_H '-D_U_=__attribute__((unused))' -Inative/nfs \
    -I$nfs/include -I$nfs/include/nfsc -I$nfs/mount -I$nfs/nfs -I$nfs/nfs4 -I$nfs/nlm -I$nfs/nsm -I$nfs/portmap -I$nfs/rquota \
    -I"$jdk/include" -I"$jdk/include/darwin" native/nfs/client.c native/nfs/jni.c \
    $(ls $nfs/lib/*.c $nfs/mount/*.c $nfs/nfs/*.c $nfs/nfs4/*.c $nfs/nlm/*.c $nfs/nsm/*.c $nfs/portmap/*.c $nfs/rquota/*.c \
        | grep -v -e krb5-wrapper -e rdma -e multithreading)
./gradlew :app:testDebugUnitTest --tests '*NfsServerTest'
