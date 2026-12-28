package io.github.yudigaga.taplusbridge.ui

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.view.DisplayCutout
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import io.github.yudigaga.taplusbridge.config.ConfigStore
import io.github.yudigaga.taplusbridge.config.DragSettings
import io.github.yudigaga.taplusbridge.config.ResultWindowGeometry
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings.Placement
import io.github.yudigaga.taplusbridge.config.SourceScopePolicy
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import io.github.yudigaga.taplusbridge.hook.ResultWindowLaunchAndroidTest
import io.github.yudigaga.taplusbridge.rules.RuleRepository
import io.github.yudigaga.taplusbridge.recognition.RecognitionReport
import io.github.yudigaga.taplusbridge.thaw.ThawEngine
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.io.File

@Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false, minSdk = 30)
class PreviewDisplayMetricsShadow : ShadowWindowManagerImpl() {
    @Implementation
    protected fun getMaximumWindowMetrics(): WindowMetrics {
        val cutout = DisplayCutout(Rect(12, 38, 0, 0), listOf(Rect(0, 100, 12, 150), Rect(100, 0, 160, 38)))
        val insets = WindowInsets.Builder()
            .setInsetsIgnoringVisibility(WindowInsets.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 32))
            .setDisplayCutout(cutout)
            .build()
        return WindowMetrics(Rect(0, 0, 390, 844), insets)
    }
}

