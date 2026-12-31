// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoNoteTest {
    @Test fun `surround comes out in stereo only when everything says so`() {
        assertTrue(takesOnlyStereo(2, surround = false))
        assertFalse(takesOnlyStereo(8, surround = false))
        assertFalse("Android sends it as it is", takesOnlyStereo(2, surround = true))
        assertFalse("HDMI doesn't say", takesOnlyStereo(null, surround = false))
    }

    @Test fun `the app mixes for what has only two channels`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to listOf(1, 2)
        val silent = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to emptyList<Int>()
        fun two(vararg outputs: Pair<Int, List<Int>>) = takesTwo(outputs.toList(), surround = false)
        assertTrue(two(speaker))
        assertTrue("headphones that don't say", two(speaker, silent))
        assertTrue(two(AudioDeviceInfo.TYPE_USB_HEADSET to listOf(2)))
        assertFalse("a USB one that doesn't say", two(AudioDeviceInfo.TYPE_USB_DEVICE to emptyList()))
        assertFalse(two(AudioDeviceInfo.TYPE_USB_DEVICE to listOf(2, 8)))
        assertFalse("HDMI has its own question", two(speaker, AudioDeviceInfo.TYPE_HDMI to listOf(2)))
        assertFalse("Android makes it sound around", takesTwo(listOf(silent), surround = true))
        assertFalse(two())
    }
}
