// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
// Dolby Digital Plus or Dolby Digital 5.1 for player/SurroundConverter.kt (standard B642): decoded 5.1 in, one frame of the codec out, by the
// libavcodec beside this library. Built with it (abi.sh), as it needs the headers of that very version.
#include <jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libswresample/swresample.h>
#include <string.h>

typedef struct Ddp {
    AVCodecContext *codec;
    SwrContext *resampler;
    AVFrame *frame;
    AVPacket *packet;
    int filled;  // samples of the frame that are there
} Ddp;

static void ddp_close(Ddp *d) {
    if (!d) return;
    avcodec_free_context(&d->codec);
    swr_free(&d->resampler);
    av_frame_free(&d->frame);
    av_packet_free(&d->packet);
    av_free(d);
}

// Null if it can't be: the caller then goes on without.
static Ddp *ddp_open(int plus, int in_rate, int out_rate, int bit_rate) {
    const AVCodec *encoder = avcodec_find_encoder(plus ? AV_CODEC_ID_EAC3 : AV_CODEC_ID_AC3);
    const AVChannelLayout layout = AV_CHANNEL_LAYOUT_5POINT1;
    Ddp *d = av_mallocz(sizeof *d);
    if (!d || !encoder) goto fail;
    d->codec = avcodec_alloc_context3(encoder);
    d->frame = av_frame_alloc();
    d->packet = av_packet_alloc();
    if (!d->codec || !d->frame || !d->packet) goto fail;
    d->codec->sample_rate = out_rate;
    d->codec->sample_fmt = AV_SAMPLE_FMT_FLTP;
    d->codec->bit_rate = bit_rate;
    d->codec->time_base = (AVRational){1, out_rate};
    d->codec->thread_count = 1;
    if (av_channel_layout_copy(&d->codec->ch_layout, &layout) < 0 || avcodec_open2(d->codec, encoder, NULL) < 0) goto fail;
    d->frame->format = AV_SAMPLE_FMT_FLTP;
    d->frame->sample_rate = out_rate;
    d->frame->nb_samples = d->codec->frame_size;
    if (av_channel_layout_copy(&d->frame->ch_layout, &layout) < 0 || av_frame_get_buffer(d->frame, 0) < 0) goto fail;
    // It also turns interleaved into planar, so it is there at the same rate too.
    if (swr_alloc_set_opts2(&d->resampler, &layout, AV_SAMPLE_FMT_FLTP, out_rate, &layout, AV_SAMPLE_FMT_FLT, in_rate, 0, NULL) < 0
        || swr_init(d->resampler) < 0) goto fail;
    return d;
fail:
    ddp_close(d);
    return NULL;
}

// Takes [frames] of interleaved float. The size of the frame of the codec put in [out], 0 if there is none yet, -1 if it failed.
// Never more than one: no more samples are taken from the resampler than one frame has room for, the rest wait in it.
static int ddp_encode(Ddp *d, const float *in, int frames, uint8_t *out, int room) {
    const uint8_t *from[] = {(const uint8_t *) in};
    uint8_t *to[6];
    if (av_frame_make_writable(d->frame) < 0) return -1;
    for (int c = 0; c < 6; c++) to[c] = d->frame->data[c] + d->filled * sizeof(float);
    int got = swr_convert(d->resampler, to, d->frame->nb_samples - d->filled, from, frames);
    if (got < 0) return -1;
    d->filled += got;
    if (d->filled < d->frame->nb_samples) return 0;
    d->filled = 0;
    if (avcodec_send_frame(d->codec, d->frame) < 0 || avcodec_receive_packet(d->codec, d->packet) < 0) return -1;
    int size = d->packet->size <= room ? d->packet->size : -1;
    if (size > 0) memcpy(out, d->packet->data, size);
    av_packet_unref(d->packet);
    return size;
}

JNIEXPORT jlong JNICALL Java_com_nubusoft_replayer_player_DolbyEncoder_open(JNIEnv *env, jobject self, jboolean plus, jint in_rate, jint out_rate, jint bit_rate) {
    return (jlong) (intptr_t) ddp_open(plus, in_rate, out_rate, bit_rate);
}

// Both buffers are direct and start at their first byte.
JNIEXPORT jint JNICALL Java_com_nubusoft_replayer_player_DolbyEncoder_encode(JNIEnv *env, jobject self, jlong ddp, jobject in, jint frames, jobject out) {
    const float *from = (*env)->GetDirectBufferAddress(env, in);
    uint8_t *to = (*env)->GetDirectBufferAddress(env, out);
    if (!from || !to || frames < 0 || (*env)->GetDirectBufferCapacity(env, in) < (jlong) frames * 6 * (jlong) sizeof(float)) return -1;
    return ddp_encode((Ddp *) (intptr_t) ddp, from, frames, to, (int) (*env)->GetDirectBufferCapacity(env, out));
}

JNIEXPORT void JNICALL Java_com_nubusoft_replayer_player_DolbyEncoder_close(JNIEnv *env, jobject self, jlong ddp) {
    ddp_close((Ddp *) (intptr_t) ddp);
}
