# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Free software: nothing to hide, and an error's details (data/CrashLog.kt) must be readable without this build's map.
-dontobfuscate

# ass-media (styled subtitles) reads these two private MatroskaExtractor fields by reflection; R8 must not rename or
# drop them, or embedded SSA/ASS fails at runtime in release builds only.
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    private androidx.media3.extractor.ExtractorOutput extractorOutput;
    private final androidx.media3.common.util.ParsableByteArray subtitleSample;
}
# native/mpvstream calls these by name from mpv's threads (JNI_OnLoad looks them up); MpvStream reads MPVLib's private
# nativeInstance by reflection (kept by libmpv's own rule above in its consumer proguard.txt).
-keep class com.nubusoft.replayer.player.MpvStream {
    static *** cb*(...);
    private static native <methods>;
}
# ass-media logs each subtitle track with its label, which comes from the file (standard F5): nothing below a warning.
-maximumremovedandroidloglevel 4 class io.github.peerless2012.ass.** { <methods>; }
