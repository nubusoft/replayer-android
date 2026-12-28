#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# In the container: FFmpeg and the libraries it carries for one ABI, into /out/<abi>.
set -euo pipefail
abi=$1 target=$2 arch=$3 cpu=$4
cflags="${*:5}"
export PATH="/src/$(echo android-ndk-r30*)/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
prefix=/build/$abi/prefix
mkdir -p "$prefix" "/out/$abi"
export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig"
cat > "$prefix/cross.txt" <<CROSS
[built-in options]
buildtype = 'release'
default_library = 'static'
wrap_mode = 'nodownload'
prefix = '$prefix'
libdir = 'lib'
[binaries]
c = '$target-clang'
cpp = '$target-clang++'
ar = 'llvm-ar'
nm = 'llvm-nm'
strip = 'llvm-strip'
pkg-config = 'pkg-config'
[host_machine]
system = 'android'
cpu_family = '$arch'
cpu = '${target%%-*}'
endian = 'little'
CROSS

# Built in its own folder, so each ABI has a copy.
cp -r mbedtls-3.6.7 "/build/$abi/mbedtls"
(
    cd "/build/$abi/mbedtls"
    # /dev/random blocks on kernels before 5.6 (libmpv-android does the same).
    ./scripts/config.py set MBEDTLS_PLATFORM_DEV_RANDOM '"/dev/urandom"'
    make -j"$(nproc)" lib CC="$target-clang" AR=llvm-ar
    mkdir -p "$prefix/lib"
    cp -r include "$prefix/"
    cp library/*.a "$prefix/lib/"
)
meson setup "/build/$abi/dav1d" dav1d-1.5.4 --cross-file "$prefix/cross.txt" -Denable_tests=false -Denable_tools=false -Db_lto=true -Dstack_alignment=16
ninja -C "/build/$abi/dav1d" install
meson setup "/build/$abi/libxml2" libxml2-2.15.4 --cross-file "$prefix/cross.txt" -Dminimum=true -D{push,reader,sax1,iso8859x,pattern}=enabled
ninja -C "/build/$abi/libxml2" install

mkdir "/build/$abi/ffmpeg" && cd "/build/$abi/ffmpeg"
/src/ffmpeg-9.0.3/configure \
    --target-os=android --enable-cross-compile --arch="$arch" --cpu="$cpu" --pkg-config=pkg-config \
    --cc="$target-clang" --cxx="$target-clang++" --ar=llvm-ar --ranlib=llvm-ranlib --nm=llvm-nm --strip=llvm-strip \
    --prefix="$prefix" --extra-cflags="-I$prefix/include $cflags" \
    --extra-ldflags="-L$prefix/lib -Wl,-O1,--icf=safe -Wl,-z,max-page-size=16384" \
    --enable-{jni,mediacodec,mbedtls,libdav1d,libxml2} --disable-vulkan \
    --disable-static --enable-shared --enable-{gpl,version3} --disable-{doc,programs} \
    --disable-{muxers,encoders,devices,filters} --disable-v4l2-m2m \
    --enable-filter=alimiter,aresample,asetnsamples,astats,pan --enable-encoder=ac3,eac3
make -j"$(nproc)" install
for lib in avcodec avdevice avfilter avformat avutil swresample swscale; do
    llvm-strip --strip-unneeded -o "/out/$abi/lib$lib.so" "$prefix/lib/lib$lib.so"
done

# Replayer's own way to its encoder, a library beside them.
"$target-clang" -std=c17 -O2 -Wall -Werror -fPIC -shared -fvisibility=hidden $cflags -I"$prefix/include" /src/ddp.c -o "/build/$abi/ddp.so" \
    -L"$prefix/lib" -lavcodec -lswresample -lavutil -Wl,-soname,libreplayer_ddp.so -Wl,-z,max-page-size=16384
llvm-strip --strip-unneeded -o "/out/$abi/libreplayer_ddp.so" "/build/$abi/ddp.so"
