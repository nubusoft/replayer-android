// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.baselineprofile

import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

/**
 * Walks the app's critical journeys so their classes and methods land in the profile. On a phone: cold start to Home, every tab,
 * scrolling the Movies grid, a title page, Search with typing. On a TV, with its remote: along and between Home's rows, the
 * Movies and Series grids with the text beside a poster, a title page, My list. Needs the catalog already synced on the device
 * (first launch downloads it, about a minute), otherwise the grids are empty.
 */
private const val NAV_Y = 0.94f

class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = BuildConfig.APP_ID, includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
        if (device.executeShellCommand("pm list features").contains("android.software.leanback")) return@collect walkTv(device)
        // The phone's nav bar is icon-only, so tabs are tapped by position (fractions of the screen).
        device.wait(Until.hasObject(By.pkg(BuildConfig.APP_ID)), 30_000)
        device.waitForIdle()
        Thread.sleep(3_000)

        for (tab in listOf(Tab.SERIES, Tab.MY_LIST, Tab.SETTINGS, Tab.HOME)) tap(device, tab.x, NAV_Y)

        tap(device, Tab.MOVIES.x, NAV_Y)
        Thread.sleep(1_500)
        scrollGrid(device)
        // A poster in the grid: the title page.
        tap(device, 0.25f, 0.35f)
        Thread.sleep(2_000)
        device.pressBack()
        device.waitForIdle()

        // Search icon in the Home header, then type.
        tap(device, Tab.HOME.x, NAV_Y)
        tap(device, 0.92f, 0.055f)
        device.findObject(By.clazz("android.widget.EditText"))?.let {
            it.click()
            it.text = "the"
        }
        Thread.sleep(2_000)
        device.pressBack()
    }

    /** Never still on Continue watching for a second, where a preview would start, and never as far down the bar as Settings. */
    private fun walkTv(device: UiDevice) {
        device.wait(Until.hasObject(By.pkg(BuildConfig.APP_ID)), 30_000)
        repeat(14) { press(device, KEYCODE_DPAD_RIGHT, 1, 450) }
        press(device, KEYCODE_DPAD_DOWN, 3)
        Thread.sleep(1_500)
        press(device, KEYCODE_DPAD_RIGHT, 8)
        press(device, KEYCODE_DPAD_LEFT, 8)
        press(device, KEYCODE_DPAD_DOWN, 5)
        press(device, KEYCODE_DPAD_UP, 5)
        // Past the first card to the bar, then a tab down for each grid.
        press(device, KEYCODE_DPAD_LEFT, 25, 120)
        repeat(2) {
            press(device, KEYCODE_DPAD_DOWN, 1, 2_500)
            press(device, KEYCODE_DPAD_RIGHT, 1, 500)
            press(device, KEYCODE_DPAD_DOWN, 2, 400)
            // The focus rests: the text opens beside each.
            press(device, KEYCODE_DPAD_RIGHT, 4, 1_200)
            press(device, KEYCODE_DPAD_DOWN, 8)
            press(device, KEYCODE_DPAD_UP, 6)
            press(device, KEYCODE_DPAD_CENTER, 1, 3_000)
            press(device, KEYCODE_BACK, 1, 1_500)
            press(device, KEYCODE_DPAD_LEFT, 10, 200)
        }
        press(device, KEYCODE_DPAD_DOWN, 1, 2_000)
    }

    private fun press(device: UiDevice, key: Int, times: Int, wait: Long = 250) = repeat(times) {
        device.pressKeyCode(key)
        Thread.sleep(wait)
    }

    private enum class Tab(val x: Float) { HOME(0.187f), MOVIES(0.312f), SERIES(0.437f), MY_LIST(0.562f), SETTINGS(0.812f) }

    private fun tap(device: UiDevice, x: Float, y: Float) {
        device.click((device.displayWidth * x).toInt(), (device.displayHeight * y).toInt())
        device.waitForIdle()
        Thread.sleep(800)
    }

    private fun scrollGrid(device: UiDevice) {
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(4) {
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 20)
            device.waitForIdle()
        }
        repeat(2) {
            device.swipe(w / 2, h / 4, w / 2, h * 3 / 4, 20)
            device.waitForIdle()
        }
    }
}
