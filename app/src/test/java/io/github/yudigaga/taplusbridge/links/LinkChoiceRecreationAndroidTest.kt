package io.github.yudigaga.taplusbridge.links

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.content.pm.PackageInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.yudigaga.taplusbridge.bridge.BridgeProvider
import io.github.yudigaga.taplusbridge.bridge.LaunchPlanner
import io.github.yudigaga.taplusbridge.browser.BrowserStore
import io.github.yudigaga.taplusbridge.config.ConfigStore
import io.github.yudigaga.taplusbridge.config.QueryCleanup
import io.github.yudigaga.taplusbridge.rules.RuleRepository
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkChoiceRecreationAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private val target = "com.ylmf.androidclient"
    private val other = "com.example.downloader"
    private val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn="
    private val ed2k = "ed2k://|file|Item.iso|123|0123456789abcdef0123456789abcdef|/"

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("config", 0).edit().clear().commit()
        context.getSharedPreferences(BrowserStore.PREFS, 0).edit().clear().commit()
        context.getSharedPreferences(RuleRepository.PREFS, 0).edit().clear().commit()
        for (name in listOf(target, other)) {
            Shadows.shadowOf(context.packageManager).installPackage(PackageInfo().apply {
                packageName = name
                applicationInfo = ApplicationInfo().apply {
                    packageName = name
                    enabled = true
                    flags = ApplicationInfo.FLAG_INSTALLED
                }
            })
        }
        val rules = RuleRepository(context)
        rules.saveManualRule(-1, "*", "magnet:", target, "none", "")
        rules.saveManualRule(-1, "*", "ed2k:", other, "none", "")
        rules.saveManualRule(-1, "*", "reader.example", target, "none", "")
    }

    private fun show(links: List<String>) = Robolectric.buildActivity(
        LinkChoiceActivity::class.java, LinkChoiceRequests.prepare(context, links, null, false),
    ).setup().also { ShadowLooper.idleMainLooper() }

    @Test fun twoUncheckedItemsStayOutOfTheDeliveredGroupAfterRecreation() {
        val links = (1..5).map { magnet + it }
        show(links + ed2k + "https://reader.example/article").use { controller ->
            compose.onNodeWithTag("drag.menu.item.1").performClick()
            compose.onNodeWithText("按规则目标分组").assertIsDisplayed()
            controller.recreate()
            compose.onNodeWithText("按规则目标分组").assertIsDisplayed()
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            compose.onNodeWithTag("drag.menu.item.0").assertIsOn().performClick()
            compose.onNodeWithTag("drag.menu.item.2").assertIsOn().performClick()
            controller.recreate()
            compose.onNodeWithTag("drag.menu.item.0").assertIsOff()
            compose.onNodeWithTag("drag.menu.item.1").assertIsOn()
            compose.onNodeWithTag("drag.menu.item.2").assertIsOff()
            val shadow = Shadows.shadowOf(controller.get())
            assertNull(shadow.nextStartedActivity)
            compose.onNodeWithTag("drag.menu.execute").performClick()
            val request = BridgeProvider.consume(context, shadow.nextStartedActivity.getStringExtra("token"))
            val expected = listOf(links[1], links[3], links[4])
            assertEquals(expected, request.getStringArrayList("links"))
            assertEquals(expected.joinToString("\n"), LaunchPlanner.plan(context, request).target().dataString)
            assertNull(shadow.nextStartedActivity)
        }
    }

    @Suppress("DEPRECATION") private fun browser(link: String) {
        val handler = ResolveInfo().apply {
            isDefault = true
            activityInfo = ActivityInfo().apply {
                packageName = other
                name = "$other.Web"
                enabled = true
                exported = true
                applicationInfo = context.packageManager.getApplicationInfo(other, 0)
            }
        }
        val pm = Shadows.shadowOf(context.packageManager)
        pm.setResolveInfosForIntent(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER), listOf(handler))
        pm.setResolveInfosForIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(other)
            .addCategory(Intent.CATEGORY_BROWSABLE), listOf(handler))
        assertTrue(BrowserStore(context).save(other))
    }

    private fun share(link: String): Intent {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
            .putExtra("source", "org.example.fake").putExtra("explicit_target", target)
        return Robolectric.buildActivity(ReceiveLinksActivity::class.java, send).create().use {
            Shadows.shadowOf(it.get()).nextStartedActivity
        }
    }

    @Test fun onlyExplicitSharedWebChoiceCanOpenTheConfiguredBrowserOnNoMatch() {
        val link = "https://ordinary.example/page?a=%2F!"
        RuleRepository(context).saveManualRule(-1, "org.example.fake", "ordinary.example", target, "none", "")
        browser(link)
        show(listOf(link)).use { controller ->
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            assertNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        }
        Robolectric.buildActivity(LinkChoiceActivity::class.java, share(link)).setup().use { controller ->
            ShadowLooper.idleMainLooper()
            val shadow = Shadows.shadowOf(controller.get())
            assertNull(shadow.nextStartedActivity)
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            val opened = shadow.nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, opened.action)
            assertEquals(other, opened.`package`)
            assertEquals(link, opened.dataString)
            assertTrue(opened.hasCategory(Intent.CATEGORY_BROWSABLE))
            assertNull(shadow.nextStartedActivity)
        }
    }

    @Test fun missingRuleTargetAndChangedBrowserCannotRedirectAShare() {
        val link = "https://ordinary.example/page"
        browser(link)
        Robolectric.buildActivity(LinkChoiceActivity::class.java, share(link)).setup().use { controller ->
            ShadowLooper.idleMainLooper()
            assertTrue(BrowserStore(context).save(""))
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            assertNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        }
        browser(link)
        RuleRepository(context).saveManualRule(-1, "*", "ordinary.example", "org.example.missing", "none", "")
        Robolectric.buildActivity(LinkChoiceActivity::class.java, share(link)).setup().use { controller ->
            ShadowLooper.idleMainLooper()
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            assertNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun sharedSingleAddressWaitsForConfirmationAndPreservesKeepOriginal() {
        val link = "https://reader.example/article?utm_source=feed&x=abc!#part;"
        ConfigStore(context).setQueryCleanup(QueryCleanup.fromEditor(true, "reader.example utm_source"))
        Robolectric.buildActivity(LinkChoiceActivity::class.java, share(link)).setup().use { controller ->
            ShadowLooper.idleMainLooper()
            assertNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
            compose.onNodeWithTag("drag.menu.original").assertIsOff().performClick()
            controller.recreate()
            compose.onNodeWithTag("drag.menu.original").assertIsOn()
            val shadow = Shadows.shadowOf(controller.get())
            assertNull(shadow.nextStartedActivity)
            compose.onNodeWithTag("drag.menu.item.0").performClick()
            val token = shadow.nextStartedActivity.getStringExtra("token")
            val choice = BridgeProvider.consume(context, token)
            assertTrue(choice.getBoolean(LaunchPlanner.KEEP_ORIGINAL))
            assertEquals(link, LaunchPlanner.plan(context, choice).target().dataString)
        }
    }

    @Test fun oversizedGroupKeepsExplicitCopyStepAndNeverLaunchesAutomatically() {
        val links = (1..5).map { magnet + it + "x".repeat(5000) }
        show(links).use { controller ->
            compose.onNodeWithTag("drag.menu.execute").performClick()
            compose.onNodeWithText("已选链接超过 24 Ki 字符，请分批添加").assertExists()
            controller.recreate()
            compose.onNodeWithText("复制已选链接").assertExists()
            compose.onNodeWithTag("drag.menu.cancel").performClick()
            assertNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun ticketCannotDeliverWhenConfigurationChangesAfterConfirmation() {
        show(listOf(magnet + "1", magnet + "2")).use { controller ->
            compose.onNodeWithTag("drag.menu.execute").performClick()
            val token = Shadows.shadowOf(controller.get()).nextStartedActivity.getStringExtra("token")
            assertNotNull(token)
            ConfigStore(context).setNativeEnabled(false)
            assertNull(BridgeProvider.consume(context, token))
        }
    }
}
