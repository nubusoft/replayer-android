# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Two libraries: libnfs as it comes, unpatched, in a libnfs.so of its own that anybody can replace with another build of it
# (LGPL-2.1, section 6), and Replayer's wrapper, which only links to it. LIBNFS is its source, unpacked by Gradle (the buildNfs task).
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := nfs
# What its lib/CMakeLists.txt builds, without Kerberos, TLS and RDMA.
LOCAL_SRC_FILES := $(addprefix $(LIBNFS)/, \
    lib/init.c lib/libnfs.c lib/libnfs-sync.c lib/libnfs-zdr.c lib/nfs_v3.c lib/nfs_v4.c lib/pdu.c lib/socket.c \
    mount/mount.c mount/libnfs-raw-mount.c nfs/nfs.c nfs/nfsacl.c nfs/libnfs-raw-nfs.c nfs4/nfs4.c nfs4/libnfs-raw-nfs4.c \
    nlm/nlm.c nlm/libnfs-raw-nlm.c nsm/nsm.c nsm/libnfs-raw-nsm.c portmap/portmap.c portmap/libnfs-raw-portmap.c \
    rquota/rquota.c rquota/libnfs-raw-rquota.c)
LOCAL_C_INCLUDES := $(LOCAL_PATH) $(addprefix $(LIBNFS)/, include include/nfsc mount nfs nfs4 nlm nsm portmap rquota)
# -fmax-type-align: it reads the 64-bit numbers of an answer where they are, 4 bytes aligned, and 32-bit ARM ends the app if the
# compiler took them for aligned to 8.
LOCAL_CFLAGS := -O2 -fmax-type-align=4 -DHAVE_CONFIG_H '-D_U_=__attribute__((unused))' -w
LOCAL_EXPORT_C_INCLUDES := $(LOCAL_C_INCLUDES)
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := replayer_nfs
LOCAL_SRC_FILES := client.c jni.c
LOCAL_SHARED_LIBRARIES := nfs
LOCAL_CFLAGS := -O2 -Wall -Wextra -Wno-unused-parameter -Werror -fvisibility=hidden
include $(BUILD_SHARED_LIBRARY)
