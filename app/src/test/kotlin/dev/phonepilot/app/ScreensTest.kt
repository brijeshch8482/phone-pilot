package dev.phonepilot.app

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import dev.phonepilot.core.Agent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Opens the real screens and saves pictures of them to build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h900dp-night-xxhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.pilot

    private fun picture(name: String) {
        rule.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun addApp(pkg: String, label: String) {
        val pm = shadowOf(rule.activity.packageManager)
        val name = ComponentName(pkg, "$pkg.Main")
        pm.addActivityIfNotPresent(name).applicationInfo.nonLocalizedLabel = label
        pm.addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }

    @Test fun guideExplainsEachStep() {
        rule.onNodeWithText("Turn on phone control").assertIsDisplayed()
        rule.onNodeWithText("Use Phone Pilot", substring = true).assertIsDisplayed()
        picture("guide-1-control")
        rule.onNodeWithText("Open Accessibility settings").performClick()
        assertTrue(shadowOf(rule.activity).nextStartedActivity.action == android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)

        app.control.value = ControlState.ON
        rule.onNodeWithText("Allow").assertIsDisplayed()
        picture("guide-2-battery")

        app.linux.state.value = InstallState.Failed(app.getString(R.string.no_internet))
        rule.onNodeWithText("Install ChatGPT").performScrollTo().assertIsDisplayed()
        picture("guide-3-no-internet")
        app.linux.installed.value = setOf(Agent.CLAUDE)
        app.linux.state.value = InstallState.Ready
        rule.onNodeWithText("Sign in with Claude subscription").performScrollTo().assertIsDisplayed()
        picture("guide-3-sign-in")
        app.account.type.value = AccountType.SUBSCRIPTION
        rule.onNodeWithText("Claude is ready").assertIsDisplayed()
        picture("ready")
        app.session.submit("Open YouTube and search for Arijit Singh songs")
        app.session.enqueue("Set an alarm for 6 in the morning")
        app.session.enqueue("Tell Rahul that I will be late")
        rule.onNodeWithText("2. Tell Rahul that I will be late").assertIsDisplayed()
        picture("to-do")
        app.session.stop()
        app.session.clearLog()
        rule.onNodeWithContentDescription("Settings").performClick()
        picture("settings-claude")
        app.linux.installed.value = Agent.entries.toSet()
        app.settings.chatGpt = true
        rule.onNodeWithText("ChatGPT").performClick()
        rule.onNodeWithText("Using your ChatGPT subscription").assertIsDisplayed()
        assertTrue(app.launcher.ready && app.launcher.agent == Agent.CODEX)
        picture("settings-chatgpt")
    }

    @Test @Config(qualifiers = "+hi")
    fun guideInHindi() = picture("guide-hindi")

    @Test fun paymentAppsAreShownAsBlocked() {
        listOf(
            "net.one97.paytm" to "Paytm", "com.google.android.apps.nbu.paisa.user" to "Google Pay", "com.sbi.lotusintouch" to "YONO SBI",
            "in.amazon.mShop.android.shopping" to "Amazon", "com.whatsapp" to "WhatsApp", "com.example.shop" to "Example Shop",
        ).forEach { (pkg, label) -> addApp(pkg, label) }
        rule.onNodeWithContentDescription("Settings").performClick()
        picture("settings")
        rule.onNodeWithText("See and change blocked apps").performScrollTo().performClick()
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithText("Paytm").assertIsDisplayed() }.isSuccess }
        rule.onNodeWithText("Example Shop").performClick()
        assertTrue("com.example.shop" in app.settings.blocked)
        picture("blocked-apps")
    }
}