/** Exercises the shipped Activity and Miuix controls with real preferences and package queries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiuixSettingsScreenTest {
    @Test fun cloudLinkHandoffIsAnIndependentImmediatelySavedBehaviorSwitch() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("toggle.cloud_handoff").assertDoesNotExist()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("toggle.cloud_handoff").assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            assertFalse(compose.activity.getSharedPreferences("config", Context.MODE_PRIVATE).getBoolean("cloud_link_handoff", true))
            assertTrue(ConfigStore(compose.activity).nativeEnabled())
        }
        compose.onNodeWithTag("rules.behavior.close").performClick()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("toggle.cloud_handoff").assertIsOff()
        capture("cloud-handoff-off")
    }

    @get:Rule(order = 0) val setup = object : ExternalResource() {
        override fun before() {
            val context = RuntimeEnvironment.getApplication()
            for (name in listOf("config", "status", "capture", RuleRepository.PREFS))
                context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            val manager = Shadows.shadowOf(context.packageManager)
            val launcher = ComponentName(context.packageName, "io.github.yudigaga.taplusbridge.ui.LauncherAlias")
            manager.addActivityIfNotPresent(launcher).apply {
                targetActivity = MainActivity::class.java.name
                applicationInfo = context.applicationInfo
                enabled = true; exported = true
            }
            context.packageManager.setComponentEnabledSetting(launcher,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
            for ((pkg, label) in listOf("tv.danmaku.bili" to "哔哩哔哩", "com.coolapk.market" to "酷安", "com.tencent.mm" to "微信")) {
                manager.installPackage(PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg; nonLocalizedLabel = label
                        flags = ApplicationInfo.FLAG_INSTALLED; enabled = pkg != "com.coolapk.market"
                    }
                })
            }
        }
        override fun after() { RuntimeEnvironment.setFontScale(1f) }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test fun overviewRulesAndRuntimeHaveOneClearSettingsDirectory() {
        compose.onNodeWithTag("toggle.enabled").assertIsDisplayed().performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).enabled()) }
        compose.onNodeWithTag("toggle.enabled").performClick()
        for (tag in listOf("toggle.capture", "toggle.lens", "toggle.recognition", "toggle.native", "drag.enabled"))
            compose.onNodeWithTag(tag).assertDoesNotExist()
        compose.onNodeWithTag("action.runtime").assertExists()
        compose.onNodeWithTag("action.about").assertExists()
        capture("home-light")
        compose.onNodeWithText("无感识别此卡片").assertDoesNotExist()
        compose.onNodeWithTag("action.generic_target").assertDoesNotExist()
        compose.onNodeWithTag("action.generic_open").assertDoesNotExist()
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.search").assertIsDisplayed()
        compose.onNodeWithText("32 条规则").assertIsDisplayed()
        capture("rules-light")
        compose.onNodeWithTag("rules.search").performTextInput("coolapk")
        compose.onNodeWithTag("rule.row.coolapk.com.com.coolapk.market").assertExists()
        compose.onNodeWithTag("nav.home").performClick()
        openOverview("runtime")
        overviewNode("action.root").assertIsDisplayed()
        compose.onNodeWithText("尚未检查 Root 授权").assertIsDisplayed()
        compose.onNodeWithTag("action.logs").assertDoesNotExist()
        compose.onNodeWithTag("action.icebox").assertDoesNotExist()
        compose.onNodeWithTag("action.capture_status").assertDoesNotExist()
        compose.onNodeWithTag("action.cancel_capture").assertDoesNotExist()
        compose.onNodeWithTag("action.help").assertDoesNotExist()
        compose.onNodeWithText("识别诊断").assertDoesNotExist()
        capture("runtime-light")
        closeOverview()
        openOverview("about")
        overviewNode("action.logs").assertIsDisplayed()
        capture("about-light")
        closeOverview()
    }

    @Test fun aboutShowsCurrentRecognitionResultAndReturnsToVersionDetails() {
        compose.runOnIdle {
            RecognitionReport.save(compose.activity, RecognitionReport.event(android.os.SystemClock.elapsedRealtime(),
                RecognitionReport.ASSIST, 0, RecognitionReport.GAP))
        }
        openOverview("about")
        overviewNode("action.logs").performClick()
        overviewNode("recognition.recent").assertIsDisplayed().assertTextContains("相邻卡片", substring = true)
        compose.onNodeWithTag("message.close").performClick()
        overviewNode("about.version").assertIsDisplayed()
        closeOverview()
    }

    @Test fun fourTopLevelTabsKeepRecognitionAndApplicationsAdjacent() {
        compose.onNodeWithTag("nav.more").assertDoesNotExist()
        compose.onNodeWithTag("nav.gestures").assertDoesNotExist()
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("page.source_scope").assertIsDisplayed()
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("page.drag").assertIsDisplayed()
        compose.onNodeWithTag("page.drag").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("page.source_scope").assertIsDisplayed()
        compose.onNodeWithTag("nav.home").performClick()
        compose.onNodeWithTag("home.source_scope").assertDoesNotExist()
        compose.onNodeWithTag("home.drag").assertDoesNotExist()
    }

    @Test @Config(sdk = [28, 32])
    fun resultWindowSettingsOpenFromRecognitionAndOnlySaveOnConfirmation() {
        val initial = ResultWindowSettings.defaults()
        compose.runOnIdle { ConfigStore(compose.activity).setResultWindowSettings(initial) }
        compose.onNodeWithTag("nav.recognition").performClick()
        val entry = "识别结果小窗"
        compose.onNodeWithTag("drag.list").performScrollToNode(hasText(entry))
        compose.onNodeWithText(entry).performClick()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            compose.onNodeWithText("当前系统版本不支持识别结果小窗").assertIsDisplayed()
            compose.onNodeWithText("保存").assertIsNotEnabled()
            compose.onNodeWithText("取消").performClick()
            compose.runOnIdle { assertEquals(initial, ConfigStore(compose.activity).getResultWindowSettings()) }
            return
        }
        compose.onNodeWithText("1500 px").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("默认使用脚本的初始位置和大小。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("蓝框显示提交给系统的范围，实际小窗由系统调整。").assertExists()
        compose.onNodeWithText("单击正常打开，长按小窗打开").assertIsDisplayed()
        setWindowPixels("宽度", 155)
        setWindowPixels("高度", 285)
        compose.onNodeWithText("单击小窗打开").performClick()
        compose.onNodeWithText("长按正常打开").assertIsDisplayed()
        compose.runOnIdle { assertEquals(initial, ConfigStore(compose.activity).getResultWindowSettings()) }
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("小窗设置").assertDoesNotExist()
        compose.runOnIdle { assertEquals(initial, ConfigStore(compose.activity).getResultWindowSettings()) }

        compose.onNodeWithText(entry).performClick()
        compose.onNodeWithText("单击正常打开，长按小窗打开").assertIsDisplayed()
        compose.onNodeWithText("单击小窗打开").performClick()
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("小窗设置").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(ResultWindowSettings(true), ConfigStore(compose.activity).getResultWindowSettings())
            assertNull(Shadows.shadowOf(compose.activity).nextStartedActivity)
        }
        compose.onNodeWithText(entry).performClick()
        compose.onNodeWithText("长按正常打开").assertIsDisplayed()
        setWindowPixels("宽度", 302)
        setWindowPixels("高度", 460)
        setWindowPixels("左边位置", 85)
        setWindowPixels("顶部位置", 15)
        compose.runOnIdle {
            assertEquals(ResultWindowSettings(true), ConfigStore(compose.activity).getResultWindowSettings())
        }
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("小窗设置").assertDoesNotExist()
        compose.runOnIdle {
            val stored = ConfigStore(compose.activity).getResultWindowSettings()
            val serialized = JSONObject(stored.toJson()).getJSONObject("initialBoundsPx")
            assertTrue(stored.swapGestures())
            assertEquals(302, serialized.getInt("width"))
            assertEquals(460, serialized.getInt("height"))
            assertEquals(85, serialized.getInt("left"))
            assertEquals(15, serialized.getInt("top"))
        }
        compose.onNodeWithText(entry).performClick()
        compose.onNodeWithText("302 px").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("460 px").performScrollTo().assertIsDisplayed()
    }

    @Test @Config(sdk = [32], shadows = [PreviewDisplayMetricsShadow::class])
    fun draggingWindowWidthFromRecognitionShowsTheRequestedBoundsPreview() {
        openResultWindowSettings()

        val slider = compose.onNodeWithContentDescription("宽度").performScrollTo()
        val previous = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        slider.performTouchInput { swipeLeft(startX = width * 0.55f, endX = width * 0.2f) }
        assertNotEquals(previous, slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription])

        compose.onNodeWithTag("result_window.preview.frame").assertIsDisplayed()
        compose.onNodeWithText("蓝框显示提交给系统的范围，实际小窗由系统调整。").assertExists()
        val frame = compose.onNodeWithTag("result_window.preview.frame").fetchSemanticsNode()
        assertEquals(Offset(200f, 400f), frame.positionOnScreen)
        assertEquals(IntSize(190, 444), frame.size)
    }

    @Test @Config(sdk = [32], qualifiers = "w844dp-h390dp-land-mdpi")
    fun landscapeDefaultPreviewUsesScriptPixelsFromTheSettingsEntry() {
        compose.runOnIdle {
            val display = checkNotNull(compose.activity.window.decorView.display)
            Shadows.shadowOf(display).setRotation(Surface.ROTATION_90)
        }
        openResultWindowSettings()
        compose.onNodeWithText("1300 px").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2167 px").performScrollTo().assertIsDisplayed()

        setWindowPixels("顶部位置", 70)
        compose.onNodeWithText("70 px").assertIsDisplayed()
        val root = compose.onNodeWithTag("settings.root").fetchSemanticsNode()
        val frame = compose.onNodeWithTag("result_window.preview.frame").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Offset(150f, 70f), frame.positionOnScreen)
        assertEquals(IntSize(root.size.width - 150, root.size.height - 70), frame.size)
        assertEquals(
            Rect(150, 70, 1450, 2237),
            ResultWindowLaunchAndroidTest.boundsInLaunchOptions(Placement(1300, 2167, 150, 70).bounds()),
        )
    }

    @Test @Config(sdk = [32], shadows = [PreviewDisplayMetricsShadow::class])
    fun windowPreviewPaintsAboveTheSettingsCardAndAllowsSliderTouches() {
        compose.runOnIdle {
            ConfigStore(compose.activity).setResultWindowSettings(
                ResultWindowSettings(false, Placement(227, 697, 88, 77)),
            )
        }
        openResultWindowSettings()
        val title = compose.onNodeWithText("小窗设置").assertIsDisplayed().fetchSemanticsNode()
        val bounds = Rect(88, 77, 390, 774)
        val borderX = bounds.left + 1
        val panelY = title.positionOnScreen.y.toInt() + title.size.height / 2
        val exposedY = bounds.top + 8
        assertTrue(panelY in (exposedY + 30) until (bounds.bottom - 2))
        val before = sampleSettingsWindow(borderX, panelY, exposedY)
        assertEquals("The sample lies on the solid settings card", before[0], before[1])
        assertNotEquals("The exposed sample lies outside the settings card", before[0], before[2])

        setWindowPixels("宽度", 302)
        val preview = compose.onNodeWithTag("result_window.preview.frame").assertIsDisplayed()
        val painted = sampleSettingsWindow(borderX, panelY, exposedY)
        assertNotEquals("The exposed segment contains the preview border", before[2], painted[2])
        assertEquals("The solid card beside the border is unchanged", before[1], painted[1])
        val readings = "before=${before.joinToString { it.toUInt().toString(16) }}, " +
            "with preview=${painted.joinToString { it.toUInt().toString(16) }}"
        assertNotEquals("The preview border must paint over the solid settings card ($readings)", before[0], painted[0])
        assertEquals("The visible border has the same color inside and outside the card", painted[2], painted[0])

        val slider = compose.onNodeWithContentDescription("宽度").performScrollTo()
        val previous = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        slider.performTouchInput { swipeLeft(startX = width * 0.8f, endX = width * 0.35f) }
        assertNotEquals(previous, slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        preview.assertIsDisplayed()
    }

    private fun sampleSettingsWindow(borderX: Int, panelY: Int, exposedY: Int): IntArray = compose.runOnIdle {
        val decor = compose.activity.window.decorView
        val origin = IntArray(2).also(decor::getLocationOnScreen)
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            decor.draw(Canvas(bitmap))
            val x = borderX - origin[0]
            intArrayOf(
                bitmap.getPixel(x, panelY - origin[1]),
                bitmap.getPixel(x + 6, panelY - origin[1]),
                bitmap.getPixel(x, exposedY - origin[1]),
            )
        } finally {
            bitmap.recycle()
        }
    }

    @Test @Config(sdk = [32], shadows = [PreviewDisplayMetricsShadow::class])
    fun windowPreviewMatchesTheLaunchBoundsAndClearsOnCancelAndSave() {
        val initial = ResultWindowSettings(false, Placement(227, 426, 50, 212))
        compose.runOnIdle {
            compose.activity.findViewById<View>(android.R.id.content).setPadding(7, 11, 0, 0)
            ConfigStore(compose.activity).setResultWindowSettings(initial)
        }
        openResultWindowSettings()
        val preview = compose.onNodeWithTag("result_window.preview.frame")
        preview.assertDoesNotExist()

        val first = Placement(302, 464, 88, 38)
        setWindowDraft(first)
        assertWindowPreview(first, Rect(88, 38, 390, 502))

        val second = Placement(189, 619, 12, 193)
        setWindowDraft(second)
        assertWindowPreview(second, Rect(12, 193, 201, 812))
        compose.runOnIdle { assertEquals(initial, ConfigStore(compose.activity).getResultWindowSettings()) }
        compose.onNodeWithText("取消").performTouchInput { click() }
        preview.assertDoesNotExist()
        compose.runOnIdle { assertEquals(initial, ConfigStore(compose.activity).getResultWindowSettings()) }

        compose.onNodeWithText("识别结果小窗").performClick()
        preview.assertDoesNotExist()
        setWindowDraft(first)
        preview.assertIsDisplayed()
        compose.onNodeWithText("保存").performTouchInput { click() }
        preview.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(ResultWindowSettings(false, first), ConfigStore(compose.activity).getResultWindowSettings())
            assertNull(Shadows.shadowOf(compose.activity).nextStartedActivity)
        }
    }

    private fun openResultWindowSettings() {
        compose.onNodeWithTag("nav.recognition").performClick()
        val entry = "识别结果小窗"
        compose.onNodeWithTag("drag.list").performScrollToNode(hasText(entry))
        compose.onNodeWithText(entry).performClick()
    }

    private fun setWindowDraft(placement: Placement) {
        setWindowPixels("宽度", placement.widthPx())
        setWindowPixels("高度", placement.heightPx())
        setWindowPixels("左边位置", placement.leftPx())
        setWindowPixels("顶部位置", placement.topPx())
    }

    private fun assertWindowPreview(placement: Placement, expected: Rect, expectedLaunch: Rect = expected) {
        val root = compose.onNodeWithTag("settings.root").fetchSemanticsNode()
        assertEquals(Offset(7f, 11f), root.positionOnScreen)
        val frame = compose.onNodeWithTag("result_window.preview.frame").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Offset(expected.left.toFloat(), expected.top.toFloat()), frame.positionOnScreen)
        assertEquals(IntSize(expected.width(), expected.height()), frame.size)
        compose.runOnIdle {
            val activity = compose.activity
            val manager = checkNotNull(activity.getSystemService(WindowManager::class.java))
            val usable = ResultWindowGeometry.usableBounds(manager.maximumWindowMetrics)
            assertEquals(Rect(12, 38, 390, 812), usable)
            assertEquals(expectedLaunch, ResultWindowLaunchAndroidTest.boundsInLaunchOptions(placement.bounds()))
            assertNull(Shadows.shadowOf(activity).nextStartedActivity)
        }
    }

    private fun setWindowPixels(label: String, pixels: Int) {
        compose.onNodeWithContentDescription(label).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            it(pixels.toFloat())
        }
    }

    @Test fun gestureDetailsStayHiddenUntilEnabledAndTargetPickerNeedsSelectedMode() {
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("drag.enabled").assertDoesNotExist()
        compose.onNodeWithTag("drag.link_probe").assertDoesNotExist()
        compose.onNodeWithTag("drag.group.recognition").assertExists()
        compose.onNodeWithTag("drag.group.timing").assertDoesNotExist()
        compose.onNodeWithTag("drag.group.directions").assertDoesNotExist()
        compose.onNodeWithTag("drag.group.share").assertDoesNotExist()
        compose.onNodeWithTag("drag.recognitionDelay.value").assertDoesNotExist()
        compose.onNodeWithTag("drag.direction.up").assertDoesNotExist()
        openDragGroup("gesture")
        dragDialogNode("drag.group.timing").assertIsDisplayed()
        compose.onNodeWithTag("drag.group.directions").assertDoesNotExist()
        compose.onNodeWithTag("drag.group.share").assertDoesNotExist()
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        compose.onNodeWithTag("drag.recognitionDelay.value").assertDoesNotExist()
        compose.onNodeWithTag("drag.direction.up").assertDoesNotExist()
        openDragGroup("timing")
        dragDialogNode("drag.recognitionDelay.value").assertIsDisplayed()
        closeDragDialog()
        openDragGroup("directions")
        dragDialogNode("drag.direction.up").assertIsDisplayed()
        closeDragDialog()
        openDragGroup("share")
        compose.onNodeWithTag("drag.share.search").assertDoesNotExist()
        dragDialogNode("drag.share.selected").performClick()
        dragDialogNode("drag.share.search").assertIsDisplayed()
        closeDragDialog()
    }

    @Test fun selectedSourceAppsStayOnMainWhileUnselectedRemainInPicker() {
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.search").assertDoesNotExist()
        compose.onNodeWithTag("source_scope.app.com.coolapk.market").assertDoesNotExist()
        openSourcePicker("com.tencent.mm")
        sourceCandidate("com.tencent.mm").performClick()
        compose.onNodeWithTag("source_scope.candidate.com.tencent.mm").assertDoesNotExist()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).sourceScope().managed) }
        closeSourcePicker()
        scopeNode("source_scope.app.com.tencent.mm").assertIsOn()
        compose.onNodeWithTag("source_scope.app.com.coolapk.market").assertDoesNotExist()
        capture("source-scope-selected-light")
        openSourcePicker("com.")
        compose.onNodeWithTag("source_scope.candidate.com.tencent.mm").assertDoesNotExist()
        sourceCandidate("com.coolapk.market").assertIsOff()
        capture("source-scope-picker-light")
        closeSourcePicker()
        scopeNode("source_scope.app.com.tencent.mm").performClick()
        compose.onNodeWithTag("source_scope.app.com.tencent.mm").assertDoesNotExist()
    }

    @Test fun normalSystemSyncHasNoFrozenModuleOption() {
        openOverview("runtime")
        compose.onNodeWithTag("toggle.independent").assertDoesNotExist()
        overviewNode("action.runtime_sync").assertIsDisplayed()
        compose.onNodeWithText("系统已确认配置，可冻结本体").assertDoesNotExist()
        capture("runtime-sync-light")
        closeOverview()
    }

    @Test fun launcherIconSwitchHidesOnlyTheLauncherAliasAndRestoresIt() {
        val packages = compose.activity.packageManager
        val alias = ComponentName(compose.activity.packageName, "io.github.yudigaga.taplusbridge.ui.LauncherAlias")
        val main = ComponentName(compose.activity, MainActivity::class.java)
        val mainState = packages.getComponentEnabledSetting(main)
        val packageState = packages.getApplicationEnabledSetting(compose.activity.packageName)
        compose.onNodeWithTag("toggle.hide_launcher_icon").assertDoesNotExist()
        openOverview("runtime")
        overviewNode("toggle.hide_launcher_icon").assertIsOff()
        compose.onNodeWithText("隐藏模块应用图标").assertIsDisplayed()
        overviewNode("toggle.hide_launcher_icon").performClick().assertIsOn()
        compose.runOnIdle {
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, packages.getComponentEnabledSetting(alias))
            assertEquals("Hiding the icon must leave MainActivity available to module settings", mainState,
                packages.getComponentEnabledSetting(main))
            assertTrue(packages.getActivityInfo(main, PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
            assertEquals("The module package must stay enabled", packageState,
                packages.getApplicationEnabledSetting(compose.activity.packageName))
            assertTrue(packages.getApplicationInfo(compose.activity.packageName, 0).enabled)
        }
        capture("runtime-launcher-hidden")
        closeOverview()
        openOverview("runtime")
        overviewNode("toggle.hide_launcher_icon").assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            assertTrue(packages.getComponentEnabledSetting(alias) in setOf(
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.COMPONENT_ENABLED_STATE_ENABLED))
            assertTrue(packages.getActivityInfo(alias, 0).enabled)
            assertEquals(mainState, packages.getComponentEnabledSetting(main))
            assertEquals(packageState, packages.getApplicationEnabledSetting(compose.activity.packageName))
        }
        closeOverview()
    }

    @Test fun lensSwitchPersistsAndRemainsIndependentOfLinkRouting() {
        compose.onNodeWithTag("toggle.lens").assertDoesNotExist()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("images")
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).lensEnabled()) }
        dragDialogNode("recognition.lens").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertFalse(ConfigStore(compose.activity).lensEnabled())
            assertTrue(ConfigStore(compose.activity).enabled())
        }
        dragDialogNode("recognition.lens").performClick()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).lensEnabled()) }
        closeDragDialog()
    }

    @Test fun recognitionControlsHaveOneEditorAndOverviewTracksSavedValuesAcrossPages() {
        compose.onNodeWithTag("toggle.lens").assertDoesNotExist()
        compose.onNodeWithTag("toggle.recognition").assertDoesNotExist()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("images")
        dragDialogNode("recognition.lens").assertIsOn().performClick()
        dragDialogNode("recognition.screenshot").assertIsOff().performClick()
        closeDragDialog()
        compose.onNodeWithTag("nav.home").performClick()
        overviewSummary("overview.lens").assertTextContains("已关闭", substring = true)
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("recognition")
        dragDialogNode("toggle.recognition").assertIsOn().performClick()
        dragDialogNode("recognition.channel.native").assertIsOn().performClick().assertIsOff()
        dragDialogNode("recognition.channel.assist").assertIsOn().assertIsEnabled()
        dragDialogNode("toggle.recognition").performClick()
        dragDialogNode("recognition.channel.native").assertIsOff()
        dragDialogNode("toggle.recognition").performClick()
        closeDragDialog()
        compose.onNodeWithTag("nav.home").performClick()
        overviewSummary("overview.recognition").assertTextContains("已关闭", substring = true)
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("gesture")
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        closeDragDialog()
        compose.onNodeWithTag("nav.home").performClick()
        overviewSummary("overview.drag").assertTextContains("已关闭", substring = true)
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("drag.save").performClick()
        compose.onNodeWithTag("nav.home").performClick()
        overviewSummary("overview.drag").assertTextContains("已开启", substring = true)
        compose.runOnIdle {
            val config = ConfigStore(compose.activity)
            assertFalse(config.lensEnabled()); assertFalse(config.recognitionEnabled())
            assertTrue(config.scopeCaptureEnabled()); assertTrue(config.getDragSettings().enabled)
            assertFalse(config.recognitionChannels().enabled(io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel.NATIVE))
        }
    }

    @Test fun chatCardAdapterRequiresVisibleTapPermissionAndDoesNotRewriteItsDependencyChoices() {
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        compose.onNodeWithTag("toggle.capture").assertDoesNotExist()
        dragDialogNode("drag.link_probe").assertIsOff().performClick()
        dragDialogNode("toggle.capture").assertIsOn().assertIsEnabled().performClick().assertIsOff()
        dragDialogNode("drag.link_probe").performClick()
        compose.onNodeWithTag("toggle.capture").assertDoesNotExist()
        closeDragDialog()
        openDragGroup("recognition")
        dragDialogNode("toggle.recognition").performClick()
        closeDragDialog()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").performClick()
        dragDialogNode("toggle.capture").assertIsOff().assertIsNotEnabled().performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width - 42f, height / 2f))
        }.assertIsOff()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).captureEnabled()) }
        closeDragDialog()
        openDragGroup("recognition")
        dragDialogNode("toggle.recognition").performClick()
        closeDragDialog()
        compose.onNodeWithTag("nav.home").performClick()
        compose.onNodeWithTag("toggle.enabled").performClick()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("toggle.capture").assertIsOff().assertIsNotEnabled().performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width - 42f, height / 2f))
        }.assertIsOff()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).captureEnabled()) }
        closeDragDialog()
        compose.runOnIdle {
            val config = ConfigStore(compose.activity)
            assertFalse(config.enabled()); assertTrue(config.recognitionEnabled())
            assertFalse(config.captureEnabled()); assertTrue(config.scopeLinkProbeEnabled())
            assertTrue(config.lensEnabled())
        }
    }

    @Test fun ruleOpeningBehaviorSavesImmediatelyAndManagementToolsStayCollected() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("toggle.native").assertDoesNotExist()
        compose.onNodeWithTag("rules.import").assertDoesNotExist()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("toggle.native").assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).nativeEnabled()) }
        compose.onNodeWithTag("rules.behavior.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("rules.manage").performClick()
        compose.onNodeWithTag("rules.online").assertExists()
        compose.onNodeWithTag("rules.import").assertExists()
        compose.onNodeWithTag("rules.export").assertExists()
        compose.onNodeWithTag("rules.clear").assertExists()
        compose.onNodeWithTag("settings.backup").assertExists()
        compose.onNodeWithTag("settings.restore").assertExists()
        compose.onNodeWithTag("rules.manage.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("toggle.native").assertIsOff()
        compose.onNodeWithTag("rules.behavior.close").performClick()
    }

    @Test fun cleanupEditorShowsBuiltInsAndAllowsSavingWithoutManualRules() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.enabled").assertIsOn()
        compose.onNodeWithTag("cleanup.builtins").performClick()
        compose.onNodeWithTag("cleanup.common").assertTextContains("utm_source", substring = true)
            .assertTextContains("msclkid", substring = true)
        compose.onNodeWithTag("cleanup.sites").assertTextContains("bilibili.com", substring = true)
            .assertTextContains("igsh", substring = true)
        compose.onNodeWithTag("cleanup.builtins").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.common").assertDoesNotExist()
        compose.onNodeWithTag("cleanup.save").performClick()
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.enabled").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag("cleanup.save").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).queryCleanup().enabled()) }
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.enabled").assertIsOff().performClick()
        compose.onNodeWithTag("cleanup.save").performClick()
        compose.runOnIdle {
            val cleanup = ConfigStore(compose.activity).queryCleanup()
            assertEquals("", cleanup.editorText())
            assertEquals("https://youtu.be/abc", cleanup.clean("https://youtu.be/abc?si=1"))
        }
    }

    @Test fun cleanupTrialUsesTheDraftAndExplainsExclusionsWithoutSaving() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.rules").performScrollTo().performTextReplacement("article.example extra")
        compose.onNodeWithTag("cleanup.url").performScrollTo()
            .performTextReplacement("https://article.example/p?extra=abc&pwd=123")
        compose.onNodeWithTag("cleanup.try").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.removed").assertTextContains("extra", substring = true)
        compose.onNodeWithTag("cleanup.result").assertTextContains("https://article.example/p?pwd=123")
        compose.onNodeWithTag("cleanup.exceptions").performScrollTo().performTextReplacement("article.example")
        compose.onNodeWithTag("cleanup.result").assertDoesNotExist()
        compose.onNodeWithTag("cleanup.try").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.reason").assertTextContains("例外", substring = true)
        compose.onNodeWithTag("cleanup.cancel").performClick()
        compose.runOnIdle {
            val cleanup = ConfigStore(compose.activity).queryCleanup()
            assertEquals("", cleanup.editorText())
            assertEquals("", cleanup.exceptionsText())
        }
    }

    @Test fun cleanupEditorValidatesBeforeSavingAndCanCancelWithoutChanges() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.behavior").performClick()
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.enabled").assertIsOn().performClick()
        compose.onNodeWithTag("cleanup.rules").performScrollTo().performTextReplacement("article.example token")
        compose.onNodeWithTag("cleanup.save").performClick()
        compose.onNodeWithTag("cleanup.error").assertExists()
        compose.onNodeWithTag("cleanup.cancel").performClick()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).queryCleanup().enabled()) }
        compose.onNodeWithTag("rules.cleanup").performScrollTo().performClick()
        compose.onNodeWithTag("cleanup.enabled").assertIsOn()
        compose.onNodeWithTag("cleanup.rules").performScrollTo().performTextReplacement("article.example extra")
        compose.onNodeWithTag("cleanup.save").performClick()
        compose.runOnIdle {
            val cleanup = ConfigStore(compose.activity).queryCleanup()
            assertEquals("article.example extra", cleanup.editorText())
            assertEquals("https://article.example/", cleanup.clean("https://article.example/?utm_source=abc&extra=1"))
        }
    }

    @Test fun timingPresetsPreviewBothStagesAndPreserveTheCustomDraft() {
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("timing")
        dragDialogNode("drag.recognitionDelay.up").performClick()
        dragDialogNode("drag.preset.fast").performClick()
        dragDialogNode("drag.recognitionDelay.value").assertTextContains("500 毫秒")
        dragDialogNode("drag.dragDelay.value").assertTextContains("500 毫秒")
        dragDialogNode("drag.estimate").assertTextContains("预计", substring = true)
        dragDialogNode("drag.preset.standard").performClick()
        dragDialogNode("drag.recognitionDelay.value").assertTextContains("2000 毫秒")
        dragDialogNode("drag.preset.custom").performClick()
        dragDialogNode("drag.recognitionDelay.value").assertTextContains("2050 毫秒")
        closeDragDialog()
        compose.runOnIdle { assertEquals(2000, ConfigStore(compose.activity).getDragSettings().recognitionDelayMillis) }
    }

    @Test fun dragDraftCanBeCancelledAndSavedWithFourIndependentActions() {
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("drag.save").assertTextContains("保存手势")
        compose.onNodeWithTag("drag.back").assertTextContains("放弃手势")
        openDragGroup("gesture")
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        closeDragDialog()
        openDragGroup("directions")
        dragDialogNode("drag.direction.up").performClick()
        dragDialogNode("drag.action.rules").performClick()
        closeDragDialog()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).getDragSettings().enabled) }
        compose.onNodeWithTag("drag.back").performClick()
        openDragGroup("gesture")
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        closeDragDialog()
        openDragGroup("directions")
        dragDialogNode("drag.direction.up").performClick()
        dragDialogNode("drag.action.rules").performClick()
        closeDragDialog()
        openDragGroup("timing")
        dragDialogNode("drag.recognition_hint").assertTextContains("提前松手留给系统长按菜单", substring = true)
        dragDialogNode("drag.recognitionDelay.up").performClick()
        dragDialogNode("drag.dragDelay.up").performClick()
        closeDragDialog()
        capture("drag-light")
        compose.onNodeWithTag("drag.save").performClick()
        compose.runOnIdle {
            val saved = ConfigStore(compose.activity).getDragSettings()
            assertTrue(saved.enabled); assertEquals("rules", saved.up)
            assertEquals("share", saved.down); assertEquals("lens", saved.left); assertEquals("translate", saved.right)
            assertEquals(2_050, saved.recognitionDelayMillis); assertEquals(2_050, saved.dragDelayMillis)
        }
    }

    @Test fun dragShareSelectionCanBeReorderedAndAnEmptySelectedMenuIsExplicit() {
        compose.runOnIdle {
            ConfigStore(compose.activity).setDragSettings(DragSettings(true, "portal", "share", "lens", "translate", true,
                listOf("com.example.first/com.example.first.Share", "com.example.second/com.example.second.Share")))
        }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("share")
        dragDialogNode("drag.share.down.com.example.first/com.example.first.Share").performClick()
        capture("drag-share-light")
        closeDragDialog()
        compose.onNodeWithTag("drag.save").performClick()
        compose.runOnIdle {
            val targets = ConfigStore(compose.activity).getDragSettings().shareTargets
            assertEquals(listOf("com.example.second/com.example.second.Share", "com.example.first/com.example.first.Share"), targets)
        }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("share")
        for (component in listOf("com.example.first/com.example.first.Share", "com.example.second/com.example.second.Share")) {
            dragDialogNode("drag.share.target.$component").performClick()
        }
        dragDialogNode("drag.share.empty").assertIsDisplayed()
        closeDragDialog()
        compose.onNodeWithTag("drag.save").performClick()
        compose.runOnIdle {
            assertTrue(ConfigStore(compose.activity).getDragSettings().shareOnlySelected)
            assertTrue(ConfigStore(compose.activity).getDragSettings().shareTargets.isEmpty())
        }
    }

    @Test fun groupedGestureDialogsKeepDraftsAndReturnToDirections() {
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("drag.enabled").assertDoesNotExist()
        compose.onNodeWithTag("drag.link_probe").assertDoesNotExist()
        for (group in listOf("recognition", "images", "probe", "gesture"))
            compose.onNodeWithTag("drag.list").performScrollToNode(hasTestTag("drag.group.$group"))
        capture("main-light")
        openDragGroup("recognition")
        dragDialogNode("recognition.channel.native").assertIsOn()
        capture("dialog-recognition")
        closeDragDialog()
        openDragGroup("images")
        dragDialogNode("recognition.lens").assertIsOn()
        capture("dialog-images")
        closeDragDialog()
        openDragGroup("gesture")
        dragDialogNode("drag.group.timing").assertIsDisplayed()
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        closeDragDialog()
        openDragGroup("timing")
        dragDialogNode("drag.recognitionDelay.up").performClick()
        capture("dialog-timing")
        closeDragDialog()
        compose.runOnIdle {
            assertFalse(ConfigStore(compose.activity).getDragSettings().enabled)
            assertEquals(2_000, ConfigStore(compose.activity).getDragSettings().recognitionDelayMillis)
        }
        openDragGroup("timing")
        dragDialogNode("drag.recognitionDelay.value").assertTextContains("2050", substring = true)
        closeDragDialog()
        openDragGroup("directions")
        dragDialogNode("drag.direction.up").performClick()
        dragDialogNode("drag.action.rules").assertExists()
        compose.onNodeWithTag("drag.direction.back").assertIsDisplayed().performClick()
        dragDialogNode("drag.direction.up").performClick()
        dragDialogNode("drag.action.rules").performClick()
        dragDialogNode("drag.direction.up").assertTextContains("按模块规则", substring = true)
        compose.onAllNodesWithTag("drag.dialog.list").assertCountEquals(1)
        capture("dialog-directions")
        closeDragDialog()
        openDragGroup("share")
        dragDialogNode("drag.share.selected").performClick()
        dragDialogNode("drag.share.empty").assertIsDisplayed()
        capture("dialog-share")
        closeDragDialog()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).getDragSettings().shareOnlySelected) }
        openDragGroup("share")
        dragDialogNode("drag.share.selected").assertIsSelected()
        closeDragDialog()
        compose.onNodeWithTag("drag.back").performClick()
        openDragGroup("gesture")
        dragDialogNode("drag.enabled").assertIsOff().performClick()
        closeDragDialog()
        openDragGroup("directions")
        dragDialogNode("drag.direction.up").performClick()
        pressBack()
        dragDialogNode("drag.direction.up").assertIsDisplayed()
        compose.onNodeWithTag("drag.action.rules").assertDoesNotExist()
        pressBack()
        dragDialogNode("drag.enabled").assertIsOn()
        compose.onNodeWithTag("drag.group.directions").assertExists()
        pressBack()
        compose.onNodeWithTag("drag.dialog.list").assertDoesNotExist()
        compose.onNodeWithTag("page.drag").assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag("page.home").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-mdpi")
    fun compactDarkLargeGestureDialogsKeepScrollingAndFooterUsable() {
        compose.runOnIdle { RuntimeEnvironment.setFontScale(1.5f) }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("gesture")
        dragDialogNode("drag.enabled").performClick()
        closeDragDialog()
        openDragGroup("timing")
        dragDialogNode("drag.dragDelay.up").assertIsDisplayed().performClick()
        dragDialogNode("drag.recognition_hint").assertIsDisplayed()
        compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed()
        closeDragDialog()

        openDragGroup("directions")
        dragDialogNode("drag.direction.right").performClick()
        dragDialogNode("drag.action.none").assertIsDisplayed()
        compose.onNodeWithTag("drag.direction.back").assertIsDisplayed().performClick()
        dragDialogNode("drag.direction.right").assertIsDisplayed()
        closeDragDialog()

        openDragGroup("images")
        dragDialogNode("recognition.lens").assertIsDisplayed()
        compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed()
        capture("dark-large")
        closeDragDialog()
        openDragGroup("recognition")
        dragDialogNode("recognition.channel.native").assertIsDisplayed()
        closeDragDialog()

        openDragGroup("share")
        dragDialogNode("drag.share.selected").performClick()
        dragDialogNode("drag.share.search").assertIsDisplayed()
        compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed()
        closeDragDialog()
        compose.onNodeWithTag("drag.save").assertIsDisplayed().performClick()
        compose.runOnIdle {
            val saved = ConfigStore(compose.activity).getDragSettings()
            assertTrue(saved.enabled); assertEquals(2_050, saved.dragDelayMillis)
        }
    }

    @Test fun perAppDirectionAndResetDoNotReplaceTheGlobalGesture() {
        compose.onNodeWithTag("nav.apps").performClick()
        scopeNode("source_scope.policies").performClick()
        compose.onNodeWithTag("policy.search").performTextReplacement("com.tencent.mm")
        val entry = "policy.app.com.tencent.mm"
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(entry).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(entry).performClick()
        compose.onNodeWithTag("policy.list").performScrollToNode(hasTestTag("policy.direction.up"))
        compose.onNodeWithTag("policy.direction.up").performClick()
        compose.onNodeWithTag("policy.actions").performScrollToNode(hasTestTag("policy.action.copy_clean"))
        compose.onNodeWithTag("policy.action.copy_clean").performClick()
        compose.onNodeWithTag("policy.save").performClick()
        compose.runOnIdle {
            val config = ConfigStore(compose.activity)
            assertEquals("copy_clean",config.getDragSettings("com.tencent.mm").up)
            assertEquals("portal",config.getDragSettings().up)
        }
        compose.onNodeWithTag(entry).performClick()
        compose.onNodeWithTag("policy.list").performScrollToNode(hasTestTag("policy.reset"))
        compose.onNodeWithTag("policy.reset").performClick()
        compose.onNodeWithTag("policy.save").performClick()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).appPolicies().packages().isEmpty()) }
    }

    @Test fun appPolicySavesOnlyExplicitChoicesAndPreservesScopeAndGlobalTiming() {
        compose.onNodeWithTag("nav.apps").performClick()
        scopeNode("source_scope.policies").performClick()
        compose.onNodeWithTag("policy.search").performTextReplacement("com.tencent.mm")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("policy.app.com.tencent.mm").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("policy.app.com.tencent.mm").performClick()
        fun choice(tag: String) {
            compose.onNodeWithTag("policy.list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performClick()
        }
        choice("policy.ocr.off")
        choice("policy.probe.on")
        choice("policy.preset.fast")
        choice("policy.dragDelay.inherit")
        compose.onNodeWithTag("policy.save").performClick()
        compose.runOnIdle {
            val config = ConfigStore(compose.activity)
            assertEquals(io.github.yudigaga.taplusbridge.config.AppPolicies.Overrides(false, true, 500, null),
                config.appPolicies().get("com.tencent.mm"))
            assertFalse(config.sourceScope().managed)
            assertFalse(config.scopeLinkProbeEnabled())
            assertEquals(2000, config.getDragSettings().recognitionDelayMillis)
        }
        compose.onNodeWithTag("policy.app.com.tencent.mm").performClick()
        choice("policy.reset")
        compose.onNodeWithTag("policy.save").performClick()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).appPolicies().packages().isEmpty()) }
    }

    @Test fun sourceScopeDraftCanBeCancelledWithoutTakingOverTheHostSettings() {
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.hint").assertTextContains("保存后接管传送门的应用范围", substring = true)
        scopeNode("source_scope.mode.WHITELIST").performClick()
        openSourcePicker("微信")
        sourceCandidate("com.tencent.mm").performClick()
        closeSourcePicker()
        scopeNode("source_scope.app.com.tencent.mm").assertIsOn()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).sourceScope().managed) }
        compose.onNodeWithTag("source_scope.back").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).sourceScope().managed) }
        compose.onNodeWithTag("nav.apps").performClick()
        scopeNode("source_scope.mode.BLACKLIST").assertIsSelected()
        scopeNode("source_scope.selection").assertTextContains("已选 0 个应用", substring = true)
    }

    @Test fun sourceScopeModesKeepSeparateSearchableDraftsAndSaveBothLists() {
        compose.onNodeWithTag("nav.apps").performClick()
        openSourcePicker("com.tencent.mm")
        sourceCandidate("com.tencent.mm").performClick()
        closeSourcePicker()
        scopeNode("source_scope.mode.WHITELIST").performClick()
        openSourcePicker("哔哩")
        sourceCandidate("tv.danmaku.bili").performClick()
        closeSourcePicker()
        scopeNode("source_scope.mode.BLACKLIST").performClick()
        scopeNode("source_scope.app.com.tencent.mm").assertIsOn()
        compose.onNodeWithTag("source_scope.app.tv.danmaku.bili").assertDoesNotExist()
        scopeNode("source_scope.mode.WHITELIST").performClick()
        scopeNode("source_scope.app.tv.danmaku.bili").assertIsOn()
        capture("source-scope-light")
        compose.onNodeWithTag("source_scope.save").performClick()
        scopeNode("source_scope.hint").assertTextContains("修改暂存", substring = true)
        compose.runOnIdle {
            val scope = ConfigStore(compose.activity).sourceScope()
            assertTrue(scope.managed); assertEquals(SourceScopePolicy.Mode.WHITELIST, scope.mode)
            assertEquals(setOf("com.tencent.mm"), scope.blacklist)
            assertEquals(setOf("tv.danmaku.bili"), scope.whitelist)
        }
        compose.onNodeWithTag("nav.home").performClick()
        compose.onNodeWithText("白名单 · 仅 1 个应用生效").assertExists()
        compose.onNodeWithTag("nav.apps").performClick()
        scopeNode("source_scope.mode.WHITELIST").assertIsSelected()
        scopeNode("source_scope.app.tv.danmaku.bili").assertIsOn()
    }

    @Test fun sourceScopeSuccessfulSaveRefreshesManagedHintAndClearsRepairedConfigurationError() {
        compose.runOnIdle {
            compose.activity.getSharedPreferences("config", Context.MODE_PRIVATE).edit()
                .putString(SourceScopePolicy.KEY, "broken scope configuration").commit()
        }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("nav.apps").performClick()
        scopeNode("source_scope.configuration_error").assertTextContains("配置损坏", substring = true)
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.onNodeWithTag("source_scope.configuration_error").assertDoesNotExist()
        scopeNode("source_scope.hint").assertTextContains("修改暂存", substring = true)
        compose.onNodeWithTag("source_scope.save").assertTextContains("保存名单")
        compose.onNodeWithTag("source_scope.back").assertTextContains("放弃名单")
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).sourceScope().managed) }
    }

    @Test fun linkToolsSwitchSavesImmediatelyAndReflectsExternalChanges() {
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("recognition")
        dragDialogNode("toggle.link_tools").assertIsOn().performClick().assertIsOff()
        compose.runOnIdle {
            val config = ConfigStore(compose.activity)
            assertFalse(config.linkToolsEnabled())
            assertTrue(config.recognitionEnabled())
        }
        closeDragDialog()
        compose.onNodeWithTag("drag.back").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("recognition")
        dragDialogNode("toggle.link_tools").assertIsOff()
        compose.runOnIdle { ConfigStore(compose.activity).setLinkToolsEnabled(true) }
        dragDialogNode("toggle.link_tools").assertIsOn()
    }

    @Test fun allRecognitionSourcesAreIndependentImmediateSwitchesEvenWithDragDisabled() {
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).getDragSettings().enabled) }
        openDragGroup("recognition")
        for (channel in listOf("native", "assist", "ocr", "server", "segment", "clipboard")) {
            dragDialogNode("recognition.channel.$channel").assertIsOn().performClick().assertIsOff()
            compose.runOnIdle {
                val raw = ConfigStore(compose.activity).let { compose.activity.getSharedPreferences("config", 0).getString("recognition_channels", null) }
                assertFalse(org.json.JSONObject(raw!!).getBoolean(channel))
            }
        }
        capture("recognition-channels-light")
        closeDragDialog()
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.capture_fallback").assertDoesNotExist()
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.onNodeWithTag("nav.recognition").performClick()
        compose.onNodeWithTag("drag.back").performClick()
        compose.onNodeWithTag("drag.save").performClick()
        compose.runOnIdle {
            val raw = compose.activity.getSharedPreferences("config", 0).getString("recognition_channels", null)
            assertTrue(org.json.JSONObject(raw!!).keys().asSequence().all { !org.json.JSONObject(raw).getBoolean(it) })
        }
    }

    @Test fun screenshotFallbackSavesImmediatelyAndAppDraftCannotOverwriteIt() {
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.capture_fallback").assertDoesNotExist()
        compose.onNodeWithTag("source_scope.mode.WHITELIST").performClick()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("images")
        dragDialogNode("recognition.screenshot").assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).scopeCaptureEnabled()) }
        closeDragDialog()
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.runOnIdle {
            assertTrue(ConfigStore(compose.activity).scopeCaptureEnabled())
            assertEquals(SourceScopePolicy.Mode.WHITELIST, ConfigStore(compose.activity).sourceScope().mode)
        }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("images")
        dragDialogNode("recognition.screenshot").assertIsOn().performClick().assertIsOff()
        closeDragDialog()
        compose.onNodeWithTag("drag.back").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).scopeCaptureEnabled()) }
    }

    @Test fun savedSupplementalTapShowsWhetherTheSystemHasConfirmedItsConfiguration() {
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").performClick()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
        closeDragDialog()
        compose.onNodeWithTag("drag.list").performScrollToNode(hasTestTag("drag.runtime_status"))
        compose.onNodeWithTag("drag.runtime_status").assertTextContains("系统", substring = true)
        compose.onNodeWithTag("drag.save").performClick()
    }

    @Test fun supplementalTapSaveErrorsRemainVisibleWhenDraggingIsDisabled() {
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").performClick()
        closeDragDialog()
        compose.runOnIdle {
            org.robolectric.util.ReflectionHelpers.getField<SettingsController>(compose.activity, "settings").close()
        }
        compose.onNodeWithTag("drag.save").performClick()
        compose.onNodeWithTag("drag.error").assertIsDisplayed().assertTextEquals("页面已关闭")
        compose.runOnIdle {
            assertFalse(ConfigStore(compose.activity).getDragSettings().enabled)
            assertTrue(ConfigStore(compose.activity).scopeLinkProbeEnabled())
        }
    }

    @Test fun turningTapOffPersistsImmediatelyWithoutSaveAndSurvivesNavigationAndRecreation() {
        compose.runOnIdle { ConfigStore(compose.activity).setScopeLinkProbeEnabled(true) }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { assertFalse("The displayed OFF state must already be durable", ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
        closeDragDialog()
        compose.onNodeWithTag("drag.back").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOff()
        closeDragDialog()
        compose.onNodeWithTag("drag.save").performClick()
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOff()
        closeDragDialog()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
    }

    @Test fun tappingTheActualSwitchThumbCommitsExactlyOneToggle() {
        compose.runOnIdle { ConfigStore(compose.activity).setScopeLinkProbeEnabled(true) }
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width - 40f, height / 2f))
        }
        compose.onNodeWithTag("drag.link_probe").assertIsOff()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
        closeDragDialog()
    }

    @Test fun supplementalTapLivesInRecognitionAndApplicationDraftCannotOverwriteIt() {
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.link_probe").assertDoesNotExist()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertTrue(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
        closeDragDialog()
        compose.onNodeWithTag("drag.back").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOn()
        closeDragDialog()
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.onNodeWithTag("nav.recognition").performClick()
        openDragGroup("probe")
        dragDialogNode("drag.link_probe").assertIsOn().performClick().assertIsOff()
        closeDragDialog()
        compose.onNodeWithTag("drag.save").performClick()
        compose.runOnIdle { assertFalse(ConfigStore(compose.activity).scopeLinkProbeEnabled()) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-mdpi")
    fun sourceScopeRetainsMissingSelectionsAndLetsUsersRemoveThemAtLargeText() {
        compose.runOnIdle {
            RuntimeEnvironment.setFontScale(1.5f)
            ConfigStore(compose.activity).saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,
                listOf("com.example.missing", "com.example.keep"), listOf("com.tencent.mm"))
        }
        compose.onNodeWithTag("nav.apps").performClick()
        compose.onNodeWithTag("source_scope.save").assertIsDisplayed()
        assertActionsBelowTitle("生效应用", "source_scope.save")
        compose.onNodeWithTag("source_scope.search").assertDoesNotExist()
        scopeNode("source_scope.app.com.example.missing").assertIsOn().performClick()
        compose.onNodeWithTag("source_scope.app.com.example.missing").assertDoesNotExist()
        scopeNode("source_scope.app.com.example.keep").assertIsOn()
        capture("source-scope-dark-large")
        openSourcePicker("微信")
        sourceCandidate("com.tencent.mm").assertIsOff()
        compose.onNodeWithTag("source_scope.picker.close").assertIsDisplayed()
        capture("source-scope-picker-dark-large")
        closeSourcePicker()
        compose.onNodeWithTag("source_scope.save").performClick()
        compose.runOnIdle {
            val scope = ConfigStore(compose.activity).sourceScope()
            assertEquals(setOf("com.example.keep"), scope.blacklist)
            assertEquals(setOf("com.tencent.mm"), scope.whitelist)
        }
    }

    @Test fun newlyAddedApplicationCanBeRemovedWithoutOpeningItsEditor() {
        val target = "com.tencent.mm"
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.add").performClick()
        compose.onNodeWithTag("editor.pick_target").performClick()
        compose.onNodeWithTag("picker.search").performTextInput(target)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("picker.$target").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("picker.$target").performClick()
        compose.onNodeWithTag("editor.host").performTextInput("reader.example")
        compose.onNodeWithTag("editor.save").performClick()
        compose.onNodeWithTag("rule.row.reader.example.$target").assertDoesNotExist()
        compose.onNodeWithTag("rules.list").performScrollToNode(hasTestTag("rule.delete.$target"))
        compose.onNodeWithTag("rule.delete.$target").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("确定").performClick()
        compose.onNodeWithTag("rule.target.$target").assertDoesNotExist()
        compose.runOnIdle { assertTrue(RuleRepository(compose.activity).manualRules().isEmpty()) }
    }

    @Test fun deleteTargetFromItsCardCanBeCancelledAndRemovesOnlyItsManualRules() {
        val target = "com.tencent.mm"
        compose.runOnIdle {
            val store = RuleRepository(compose.activity)
            store.saveManualRule(-1, "*", "reader.example", target, "none", "")
            store.saveManualRule(-1, "com.example.source", "ed2k:", target, "none", "")
            store.saveManualRule(-1, "*", "reader.example", "com.coolapk.market", "none", "")
        }
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.search").performTextInput("reader.example")
        val list = compose.onNodeWithTag("rules.list")
        list.performScrollToNode(hasTestTag("rule.delete.$target"))
        val delete = compose.onNodeWithTag("rule.delete.$target")
        delete.performScrollTo().assertIsDisplayed()
        capture("rule-delete")
        delete.performClick()
        compose.onNodeWithText("2 条手动规则", substring = true).assertIsDisplayed()
        capture("rule-delete-confirm")
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals(3, RuleRepository(compose.activity).manualRules().size) }
        list.performScrollToNode(hasTestTag("rule.delete.$target"))
        delete.performScrollTo().performClick()
        compose.onNodeWithText("确定").performClick()
        compose.onNodeWithTag("rule.target.$target").assertDoesNotExist()
        list.performScrollToNode(hasTestTag("rule.row.reader.example.com.coolapk.market"))
        compose.onNodeWithTag("rule.row.reader.example.com.coolapk.market").assertExists()
        compose.runOnIdle {
            val store = RuleRepository(compose.activity)
            assertEquals("com.coolapk.market", store.manualRules().single().targetPackage)
            assertTrue(store.effectiveRules().none { it.targetPackage == target })
        }
    }

    @Test fun deletingManualRulesFromAMixedCardKeepsTheOnlineTargetAndItsSwitch() {
        val target = "com.coolapk.market"
        compose.runOnIdle {
            val store = RuleRepository(compose.activity)
            store.saveManualRule(-1, "*", "reader.example", target, "none", "")
            store.setTargetEnabled(target, false)
        }
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.search").performTextInput("coolapk")
        compose.onNodeWithTag("rule.delete.$target").performScrollTo().performClick()
        compose.onNodeWithText("保留 1 条在线规则", substring = true).assertIsDisplayed()
        compose.onNodeWithText("确定").performClick()
        compose.onNodeWithTag("rule.row.coolapk.com.$target").assertExists()
        compose.onNodeWithTag("rule.delete.$target").assertDoesNotExist()
        compose.onNodeWithTag("rule.row.reader.example.$target").assertDoesNotExist()
        compose.runOnIdle {
            val store = RuleRepository(compose.activity)
            assertTrue(store.manualRules().isEmpty())
            assertEquals(32, store.onlineRules().size)
            assertTrue(target in store.disabledTargets())
        }
    }

    @Test fun scenarioBenchRunsFixturesAndLetsTheUserInspectOneMessage() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.lab").performScrollTo().performClick()
        compose.onNodeWithTag("tools.samples").performScrollTo().performClick()
        compose.onNodeWithTag("scene.run").performClick()
        compose.waitUntil(20000) { compose.onAllNodesWithTag("scene.stats").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("scene.stats").assertTextContains("240 / 240", substring=true)
        capture("scene-lab")
        compose.onNodeWithTag("scene.samples").performScrollToNode(hasText("网盘与密码"))
        compose.onNodeWithText("网盘与密码").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tools.list").performScrollToNode(hasTestTag("scene.card.CLOUD"))
        compose.onAllNodesWithTag("scene.card.CLOUD").onFirst().assertIsDisplayed()
        capture("scene-cloud")
        compose.onNodeWithTag("tools.close").performClick()
    }

    @Test fun linkLabTestsMultipleAddressesAndSavesOnlyTheChosenDomain() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.lab").performScrollTo().performClick()
        compose.onNodeWithTag("tools.input").performTextReplacement("https://demo.example/read?x=1&utm_source=feed\nhttps://other.example/page")
        compose.onNodeWithTag("tools.inspect").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("tools.item.0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tools.item.0").performScrollTo().performClick()
        compose.onNodeWithTag("tools.cleaned").assertTextContains("https://demo.example/read?x=1")
        compose.onNodeWithTag("tools.list").performScrollToNode(hasTestTag("tools.add"))
        compose.onNodeWithTag("tools.add").performClick()
        compose.onNodeWithTag("picker.search").performTextInput("com.coolapk.market")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("picker.com.coolapk.market").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("picker.com.coolapk.market").performClick()
        compose.runOnIdle { assertTrue(RuleRepository(compose.activity).manualRules().isEmpty()) }
        compose.onNodeWithTag("tools.save").performClick()
        compose.runOnIdle {
            val saved = RuleRepository(compose.activity).manualRules().single()
            assertEquals("demo.example",saved.host)
            assertEquals("com.coolapk.market",saved.targetPackage)
            assertEquals("*", saved.sourcePackage)
        }
        compose.onNodeWithTag("tools.close").performClick()
    }

    @Test fun ruleEditorSavesSourceAndUsesSameMatcherAsOpening() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.add").performClick()
        compose.onNodeWithTag("editor.pick_target").performClick()
        compose.onNodeWithTag("picker.search").performTextInput("coolapk")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("picker.com.coolapk.market").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("picker.com.coolapk.market").performClick()
        compose.onNodeWithTag("editor.host").performTextInput("https://example.com/share/1")
        compose.onNodeWithTag("editor.advanced").performScrollTo().performClick()
        compose.onNodeWithTag("editor.source").performScrollTo().performTextReplacement("com.tencent.mm")
        compose.onNodeWithTag("editor.save").performClick()
        compose.onNodeWithTag("page.rules").assertExists()
        compose.runOnIdle {
            val entry = RuleRepository(compose.activity).manualRules().single()
            assertEquals("example.com", entry.host)
            assertEquals("com.tencent.mm", entry.sourcePackage); assertEquals("none", entry.urlConversion)
        }
        compose.onNodeWithTag("rules.preview").performClick()
        compose.onNodeWithTag("preview.url").performTextInput("https://example.com/share/2")
        compose.onNodeWithTag("preview.source").performTextInput("com.tencent.mm")
        compose.onNodeWithTag("preview.check").performScrollTo().performClick()
        compose.onNodeWithTag("preview.result").assertTextContains("酷安", substring = true)
        capture("preview-light")
        compose.onNodeWithTag("preview.source").performTextReplacement("com.example.other")
        compose.onNodeWithTag("preview.result").assertDoesNotExist()
        compose.onNodeWithTag("preview.check").performScrollTo().performClick()
        compose.onNodeWithTag("preview.result").assertExists()
        compose.onNodeWithTag("preview.url").performTextReplacement("https://other.example/")
        compose.onNodeWithTag("preview.result").assertDoesNotExist()
    }

    @Test fun unfinishedRuleHostSurvivesActivityStateRestorationWithoutSavingARule() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.add").performClick()
        compose.onNodeWithTag("editor.host").performTextInput("https://unsaved.example/private-draft")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("page.rule_editor").assertExists()
        compose.onNodeWithTag("editor.host").assertTextContains("https://unsaved.example/private-draft")
        compose.runOnIdle { assertTrue(RuleRepository(compose.activity).manualRules().isEmpty()) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-mdpi")
    fun narrowDarkLargeTextRetainsEditorAndLogActions() {
        compose.runOnIdle { RuntimeEnvironment.setFontScale(1.5f) }
        compose.waitForIdle()
        capture("home-dark-large")
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.add").performClick()
        compose.onNodeWithTag("editor.save").assertIsDisplayed()
        compose.onNodeWithTag("editor.host").assertIsDisplayed()
        capture("editor-dark-large")
        compose.onNodeWithTag("editor.pick_target").performScrollTo().performClick()
        compose.onNodeWithTag("picker.search").assertIsDisplayed().performTextInput("coolapk")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("picker.com.coolapk.market").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("picker.com.coolapk.market").performClick()
        compose.onNodeWithText("酷安").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("nav.home").performClick()
        openOverview("about")
        overviewNode("action.logs").performClick()
        compose.onNodeWithTag("message.close").assertIsDisplayed()
        compose.onNodeWithTag("message.body").assertTextContains("LSPosed", substring = true)
        capture("logs-dark-large")
        compose.onNodeWithTag("message.close").performClick()
        overviewNode("action.logs").assertIsDisplayed()
        closeOverview()
    }

    @Test fun thawChannelsContainOnlyRootAndShizukuAndRefreshTheAuthorizationPage() {
        openOverview("runtime")
        overviewNode("mode.ROOT").assertIsDisplayed()
        overviewNode("mode.SHIZUKU").assertIsDisplayed()
        compose.onNodeWithTag("mode.NONE").assertDoesNotExist()
        compose.onNodeWithTag("mode.ICEBOX").assertDoesNotExist()
        overviewNode("mode.SHIZUKU").performClick()
        compose.runOnIdle { assertEquals(ThawEngine.Mode.SHIZUKU, ConfigStore(compose.activity).mode()) }
        overviewNode("action.shizuku").assertIsDisplayed()
        compose.onNodeWithTag("action.root").assertDoesNotExist()
        compose.onNodeWithTag("action.logs").assertDoesNotExist()
        capture("shizuku-light")
        closeOverview()
    }

    @Test fun editingAWebsiteKeepsExistingSourceAndNoteWithoutAConversionOption() {
        compose.runOnIdle {
            RuleRepository(compose.activity).saveManualRule(-1, "com.tencent.mm", "example.com", "com.coolapk.market", "fixed_deep_link", "保留备注")
        }
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.search").performTextInput("example.com")
        compose.onNodeWithTag("rule.row.example.com.com.coolapk.market").performScrollTo().performClick()
        compose.onNodeWithTag("editor.conversion").assertDoesNotExist()
        compose.onNodeWithTag("editor.host").performTextReplacement("https://example.com/new-path?share=1")
        compose.onNodeWithTag("editor.save").performClick()
        compose.runOnIdle {
            val entry = RuleRepository(compose.activity).manualRules().single()
            assertEquals("com.tencent.mm", entry.sourcePackage); assertEquals("保留备注", entry.note)
            assertEquals("none", entry.urlConversion); assertEquals("example.com", entry.host)
        }
    }

    @Test fun onlineManagerKeepsCachedRevisionAndCountAfterDisablingUpdatesAndReopening() {
        compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.manage").performClick()
        compose.onNodeWithTag("rules.online").performClick()
        compose.onNodeWithTag("online.cache").assertTextContains("缓存修订：r1", substring = true)
        compose.onNodeWithTag("online.cache").assertTextContains("缓存规则：32 条", substring = true)
        compose.onNodeWithTag("online.enabled").performScrollTo().performClick()
        compose.onNodeWithTag("online.enabled").performClick()
        compose.onNodeWithTag("online.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("rules.manage.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("nav.home").performClick(); compose.onNodeWithTag("nav.rules").performClick()
        compose.onNodeWithTag("rules.manage").performClick()
        compose.onNodeWithTag("rules.online").performClick()
        compose.onNodeWithTag("online.cache").assertTextContains("缓存修订：r1", substring = true)
        compose.onNodeWithTag("online.cache").assertTextContains("缓存规则：32 条", substring = true)
        compose.runOnIdle {
            val repository = RuleRepository(compose.activity)
            assertFalse(repository.onlineState().enabled); assertEquals(32, repository.onlineRules().size)
        }
        capture("online-cache-light")
        compose.onNodeWithTag("online.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("rules.manage.close").assertIsDisplayed().performClick()
    }

    private var dragGroup: String? = null

    private fun openDragGroup(group: String) {
        if (group in listOf("timing", "directions", "share")) {
            if (compose.onAllNodesWithTag("drag.dialog.list").fetchSemanticsNodes().isEmpty()) openDragGroup("gesture")
            dragDialogNode("drag.group.$group").performClick()
        } else {
            compose.onNodeWithTag("drag.list").performScrollToNode(hasTestTag("drag.group.$group"))
            compose.onNodeWithTag("drag.group.$group").performClick()
        }
        dragGroup = group
        compose.onAllNodesWithTag("drag.dialog.list").assertCountEquals(1)
        compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed()
    }

    private fun dragDialogNode(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("drag.dialog.list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun closeDragDialog() {
        compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed().performClick()
        if (dragGroup in listOf("timing", "directions", "share")) {
            dragDialogNode("drag.enabled").assertExists()
            compose.onNodeWithTag("drag.dialog.close").assertIsDisplayed().performClick()
        }
        compose.onNodeWithTag("drag.dialog.list").assertDoesNotExist()
        dragGroup = null
    }

    private fun openOverview(section: String) {
        compose.onNodeWithTag("nav.home").performClick()
        compose.onNodeWithTag("overview.list").performScrollToNode(hasTestTag("action.$section"))
        compose.onNodeWithTag("action.$section").performClick()
        compose.onNodeWithTag("overview.dialog.close").assertIsDisplayed()
    }

    private fun overviewNode(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("overview.dialog.list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun overviewSummary(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("overview.list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun closeOverview() {
        compose.onNodeWithTag("overview.dialog.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("overview.dialog.list").assertDoesNotExist()
    }

    private fun pressBack() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun openSourcePicker(query: String) {
        scopeNode("source_scope.add").performClick()
        compose.onNodeWithTag("source_scope.search").assertIsDisplayed().performTextReplacement(query)
        compose.onNodeWithTag("source_scope.picker.close").assertIsDisplayed()
    }

    private fun sourceCandidate(pkg: String): SemanticsNodeInteraction {
        // Package enumeration runs outside Compose's idling resources.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("source_scope.picker.empty").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("source_scope.picker.list").performScrollToNode(hasTestTag("source_scope.candidate.$pkg"))
        return compose.onNodeWithTag("source_scope.candidate.$pkg")
    }

    private fun closeSourcePicker() {
        compose.onNodeWithTag("source_scope.picker.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("source_scope.picker.list").assertDoesNotExist()
        compose.onNodeWithTag("source_scope.search").assertDoesNotExist()
    }

    private fun scopeNode(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("source_scope.list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun assertActionsBelowTitle(title: String, actionTag: String) {
        val titleBottom = compose.onAllNodesWithText(title).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        val actionTop = compose.onNodeWithTag(actionTag).fetchSemanticsNode().boundsInRoot.top
        assertTrue("$actionTag should sit below $title", actionTop >= titleBottom)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            assertTrue(view.width > 0 && view.height > 0)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) colors.add(bitmap.getPixel(x, y))
            assertTrue("Expected actual Miuix pixels", colors.size > 8)
            val directory = File(System.getProperty("taplus.testArtifacts"), "ui-" + io.github.yudigaga.taplusbridge.BuildConfig.VERSION_NAME.removeSuffix("-dev")).apply { mkdirs() }
            File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
        }
    }
}
