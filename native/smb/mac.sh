#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# SmbServerTest against real servers (replayer-standard's testservers), with this same code built for the Mac:
#   REPLAYER_SMB_TEST=<host>:<port> native/smb/mac.sh
# It proves the wrapper, libsmb2 and the Kotlin on top of them, not the Android libraries themselves.
set -eu
cd "$(dirname "$0")/../.."
: "${REPLAYER_SMB_TEST:?<host>:<port>}"
export REPLAYER_SMB_TEST REPLAYER_SMB_NATIVE="$PWD/app/build/smb/mac"
./gradlew -q :app:ndkSmb # fetches and checks libsmb2's source
smb=app/build/smb/libsmb2
jdk="${JAVA_HOME:-$(/usr/libexec/java_home)}"
mkdir -p "$REPLAYER_SMB_NATIVE"
cc -shared -O2 -w -o "$REPLAYER_SMB_NATIVE/libreplayer_smb.dylib" -DHAVE_CONFIG_H '-D_U_=__attribute__((unused))' -Inative/smb \
    -I$smb/include -I$smb/include/smb2 -I$smb/lib -I"$jdk/include" -I"$jdk/include/darwin" ${CC_EXTRA:-} \
    native/smb/client.c native/smb/jni.c $(ls $smb/lib/*.c | grep -v krb5-wrapper)
./gradlew :app:testDebugUnitTest --rerun --tests '*SmbServerTest'
