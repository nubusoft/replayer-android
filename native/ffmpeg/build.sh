#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Builds the FFmpeg that goes in the app with libmpv (Dockerfile) into native/ffmpeg/out, which is outside git. Needs Docker, and
# about 5 GB and half an hour on an ARM Mac. The app's build takes those files only if they are the ones in SHA256SUMS; after a change
# here on purpose, write it again: (cd native/ffmpeg/out && shasum -a 256 */*.so) > native/ffmpeg/SHA256SUMS
set -eu
cd "$(dirname "$0")"
docker build --platform linux/amd64 --output type=local,dest=out .
if [ -f SHA256SUMS ]; then cd out && shasum -a 256 -c ../SHA256SUMS; fi
