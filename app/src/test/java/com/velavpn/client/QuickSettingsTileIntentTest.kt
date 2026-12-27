package com.velavpn.client

import android.service.quicksettings.TileService
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.ui.IncomingMainIntentAction
import com.velavpn.client.ui.MainIntentResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class QuickSettingsTileIntentTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun loadManifest(): org.w3c.dom.Document {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertNotNull("AndroidManifest.xml must be readable from test working dir", manifestFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(manifestFile!!)
    }

    private fun hasIntentFilter(
        activity: Element,
        expectedAction: String,
        expectedCategory: String,
    ): Boolean {
        val filters = activity.getElementsByTagName("intent-filter")
        for (i in 0 until filters.length) {
            val filter = filters.item(i) as Element
            val actions = filter.getElementsByTagName("action")
            val categories = filter.getElementsByTagName("category")
            var hasAction = false
            var hasCategory = false
            for (j in 0 until actions.length) {
                val action = actions.item(j) as Element
                if (action.getAttributeNS(androidNs, "name") == expectedAction) {
                    hasAction = true
                }
            }
            for (j in 0 until categories.length) {
                val category = categories.item(j) as Element
                if (category.getAttributeNS(androidNs, "name") == expectedCategory) {
                    hasCategory = true
                }
            }
            if (hasAction && hasCategory) return true
        }
        return false
    }

    @Test
    fun mainActivityDeclaresQsTilePreferencesAndNoOtherActivityDoes() {
        val doc = loadManifest()
        val activities = doc.getElementsByTagName("activity")
        var mainActivity: Element? = null

        for (i in 0 until activities.length) {
            val activity = activities.item(i) as Element
            val name = activity.getAttributeNS(androidNs, "name")
            if (name == ".ui.MainActivity") {
                mainActivity = activity
            } else {
                assertFalse(
                    "Only MainActivity should handle QS_TILE_PREFERENCES, found on $name",
                    hasIntentFilter(
                        activity,
                        MainIntentResolver.ACTION_QS_TILE_PREFERENCES,
                        "android.intent.category.DEFAULT",
                    ),
                )
            }
        }

        assertNotNull("MainActivity must be declared in AndroidManifest.xml", mainActivity)
        assertEquals("true", mainActivity!!.getAttributeNS(androidNs, "exported"))
        assertEquals("singleTop", mainActivity.getAttributeNS(androidNs, "launchMode"))
        assertTrue(
            "MainActivity must declare QS_TILE_PREFERENCES with DEFAULT category",
            hasIntentFilter(
                mainActivity,
                MainIntentResolver.ACTION_QS_TILE_PREFERENCES,
                "android.intent.category.DEFAULT",
            ),
        )
    }

    @Test
    fun mainIntentResolverMatchesTileServiceActionAndOpensHomeWithoutDeepLinkParsing() {
        assertEquals(
            TileService.ACTION_QS_TILE_PREFERENCES,
            MainIntentResolver.ACTION_QS_TILE_PREFERENCES,
        )

        assertEquals(
            IncomingMainIntentAction.OpenHome,
            MainIntentResolver.resolve(MainIntentResolver.ACTION_QS_TILE_PREFERENCES, null),
        )
        assertEquals(
            IncomingMainIntentAction.OpenHome,
            MainIntentResolver.resolve(
                MainIntentResolver.ACTION_QS_TILE_PREFERENCES,
                "vless://should-not-be-parsed",
            ),
        )
        assertEquals(
            IncomingMainIntentAction.OpenHome,
            MainIntentResolver.resolve(MainIntentResolver.ACTION_OPEN_HOME, null),
        )
        assertEquals(
            IncomingMainIntentAction.ImportDeepLink("myvpn://add/https%3A%2F%2Fexample.com%2Fsub"),
            MainIntentResolver.resolve(
                "android.intent.action.VIEW",
                "myvpn://add/https%3A%2F%2Fexample.com%2Fsub",
            ),
        )
        assertEquals(
            IncomingMainIntentAction.None,
            MainIntentResolver.resolve(null, null),
        )
    }

    @Test
    fun deepLinkParserDoesNotThrowOnQsTilePreferencesAction() {
        val parsed = DeepLinkParser.parseInput(MainIntentResolver.ACTION_QS_TILE_PREFERENCES)
        assertTrue(parsed is ImportInput.Unknown)

        val preview = DeepLinkParser.describeForConfirmation(MainIntentResolver.ACTION_QS_TILE_PREFERENCES)
        assertNotNull(preview)
    }
}
