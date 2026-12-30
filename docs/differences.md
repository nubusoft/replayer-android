# Where Android differs from the standard

Against the shared standard, version 67.74.0 (`STANDARD`; the rules are in `../replayer-standard`). No rule of it is owed: what is here is what Android or a
player doesn't allow, and what is built and not yet proven on such a device. A line goes away with the change that makes it untrue.
What only this app has is in the standard's "Not in the standard".

## What Android or a player doesn't allow
- **B642 on MPV**: surround isn't converted to Dolby Digital Plus or Dolby Digital there. mpv 0.42 hands Android an encoded sound only packed for an
  S/PDIF link (IEC 61937), with this libmpv (1.1.0) any encoded output stops the film at its first frame, and mpv's own converter
  (`lavcac3enc`) knows Dolby Digital alone. Where the output takes only two channels the film is heard in stereo, mixed as B643 says;
  where it takes more, in all its channels. ExoPlayer, the default engine, converts it.
- **B640**, the setting that keeps formats from leaving untouched: Android 12L and later has one ("surround sound", `AudioManager.getEncodedSurroundMode`).
  It isn't read: with it off the system itself stops saying that the output takes those formats, so nothing is tried untouched and the sound is
  converted from the start. `sound_passthrough_off` isn't shown, whose words are about a TV's own output.
- **B640**: plain DTS goes out untouched only where the output takes DTS-HD: devices say yes to plain DTS and then can't send its full-rate frames
  (seen on a TV box). A receiver that takes DTS alone gets it decoded.

- **After its own update** the app opens again by itself only on Android 7 to 9 (`update_closes`). Since Android 10 an app with nothing on screen
  can't start an activity, on TVs and phones alike, so there the notice says to open it by hand (`update_closes_by_hand`). The one way round for an
  app like this is Android's permission to draw over other apps, which the user would have to grant in the system's settings: it isn't asked for.

Info panel rows left out, or told in part (B676):
- `info_apart`: neither player says how far the sound is from the picture. `info_delay`: this app has no sound delay to set.
- `info_level` (B678): ExoPlayer's and MPV's boost is Android's effect, after the app, and nothing can listen to what it gives. So the level is
  worked out, as the rule says for such a system: the measured peak times the boost, held at full scale.
- `info_network`: a cable's speed on any version, Wi-Fi's speed before Android 12 and its signal before 10.
- `info_sound_output`: which output the film uses only from Android 13; before, the name Android gives the chosen route.
- `info_profile` on MPV has no level. `info_bitrate` of the file where neither it nor the player says one: `—`, with the one now and the highest.
- `info_colour`: on ExoPlayer the chroma only where the file's profile allows no other; on MPV nothing of what a hardware decoder keeps to itself.
- `info_decoder`: why the picture is decoded in software isn't said: Android doesn't tell why it chose a decoder.
- `info_sampling`: the bits only where the file says them.
- Phone page (F12b): NanoHTTPD keeps one of two `Host` lines, the last, without saying there were two: that one is checked, so it is 403 or served, never
  the 400. The headers aren't on the few answers it writes before the app sees the request (a malformed one's 400).

## Built, not yet proven on such a device
- **B304**: the glow of a dark logo of several colours, now that one of a single colour is white. The white one was seen on a TV.
- **B609** on MPV: a video that mpv drops, or never decodes a picture of, stops with ExoPlayer's error. Tested as a rule only: no film has done it.
- **B642**: no film has gone out converted yet: the TV box it was tried on takes 8 channels as PCM, so it is never asked for there. `SurroundConverterDeviceTest`
  (androidTest) runs it as if it were, and passes there: the real encoder in both formats and through its HDMI.
- **B643**: the app's own mix down to stereo, on both engines. It needs an output of two channels: headphones, a phone's speakers, an optical link
  or HDMI that takes no more. On ExoPlayer it was measured up to what Android is given, on MPV with FFmpeg on a computer.
- **Opening again after an update**, on Android 7 to 9 (`Reopener`): tested off a device only. It takes two releases signed alike.
- **F144 to F150**: moving from trvl (`trvl/`) was seen whole on the TV emulator, with development builds of both apps and a server on the computer in
  the place of the release, and with the release-signed pair on a Google TV Streamer. Not seen: trvl's real release,
  nor its page alone at a later start.
- **B652**: the boost on MPV, the same effect as on ExoPlayer, on a session of the app's own.
- **B900 to B919**: the Network tab and its folders in the catalog were seen on a TV box with replayer-standard's test servers only, not with
  Nextcloud, Windows or a NAS. Not seen there: a server's menu, genres and sagas from TMDB, and the preview of a plain file.
- **B332 to B336**: a series by episode and who made a title were seen once on a TV box. Not seen there: "Other", the last chip, and an addon's files for an episode.
- **B358**: TMDB's own titles in Search were seen in tests only, with invented titles.
- **B416, B981**: that the arrows stop at every row of the first setup with a large text, go to the chosen season and to the first filter, and that "Next" has the focus before any key,
  is seen in tests only: a TV box showed the opposite before it was fixed.
- **B940 to B961, F160 to F172**: addons of Stremio's protocol were tried with replayer-standard's fake ones and in tests only, not with a real addon nor on a TV
  or a phone. Above all: a film with request headers on MPV, and an addon that takes long.
  That mpv opens nothing that a playlist names (F175) was seen on a TV emulator with the real one (`MpvReferencesDeviceTest`, androidTest).
- **B980 to B986**: the first setup was seen once on a TV box: its pages, Back and opening it again. Not seen there: something arriving from the phone beside its list, and coming back from
  Android's own pages while trvl is updated.
- MPV letting its decoder go while the app is away, and making it again once if it is lost while playing (`docs/ui.md`, Audio).
- **A real phone**: its layouts, upright and on its side, and the phone page were seen on emulators and in Chrome only.
- **A real box with Android 7**: its decoders, HDMI sound, 32-bit ARM and 1 GB of memory. Seen on one with Android 7.1: the TV's screens for a box
  that calls itself a tablet, and the app's own decoding where its decoder gives only silence, tried with one made silent.
- **A screen without Dolby Vision**: the HDR10 base of a profile 7 file.
- **A phone that closed while updating and searching**: the likely cause is fixed, nobody has confirmed it there.
- Theme files that Figma or Penpot wrote.

## Tested on
- **Google TV Streamer** (Android 14), with HDMI sound: where the TV's screens, both engines and the sound were tried, and what the documents say of "a TV box".
- **X96mini** (Android 7.1): the TV's screens on a box that calls itself a tablet, and the app's own decoding with a decoder made silent.
- Emulators of Android TV and of a phone, and one of Android 7.0 as a TV.
