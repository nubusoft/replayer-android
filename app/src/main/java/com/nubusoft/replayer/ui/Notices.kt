// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.data.REPLAYER_REPO

/**
 * Every part shipped inside the APK, also one built into another, with the copyright lines its own source states, its licence and where its
 * source is. Shown in Settings → About (standard B490). Native libraries come from these places: libmpv-android (`dev.jdtech.mpv:libmpv`; its
 * buildscripts/include/depinfo.sh has the versions), but its FFmpeg from native/ffmpeg (its Dockerfile has them), libass-android (`io.github.peerless2012:ass-media`, its own `libass.so` for ExoPlayer,
 * built by the libass-cmake its tag points to), Jellyfin's decoder (its tag's `ffmpeg` submodule), native/dovi and native/mpvstream (built from
 * source; the crates used only at build time are left out), and native/nfs and native/smb. Keep this list, and `assets/licences`, in step with
 * those when a version changes.
 *
 * [texts]: the files of `assets/licences` with its licence, whole, as its own source has it (SPDX's or Apache's where it has none).
 */
data class Notice(val name: String, val copyright: String, val licence: String, val source: String, val texts: List<String>)

val NOTICES = listOf(
    Notice(
        APP_NAME,
        "© ${BuildConfig.BUILD_YEAR} the Replayer authors",
        "GPL-3.0-or-later", REPLAYER_REPO, listOf("GPL-3.0"),
    ),
    Notice(
        "libmpv-android 1.1.0 (libplayer.so, and how libmpv.so is built)",
        "Copyright (c) 2016 Ilya Zhuravlev\nCopyright (c) 2016 sfan5 <sfan5@live.de>",
        "MIT; its libraries as a whole GPL-3.0-or-later", "https://github.com/jarnedemeulemeester/libmpv-android/tree/v1.1.0", listOf("libmpv-android", "GPL-3.0"),
    ),
    Notice(
        "mpv 0.42.0 (libmpv.so)",
        "Copyright © 2000-2026 mpv/MPlayer/mplayer2 projects",
        "GPL-2.0-or-later, most of it LGPL-2.1-or-later", "https://github.com/mpv-player/mpv/tree/v0.42.0", listOf("mpv", "GPL-2.0", "LGPL-2.1"),
    ),
    Notice(
        "In libmpv.so: fzy (fuzzy search in Lua)",
        "Copyright (c) 2020 Seth Warn",
        "MIT", "https://github.com/mpv-player/mpv/blob/v0.42.0/player/lua/fzy.lua", listOf("fzy"),
    ),
    Notice(
        "FFmpeg 9.0.3, modified by Replayer on 2026-12-28 (libavcodec, libavformat, libavfilter, libavdevice, libavutil, libswresample, libswscale; built with --enable-gpl --enable-version3 --enable-encoder=ac3,eac3; the change and the build are in native/ffmpeg of Replayer’s source)",
        "Copyright (c) 2000-2026 the FFmpeg developers\nThis software is based in part on the work of the Independent JPEG Group",
        "GPL-3.0-or-later as built; most of it LGPL-2.1-or-later", "https://github.com/FFmpeg/FFmpeg/tree/n9.0.3", listOf("ffmpeg", "GPL-3.0", "LGPL-2.1"),
    ),
    Notice(
        "In FFmpeg’s libraries: dav1d 1.5.4",
        "Copyright © 2018-2025, VideoLAN and dav1d authors",
        "BSD-2-Clause", "https://code.videolan.org/videolan/dav1d/-/tree/1.5.4", listOf("dav1d"),
    ),
    Notice(
        "In FFmpeg’s libraries and libmpv.so: Mbed TLS 3.6.7",
        "Copyright The Mbed TLS Contributors",
        "Apache-2.0", "https://github.com/Mbed-TLS/mbedtls/tree/v3.6.7", listOf("Apache-2.0"),
    ),
    Notice(
        "In FFmpeg’s libraries and libmpv.so: libxml2 2.15.4",
        "Copyright (C) 1998-2012 Daniel Veillard. All Rights Reserved.\nCopyright (C) The Libxml2 Contributors.",
        "MIT", "https://gitlab.gnome.org/GNOME/libxml2/-/tree/v2.15.4", listOf("libxml2"),
    ),
    Notice(
        "In libmpv.so: curl 8.23.0",
        "Copyright (c) 1996 - 2026, Daniel Stenberg, <daniel@haxx.se>, and many contributors, see the THANKS file.",
        "curl", "https://github.com/curl/curl/tree/curl-8_23_0", listOf("curl"),
    ),
    Notice(
        "In libmpv.so: libplacebo 7.387.0",
        "Copyright (c) 2018-2019 Niklas Haas\nCopyright (C) 2018 Philip Langdale",
        "LGPL-2.1-or-later", "https://code.videolan.org/videolan/libplacebo/-/tree/v7.387.0", listOf("LGPL-2.1"),
    ),
    Notice(
        "In libplacebo: fast_float; glad’s OpenGL loader",
        "Copyright (c) 2021 The fast_float authors\nCopyright (c) 2013-2022 David Herberth\nCopyright (c) 2013-2020 The Khronos Group Inc.\nCopyright (c) 2007-2016 The Khronos Group Inc.",
        "MIT; the Khronos specifications Apache-2.0", "https://github.com/fastfloat/fast_float · https://github.com/Dav1dde/glad", listOf("fast_float-glad", "Apache-2.0"),
    ),
    Notice(
        "In libmpv.so: Lua 5.2.4",
        "Copyright (C) 1994-2015 Lua.org, PUC-Rio",
        "MIT", "https://www.lua.org/ftp/lua-5.2.4.tar.gz", listOf("lua"),
    ),
    Notice(
        "In libmpv.so: libass 0.17.5",
        "Copyright (C) 2006-2016 libass contributors",
        "ISC", "https://github.com/libass/libass/tree/0.17.5", listOf("libass"),
    ),
    Notice(
        "In libmpv.so: FreeType 2.15.0",
        "Portions of this software are copyright © 2026 The FreeType Project (www.freetype.org). All rights reserved.\nCopyright (C) 2001-2002 by Francesco Zappa Nardelli\nCopyright 2000 Computing Research Labs, New Mexico State University\nCopyright 2001-2002, 2011 Francesco Zappa Nardelli\nCopyright (C) 2000 by Francesco Zappa Nardelli\nCopyright (C) 1995-2024 Jean-loup Gailly and Mark Adler",
        "FTL; its BDF and PCF drivers MIT; its gzip zlib", "https://github.com/freetype/freetype/tree/VER-2-15-0", listOf("freetype"),
    ),
    Notice(
        "In libmpv.so: HarfBuzz 15.1.0",
        "Copyright © 2010-2022 Google, Inc.\nCopyright © 2015-2020 Ebrahim Byagowi\nCopyright © 2019,2020 Facebook, Inc.\nCopyright © 2012,2015 Mozilla Foundation\nCopyright © 2011 Codethink Limited\nCopyright © 2008,2010 Nokia Corporation and/or its subsidiary(-ies)\nCopyright © 2009 Keith Stribley\nCopyright © 2011 Martin Hosken and SIL International\nCopyright © 2007 Chris Wilson\nCopyright © 2005,2006,2020,2021,2022,2023 Behdad Esfahbod\nCopyright © 2004,2007,2008,2009,2010,2013,2021,2022,2023 Red Hat, Inc.\nCopyright © 1998-2005 David Turner and Werner Lemberg\nCopyright © 2016 Igalia S.L.\nCopyright © 2022 Matthias Clasen\nCopyright © 2018,2021 Khaled Hosny\nCopyright © 2018,2019,2020 Adobe, Inc\nCopyright © 2013-2015 Alexei Podtelezhnikov",
        "MIT (Old MIT)", "https://github.com/harfbuzz/harfbuzz/tree/15.1.0", listOf("harfbuzz"),
    ),
    Notice(
        "In libmpv.so: GNU FriBidi 1.0.18",
        "Copyright (C) 2004 Sharif FarsiWeb, Inc.\nCopyright (C) 2001, 2002, 2004, 2005 Behdad Esfahbod\nCopyright (C) 1999, 2000, 2017, 2018, 2019 Dov Grobgeld",
        "LGPL-2.1-or-later", "https://github.com/fribidi/fribidi/tree/v1.0.18", listOf("LGPL-2.1"),
    ),
    Notice(
        "In libmpv.so: Fontconfig 2.18.3",
        "Copyright © 2000,2001,2002,2003,2004,2006,2007 Keith Packard\nCopyright © 2005 Patrick Lam\nCopyright © 2007 Dwayne Bailey and Translate.org.za\nCopyright © 2009 Roozbeh Pournader\nCopyright © 2008,2009,2010,2011,2012,2013,2014,2015,2016,2017,2018,2019,2020 Red Hat, Inc.\nCopyright © 2008 Danilo Šegan\nCopyright © 2012 Google, Inc.\nCopyright © 2007 Chris Wilson\nCopyright © 2009,2010 Red Hat, Inc.\nCopyright © 2011,2012,2013 Google, Inc.\nCopyright © 2002-2003 by Juliusz Chroboczek\nCopyright © 2007 Chris Wilson\nCopyright © 2009,2010 Red Hat, Inc.\nCopyright © 2011,2012,2013 Google, Inc.",
        "MIT-style (HPND)", "https://gitlab.freedesktop.org/fontconfig/fontconfig/-/tree/2.18.3", listOf("fontconfig"),
    ),
    Notice(
        "In libmpv.so: libunibreak 8.0",
        "Copyright (C) Wu Yongwei <wuyongwei at gmail dot com>\nCopyright (C) Tom Hacohen <tom at stosb dot com>\nCopyright (C) Petr Filipsky <philodej at gmail dot com>\nCopyright (C) Andreas Röver <roever at users dot sf dot net>",
        "zlib", "https://github.com/adah1972/libunibreak/tree/libunibreak_8_0", listOf("libunibreak"),
    ),
    Notice(
        "libass-android 0.5.1: ass-media, ass-kt (styled subtitles on ExoPlayer; libasskt.so), and libass-cmake, which builds its libass.so",
        "Copyright (c) 2025 peerless2012\nCopyright (c) 2024 peerless2012",
        "MIT", "https://github.com/peerless2012/libass-android/tree/v0.5.1", listOf("libass-android"),
    ),
    Notice(
        "In libass.so: libass at bbb3c7f",
        "Copyright (C) 2006-2016 libass contributors",
        "ISC", "https://github.com/libass/libass/tree/bbb3c7f1570a4a021e52683f3fbdf74fe492ae84", listOf("libass"),
    ),
    Notice(
        "In libass.so: FreeType at 42608f7",
        "Portions of this software are copyright © 2024 The FreeType Project (www.freetype.org). All rights reserved.\nCopyright (C) 2001-2002 by Francesco Zappa Nardelli\nCopyright 2000 Computing Research Labs, New Mexico State University\nCopyright 2001-2002, 2011 Francesco Zappa Nardelli\nCopyright (C) 2000 by Francesco Zappa Nardelli\nCopyright (C) 1995-2023 Jean-loup Gailly and Mark Adler",
        "FTL; its BDF and PCF drivers MIT; its gzip zlib", "https://github.com/freetype/freetype/tree/42608f77f20749dd6ddc9e0536788eaad70ea4b5", listOf("freetype"),
    ),
    Notice(
        "In libass.so: HarfBuzz at c3fcbff",
        "Copyright © 2010-2022 Google, Inc.\nCopyright © 2015-2020 Ebrahim Byagowi\nCopyright © 2019,2020 Facebook, Inc.\nCopyright © 2012,2015 Mozilla Foundation\nCopyright © 2011 Codethink Limited\nCopyright © 2008,2010 Nokia Corporation and/or its subsidiary(-ies)\nCopyright © 2009 Keith Stribley\nCopyright © 2011 Martin Hosken and SIL International\nCopyright © 2007 Chris Wilson\nCopyright © 2005,2006,2020,2021,2022,2023 Behdad Esfahbod\nCopyright © 2004,2007,2008,2009,2010,2013,2021,2022,2023 Red Hat, Inc.\nCopyright © 1998-2005 David Turner and Werner Lemberg\nCopyright © 2016 Igalia S.L.\nCopyright © 2022 Matthias Clasen\nCopyright © 2018,2021 Khaled Hosny\nCopyright © 2018,2019,2020 Adobe, Inc\nCopyright © 2013-2015 Alexei Podtelezhnikov",
        "MIT (Old MIT)", "https://github.com/harfbuzz/harfbuzz/tree/c3fcbffa651cea70400552f2a8bd695ad11023c1", listOf("harfbuzz"),
    ),
    Notice(
        "In libass.so: GNU FriBidi at 68162ba",
        "Copyright (C) 2004 Sharif FarsiWeb, Inc.\nCopyright (C) 2001, 2002, 2004, 2005 Behdad Esfahbod\nCopyright (C) 1999, 2000, 2017, 2018, 2019 Dov Grobgeld",
        "LGPL-2.1-or-later (statically linked; how to rebuild it is in libass-cmake)", "https://github.com/fribidi/fribidi/tree/68162babff4f39c4e2dc164a5e825af93bda9983", listOf("LGPL-2.1"),
    ),
    Notice(
        "In libass.so: Fontconfig at daa175d",
        "Copyright © 2000,2001,2002,2003,2004,2006,2007 Keith Packard\nCopyright © 2005 Patrick Lam\nCopyright © 2007 Dwayne Bailey and Translate.org.za\nCopyright © 2009 Roozbeh Pournader\nCopyright © 2008,2009,2010,2011,2012,2013,2014,2015,2016,2017,2018,2019,2020 Red Hat, Inc.\nCopyright © 2008 Danilo Šegan\nCopyright © 2012 Google, Inc.\nCopyright © 2007 Chris Wilson\nCopyright © 2009,2010 Red Hat, Inc.\nCopyright © 2011,2012,2013 Google, Inc.\nCopyright © 2002-2003 by Juliusz Chroboczek\nCopyright © 2007 Chris Wilson\nCopyright © 2009,2010 Red Hat, Inc.\nCopyright © 2011,2012,2013 Google, Inc.",
        "MIT-style (HPND)", "https://gitlab.freedesktop.org/fontconfig/fontconfig/-/tree/daa175d234b8a362eedd4c18c33537cc2d19cd98", listOf("fontconfig"),
    ),
    Notice(
        "In libass.so: libunibreak at 304585d",
        "Copyright (C) Wu Yongwei <wuyongwei at gmail dot com>\nCopyright (C) Tom Hacohen <tom at stosb dot com>\nCopyright (C) Petr Filipsky <philodej at gmail dot com>\nCopyright (C) Andreas Röver <roever at users dot sf dot net>",
        "zlib", "https://github.com/adah1972/libunibreak/tree/304585d8e2d63187507368d612c3d5fff1486368", listOf("libunibreak"),
    ),
    Notice(
        "In libass.so: Expat at f9a3eeb",
        "Copyright (c) 1998-2000 Thai Open Source Software Center Ltd and Clark Cooper\nCopyright (c) 2001-2025 Expat maintainers",
        "MIT", "https://github.com/libexpat/libexpat/tree/f9a3eeb3e09fbea04b1c451ffc422ab2f1e45744", listOf("expat"),
    ),
    Notice(
        "Jellyfin’s media3-ffmpeg-decoder 1.9.0+1 (libffmpegJNI.so)",
        "Copyright (C) 2016 The Android Open Source Project",
        "GPL-3.0; the Media3 code in it Apache-2.0", "https://github.com/jellyfin/jellyfin-androidx-media/tree/v1.9.0%2B1", listOf("GPL-3.0", "Apache-2.0"),
    ),
    Notice(
        "In libffmpegJNI.so: FFmpeg 6.0 (libavcodec, libavutil, libswresample; audio decoders only)",
        "Copyright (c) 2000-2023 the FFmpeg developers",
        "LGPL-2.1-or-later", "https://github.com/FFmpeg/FFmpeg/tree/37c90f55d8b6c3948c79449b04755527b4ae1351", listOf("ffmpeg-6", "LGPL-2.1"),
    ),
    Notice(
        "LLVM libc++ and its runtime (libc++_shared.so, and inside the other native libraries)",
        "Copyright (c) 2009-2019 by the contributors listed in CREDITS.TXT",
        "Apache-2.0 WITH LLVM-exception", "https://github.com/llvm/llvm-project", listOf("llvm"),
    ),
    Notice(
        "libnfs 8.1.0 (libnfs.so, a library of its own: unmodified, and replaceable by another build of it). How it is built is in native/nfs of Replayer’s own source",
        "Copyright (C) 2010 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2012 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2017 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2016 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2013 by Ronnie Sahlberg <ronniesahlberg@gmail.com>",
        "LGPL-2.1-or-later", "https://github.com/sahlberg/libnfs/tree/libnfs-8.1.0", listOf("libnfs", "LGPL-2.1"),
    ),
    Notice(
        "In libnfs.so: the code of the NFS protocols (nfs, nfs4, mount, portmap, nlm, nsm, rquota)",
        "Copyright (c) 2014, Ronnie Sahlberg\nCopyright (C) The Internet Society (1998,1999,2000,2001,2002)",
        "BSD-2-Clause", "https://github.com/sahlberg/libnfs/blob/libnfs-8.1.0/LICENCE-BSD.txt", listOf("libnfs-protocols"),
    ),
    Notice(
        "libsmb2 7.0.0 (libsmb2.so, a library of its own: unmodified, and replaceable by another build of it). How it is built is in native/smb of Replayer’s own source",
        "Copyright (C) 2025 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2019 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2017 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2018 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2024 by André Guilherme <andregui17@outlook.com>\nCopyright (C) 2020 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2016 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nPortions of this code are copyright 2017 to Primary Data Inc.\nCopyright (C) 2026 by Ronnie Sahlberg <ronniesahlberg@gmail.com>\nCopyright (C) 2018 by Brian Dodge <bdodge09@gmail.com>\nCopyright (C) 2016 by Brian Dodge <bdodge09g@gmail.com>\nCopyright (C) 2024 by Brian Dodge <bdodge09@gmail.com>",
        "LGPL-2.1-or-later", "https://github.com/sahlberg/libsmb2/tree/libsmb2-7.0.0", listOf("libsmb2", "LGPL-2.1"),
    ),
    Notice(
        "In libsmb2.so: the RSA Data Security, Inc. MD4 Message-Digest Algorithm",
        "Copyright (C) 1990-2, RSA Data Security, Inc. All rights reserved.",
        "RSA-MD4", "https://github.com/sahlberg/libsmb2/blob/libsmb2-7.0.0/lib/md4c.c", listOf("md4"),
    ),
    Notice(
        "In libsmb2.so: the SHA and HMAC code of RFC 4634, US Secure Hash Algorithms (SHA and HMAC-SHA)",
        "Copyright (C) The Internet Society (2006).",
        "RFC 4634, section 1.1", "https://www.rfc-editor.org/rfc/rfc4634", listOf("rfc4634"),
    ),
    Notice(
        "libdovi (Rust crate dolby_vision 3.4.0, Dolby Vision RPU conversion, in libreplayer_dovi.so)",
        "Copyright (c) 2026 quietvoid",
        "MIT", "https://github.com/quietvoid/dovi_tool", listOf("libdovi"),
    ),
    Notice(
        "Rust crates in libreplayer_dovi.so: bitvec_helpers 4.0.2, bitvec 1.1.1, funty 2.0.0, radium 0.7.0, tap 1.0.1, wyz 0.5.1, anyhow 1.0.105, bitstream-io 4.10.0, crc 3.4.0, crc-catalog 2.5.0, jni-sys 0.4.1, no_std_io2 0.9.4, memchr 2.8.4, tinyvec 1.13.3; jni-sys in libreplayer_mpvstream.so too",
        "Copyright (c) 2026 quietvoid\nCopyright (c) 2018 myrrlyn (Alexander Payne)\nCopyright (c) 2020 myrrlyn (Alexander Payne)\nCopyright (c) 2019 kneecaw (Nika Layzell)\nCopyright (c) 2017 Elliot Linder <darfink@gmail.com>\nCopyright (c) 2017 Brian Langenberger\nCopyright (c) 2017 crc-rs Developers\nCopyright (c) 2019 Akhil Velagapudi\nCopyright (c) 2015 The rust-jni-sys Developers\nCopyright (c) 2020-2021 Brendan Molloy <brendan@bbqsrc.net>\nCopyright (c) 2015 Andrew Gallant",
        "MIT", "https://crates.io", listOf("rust-crates"),
    ),
    Notice(
        "Rust standard library 1.99.1 (in libreplayer_dovi.so and libreplayer_mpvstream.so), with the crates in it: addr2line, adler2, cfg-if, compiler_builtins, foldhash, gimli, hashbrown, libc, memchr, miniz_oxide, object, rustc-demangle",
        "Copyright (c) The Rust Project Contributors\nCopyright © 1991-2024 Unicode, Inc.\nCopyright (c) 2009-2016 by the contributors listed in CREDITS.TXT\nCopyright (c) 2016-2018 The gimli Developers\nCopyright (c) 2014 Alex Crichton\nCopyright (c) 2024 Orson Peters\nCopyright (c) 2015 The Rust Project Developers\nCopyright (c) 2016 Amanieu d'Antras\nCopyright (c) The Rust Project Developers\nCopyright 2013-2014 RAD Game Tools and Valve Software\nCopyright 2010-2014 Rich Geldreich and Tenacious Software LLC\nCopyright (c) 2017 Frommi\nCopyright (c) 2017-2024 oyvindln\nCopyright (c) 2015 The Gimli Developers\nCopyright (c) 2015 Andrew Gallant",
        "MIT; foldhash zlib; its Unicode data Unicode-3.0; part of compiler_builtins Apache-2.0 WITH LLVM-exception", "https://github.com/rust-lang/rust/tree/1.99.1", listOf("rust-std"),
    ),
    Notice(
        "AndroidX, Jetpack Compose, Material icons (libandroidx.graphics.path.so, libsqliteJni.so among them)",
        "Copyright (C) 2006, 2012, 2019, 2022 The Android Open Source Project",
        "Apache-2.0", "https://android.googlesource.com/platform/frameworks/support", listOf("Apache-2.0"),
    ),
    Notice(
        "AndroidX Media3 1.11.1 (ExoPlayer)",
        "Copyright (C) 2016 The Android Open Source Project",
        "Apache-2.0", "https://github.com/androidx/media/tree/1.11.1", listOf("Apache-2.0"),
    ),
    Notice(
        "In libsqliteJni.so: SQLite",
        "",
        "Public domain", "https://sqlite.org/copyright.html", listOf("sqlite"),
    ),
    Notice(
        "Kotlin standard library 2.4.21",
        "Copyright 2010-2024 JetBrains s.r.o and respective authors and developers",
        "Apache-2.0", "https://github.com/JetBrains/kotlin/tree/v2.4.21", listOf("kotlin-notice", "Apache-2.0"),
    ),
    Notice(
        "kotlinx.coroutines 1.11.0, kotlinx.serialization 1.7.3",
        "Copyright 2016-2025 JetBrains s.r.o and contributors\nCopyright 2017-2019 JetBrains s.r.o and respective authors and developers",
        "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines · https://github.com/Kotlin/kotlinx.serialization", listOf("kotlinx-notice", "Apache-2.0"),
    ),
    Notice(
        "JetBrains’s Compose Multiplatform 1.12.0 and its lifecycle and saved state, JetBrains annotations",
        "Copyright 2020-2021 JetBrains s.r.o. and respective authors and developers.\nCopyright 2000-2021 JetBrains s.r.o.",
        "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform/tree/v1.12.0", listOf("Apache-2.0"),
    ),
    Notice(
        "Android core library desugaring (desugar_jdk_libs_nio 2.1.5, from OpenJDK)",
        "Copyright (c) 2007, 2020, Oracle and/or its affiliates. All rights reserved.\nCopyright (c) 2012, 2018, Oracle and/or its affiliates. All rights reserved.\nCopyright (c) 2007-2012, Stephen Colebourne & Michael Nascimento Santos",
        "GPL-2.0 WITH Classpath-exception-2.0; parts BSD-3-Clause", "https://github.com/google/desugar_jdk_libs/tree/73170c345e6a762fc6a1f0301bb15218850023ef", listOf("desugar_jdk_libs"),
    ),
    Notice(
        "Bouncy Castle 1.87",
        "Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org).",
        "MIT", "https://www.bouncycastle.org", listOf("bouncycastle"),
    ),
    Notice(
        "sshj 0.50.0",
        "Copyright 2010-2012 sshj contributors",
        "Apache-2.0; the JSch code in it BSD-3-Clause", "https://github.com/hierynomus/sshj/tree/v0.50.0", listOf("sshj-notice", "Apache-2.0"),
    ),
    Notice(
        "asn-one 0.8.0",
        "Copyright 2016 Jeroen van Erp <jeroen@hierynomus.com>",
        "Apache-2.0", "https://github.com/hierynomus/asn-one/tree/v0.8.0", listOf("Apache-2.0"),
    ),
    Notice(
        "SLF4J API 2.0.17",
        "Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)",
        "MIT", "https://www.slf4j.org", listOf("slf4j"),
    ),
    Notice(
        "NanoHTTPD 2.3.1",
        "Copyright (c) 2012-2013 by Paul S. Hawke, 2001,2005-2013 by Jarno Elonen, 2010 by Konstantinos Togias",
        "BSD-3-Clause", "https://github.com/NanoHttpd/nanohttpd", listOf("nanohttpd"),
    ),
    Notice(
        "Apache Commons Net 3.13.0, Apache Commons IO 2.21.0",
        "Copyright 2001-2026 The Apache Software Foundation\nCopyright 2002-2025 The Apache Software Foundation",
        "Apache-2.0", "https://github.com/apache/commons-net · https://github.com/apache/commons-io", listOf("commons-notice", "Apache-2.0"),
    ),
    Notice(
        "ZXing core 3.5.3",
        "Copyright 2008 ZXing authors",
        "Apache-2.0", "https://github.com/zxing/zxing/tree/zxing-3.5.3", listOf("Apache-2.0"),
    ),
    Notice(
        "Coil 3.6.3",
        "Copyright 2026 Coil Contributors",
        "Apache-2.0", "https://github.com/coil-kt/coil/tree/3.6.3", listOf("Apache-2.0"),
    ),
    Notice(
        "OkHttp 4.12.0, Okio 3.18.1",
        "Copyright (C) 2012 Square, Inc.\nCopyright (C) 2019 Square, Inc.",
        "Apache-2.0", "https://github.com/square/okhttp · https://github.com/square/okio", listOf("Apache-2.0"),
    ),
    Notice(
        "In OkHttp: the Public Suffix List",
        "",
        "MPL-2.0", "https://publicsuffix.org/list/public_suffix_list.dat", listOf("publicsuffix-notice", "MPL-2.0"),
    ),
    Notice(
        "Jackson core 2.23.0",
        "Copyright 2007-, Tatu Saloranta (tatu.saloranta@iki.fi)",
        "Apache-2.0", "https://github.com/FasterXML/jackson-core/tree/jackson-core-2.23.0", listOf("jackson-notice", "Apache-2.0"),
    ),
    Notice(
        "In Jackson: FastDoubleParser, with its port of fast_float and its big number code; Schubfach",
        "Copyright (c) 2024 Werner Randelshofer, Switzerland.\nCopyright © 2024 Werner Randelshofer, Switzerland.\nCopyright (c) Daniel Lemire\nCopyright (c) 2021 The fast_float authors\nCopyright 2022 Tim Buktu\nCopyright 2018-2020 Raffaello Giulietti",
        "MIT; BSL-1.0; BSD-2-Clause", "https://github.com/wrandelshofer/FastDoubleParser", listOf("fastdoubleparser"),
    ),
    Notice(
        "Guava 33.3.1 and failureaccess, Error Prone annotations, J2ObjC annotations, JSpecify annotations, JSR-305 annotations, Accompanist drawable painter",
        "Copyright (C) 2008 The Guava Authors\nCopyright 2015 The Error Prone Authors.\nCopyright 2012 Google Inc. All Rights Reserved.\nCopyright 2018-2020 The JSpecify Authors.\nCopyright 2021 The Android Open Source Project",
        "Apache-2.0", "https://github.com/google/guava · https://github.com/google/error-prone · https://github.com/google/j2objc · https://github.com/jspecify/jspecify · https://github.com/google/accompanist", listOf("Apache-2.0"),
    ),
    Notice(
        "Checker Framework qualifiers 3.43.0",
        "Copyright 2004-present by the Checker Framework developers",
        "MIT", "https://github.com/typetools/checker-framework", listOf("checker-qual"),
    ),
)
