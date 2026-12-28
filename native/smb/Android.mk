# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Two libraries, as native/nfs: libsmb2 as it comes, unpatched, in a libsmb2.so of its own that anybody can replace with another build
# of it (LGPL-2.1, section 6), and Replayer's wrapper, which only links to it. LIBSMB2 is its source, unpacked by Gradle (the ndkSmb task).
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := smb2
# SMB2_CORE_SOURCES of its lib/CMakeLists.txt.
LOCAL_SRC_FILES := $(addprefix $(LIBSMB2)/lib/, \
    aes.c aes_reference.c aes_apple.c aes128ccm.c alloc.c asn1-ber.c compat.c errors.c hmac.c hmac-md5.c init.c \
    libsmb2.c md4c.c md5.c ntlmssp.c pdu.c quic.c smbdirect.c sha1.c sha224-256.c sha384-512.c smb2-cmd-cancel.c \
    smb2-cmd-close.c smb2-cmd-create.c smb2-cmd-echo.c smb2-cmd-error.c smb2-cmd-flush.c smb2-cmd-ioctl.c \
    smb2-cmd-lock.c smb2-cmd-logoff.c smb2-cmd-negotiate.c smb2-cmd-notify-change.c smb2-cmd-oplock-break.c \
    smb2-cmd-query-directory.c smb2-cmd-query-info.c smb2-cmd-read.c smb2-cmd-session-setup.c smb2-cmd-set-info.c \
    smb2-cmd-tree-connect.c smb2-cmd-tree-disconnect.c smb2-cmd-write.c smb2-data-file-info.c \
    smb2-data-filesystem-info.c smb2-data-security-descriptor.c smb2-data-reparse-point.c smb2-share-enum.c \
    smb3-seal.c smb2-signing.c socket.c spnego-wrapper.c sync.c timestamps.c unicode.c usha.c)
LOCAL_C_INCLUDES := $(LOCAL_PATH) $(addprefix $(LIBSMB2)/, include include/smb2 lib)
LOCAL_CFLAGS := -O2 -DHAVE_CONFIG_H -D_FILE_OFFSET_BITS=64 '-D_U_=__attribute__((unused))' -w
LOCAL_EXPORT_C_INCLUDES := $(addprefix $(LIBSMB2)/, include include/smb2)
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := replayer_smb
LOCAL_SRC_FILES := client.c jni.c
LOCAL_SHARED_LIBRARIES := smb2
LOCAL_CFLAGS := -O2 -Wall -Wextra -Wno-unused-parameter -Wno-missing-field-initializers -Werror -fvisibility=hidden
include $(BUILD_SHARED_LIBRARY)
