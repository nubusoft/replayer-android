# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# FFmpeg for libmpv-android, built again: the version, options and libraries of libmpv-android 1.1.0's own build
# (buildscripts/scripts/ffmpeg.sh there), with FFmpeg 9.0.3 instead of 9.0.2, the filters that measure the sound (astats)
# and mix it down to stereo (pan, alimiter),
# the Dolby Digital and Dolby Digital Plus encoders with Replayer's own way to them (ddp.c) and italics.patch. Its libmpv.so stays: it takes any FFmpeg of the same major versions. Run by build.sh.
#
# Everything is pinned: the image by digest, its packages by Debian's snapshot of that day, the NDK and the sources by SHA-256.
FROM debian:trixie-20261218-slim@sha256:110eb7328fd5fe79e6ffe98b9049db1d444f645f6978f5b3575aefdf998d4dea AS build
RUN rm /etc/apt/sources.list.d/* \
 && printf 'deb [check-valid-until=no] http://snapshot.debian.org/archive/%s main\n' \
        'debian/20261218T000000Z trixie' 'debian/20261218T000000Z trixie-updates' 'debian-security/20261218T000000Z trixie-security' > /etc/apt/sources.list \
 && apt-get update && apt-get install -y --no-install-recommends bzip2 gcc git libc6-dev make meson nasm ninja-build patch perl pkgconf python3 unzip xz-utils
WORKDIR /src
# The NDK of app/build.gradle.kts (30.0.16248370, checked against the SHA-1 of Google's repository2-3.xml).
ADD --checksum=sha256:753611f410d002cfcd3f3dc2ef49aad532089d3180b436c060a90bf0fcb64df2 https://dl.google.com/android/repository/android-ndk-r30-linux.zip ./
ADD --checksum=sha256:ca9648b3add91f598ae8fecdddc18d8e58adc210efff22fd14a3ed39664aa7da https://ffmpeg.org/releases/ffmpeg-9.0.3.tar.xz ./
ADD --checksum=sha256:a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6 https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.7/mbedtls-3.6.7.tar.bz2 ./
ADD --checksum=sha256:686616b7c69eb88d44459391ab25cac13b6647a3b288835c5784e71c1514a5c5 https://downloads.videolan.org/pub/videolan/dav1d/1.5.4/dav1d-1.5.4.tar.xz ./
ADD --checksum=sha256:98087fd181d9070724f3fbc65c7377db03038eb92bd882374daff44940138821 https://download.gnome.org/sources/libxml2/2.15/libxml2-2.15.4.tar.xz ./
RUN unzip -q android-ndk-r30-linux.zip && rm android-ndk-r30-linux.zip && for t in *.tar.*; do tar -xf "$t" && rm "$t"; done
COPY italics.patch ./
RUN patch -d ffmpeg-9.0.3 -p1 < italics.patch
COPY abi.sh ddp.c ./
# No network from here on.
RUN --network=none ./abi.sh arm64-v8a aarch64-linux-android26 aarch64 armv8-a
RUN --network=none ./abi.sh armeabi-v7a armv7a-linux-androideabi26 arm armv7-a -mfpu=neon -mcpu=cortex-a8
RUN --network=none ./abi.sh x86_64 x86_64-linux-android26 x86_64 generic

FROM scratch
COPY --from=build /out /
