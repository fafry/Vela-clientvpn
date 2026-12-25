package com.velavpn.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    private fun targetPackage(): String =
        InstrumentationRegistry.getArguments().getString("targetAppId") ?: "com.velavpn.client"

    @Test
    fun generateStartupProfile() {
        rule.collect(
            packageName = targetPackage(),
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            device.wait(Until.hasObject(By.res("provider_card_header")), 3_000)
        }
    }

    @Test
    fun generateNavigationBaselineProfile() {
        rule.collect(
            packageName = targetPackage(),
            includeInStartupProfile = false,
        ) {
            pressHome()
            startActivityAndWait()

            // 1. Expand and collapse the provider card on Home without triggering VpnService.prepare
            if (device.wait(Until.hasObject(By.res("provider_card_header")), 3_000)) {
                device.findObject(By.res("provider_card_header"))?.click()
                device.waitForIdle()
                val width = device.displayWidth
                val height = device.displayHeight
                device.swipe(width / 2, (height * 0.78).toInt(), width / 2, (height * 0.62).toInt(), 12)
                device.waitForIdle()
                device.findObject(By.res("provider_card_header"))?.click()
                device.waitForIdle()
            }

            // 2. Navigate to Servers tab and scroll servers_list if present
            if (device.wait(Until.hasObject(By.res("nav_servers")), 3_000)) {
                device.findObject(By.res("nav_servers"))?.click()
                device.waitForIdle()
                if (device.wait(Until.hasObject(By.res("servers_list")), 3_000)) {
                    val serversList = device.findObject(By.res("servers_list"))
                    runCatching {
                        serversList?.scroll(Direction.DOWN, 0.6f)
                        device.waitForIdle()
                        serversList?.scroll(Direction.UP, 0.6f)
                    }
                }
            }

            // 3. Navigate to Settings -> scroll settings_list -> open Tunnel screen -> back -> Home
            if (device.wait(Until.hasObject(By.res("nav_settings")), 3_000)) {
                device.findObject(By.res("nav_settings"))?.click()
                device.waitForIdle()
                if (device.wait(Until.hasObject(By.res("settings_list")), 3_000)) {
                    val settingsList = device.findObject(By.res("settings_list"))
                    if (!device.hasObject(By.res("settings_tunnel_row"))) {
                        runCatching { settingsList?.scroll(Direction.DOWN, 0.5f) }
                    }
                    if (device.wait(Until.hasObject(By.res("settings_tunnel_row")), 3_000)) {
                        device.findObject(By.res("settings_tunnel_row"))?.click()
                        device.waitForIdle()
                        device.pressBack()
                        device.waitForIdle()
                    }
                }
            }

            // Return cleanly to Home tab
            if (device.wait(Until.hasObject(By.res("nav_home")), 3_000)) {
                device.findObject(By.res("nav_home"))?.click()
                device.waitForIdle()
            }
        }
    }
}
