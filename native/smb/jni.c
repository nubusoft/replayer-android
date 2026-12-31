// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
/* The native half of SmbNative (Smb.kt): nothing here but the crossing. */
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "client.h"

#define METHOD(type, name) JNIEXPORT type JNICALL Java_com_nubusoft_replayer_network_SmbNative_##name

/* A copy that ends in 0. Null without memory, or if it has a 0 inside. */
static char *text(JNIEnv *env, jbyteArray bytes)
{
    jsize n = (*env)->GetArrayLength(env, bytes);
    char *copy = calloc((size_t)n + 1, 1);
    if (!copy) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)copy);
    if (strlen(copy) != (size_t)n) { free(copy); return NULL; }
    return copy;
}

static void give(JNIEnv *env, jlongArray to, void *pointer, jlong second)
{
    jlong values[2] = { (jlong)(intptr_t)pointer, second };
    (*env)->SetLongArrayRegion(env, to, 0, (*env)->GetArrayLength(env, to), values);
}

METHOD(jint, open)(JNIEnv *env, jclass type, jbyteArray server, jbyteArray share, jbyteArray user, jbyteArray password, jbyteArray domain, jint version, jint timeout_ms, jlongArray out)
{
    char *texts[] = { text(env, server), text(env, share), text(env, user), text(env, password), text(env, domain) };
    struct client *c = NULL;
    int result = texts[0] && texts[1] && texts[2] && texts[3] && texts[4]
        ? client_open(texts[0], texts[1], texts[2], texts[3], texts[4], version, timeout_ms, &c) : SMB_FAILED;
    for (int i = 0; i < 5; i++) free(texts[i]);
    if (result >= 0) give(env, out, c, 0);
    return result;
}

METHOD(void, stop)(JNIEnv *env, jclass type, jlong client) { client_stop((struct client *)(intptr_t)client); }
METHOD(void, free)(JNIEnv *env, jclass type, jlong client) { client_free((struct client *)(intptr_t)client); }
METHOD(jlong, heard)(JNIEnv *env, jclass type, jlong client) { return client_heard((struct client *)(intptr_t)client); }

METHOD(jint, list)(JNIEnv *env, jclass type, jlong client, jbyteArray path, jint most, jint first_ms, jint timeout_ms, jobjectArray out)
{
    char *p = text(env, path);
    uint8_t *entries = NULL;
    size_t length = 0;
    int result = p ? client_list((struct client *)(intptr_t)client, p, most, first_ms, timeout_ms, &entries, &length) : SMB_FAILED;
    free(p);
    if (result >= 0) {
        jbyteArray array = (*env)->NewByteArray(env, (jsize)length);
        if (array) {
            (*env)->SetByteArrayRegion(env, array, 0, (jsize)length, (const jbyte *)entries);
            (*env)->SetObjectArrayElement(env, out, 0, array);
        }
    }
    free(entries);
    return result;
}

METHOD(jint, openFile)(JNIEnv *env, jclass type, jlong client, jbyteArray path, jint timeout_ms, jlongArray out)
{
    char *p = text(env, path);
    struct file *f = NULL;
    int64_t size = 0;
    int result = p ? file_open((struct client *)(intptr_t)client, p, timeout_ms, &f, &size) : SMB_FAILED;
    free(p);
    if (result >= 0) give(env, out, f, size);
    return result;
}

METHOD(jint, read)(JNIEnv *env, jclass type, jlong file, jlong position, jbyteArray to, jint offset, jint length, jint timeout_ms)
{
    uint8_t *bytes = NULL;
    int result = file_read((struct file *)(intptr_t)file, position, length, timeout_ms, &bytes);
    if (result > 0) (*env)->SetByteArrayRegion(env, to, offset, result, (const jbyte *)bytes);
    free(bytes);
    return result;
}

METHOD(void, stopFile)(JNIEnv *env, jclass type, jlong file) { file_stop((struct file *)(intptr_t)file); }
METHOD(void, freeFile)(JNIEnv *env, jclass type, jlong file) { file_free((struct file *)(intptr_t)file); }
