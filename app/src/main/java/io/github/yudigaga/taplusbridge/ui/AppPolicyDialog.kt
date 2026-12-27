package io.github.yudigaga.taplusbridge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.yudigaga.taplusbridge.config.AppPolicies
import io.github.yudigaga.taplusbridge.config.DragSettings
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import io.github.yudigaga.taplusbridge.config.RecognitionChannels
import io.github.yudigaga.taplusbridge.hook.HostPolicy
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable internal fun AppPolicyDialog(
    controller: SettingsController, apps: List<SettingsController.AppEntry>, onDismiss: () -> Unit,
) {
    var policies by remember(controller) { mutableStateOf(controller.getAppPolicies()) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val installed = remember(apps) { apps.associateBy { it.packageName } }
    val packages = remember(installed, query, policies) {
        val filter = query.trim()
        (policies.packages() + installed.keys).filter { pkg ->
            HostPolicy.validTarget(pkg) && (pkg.contains(filter, true) || installed[pkg]?.label?.contains(filter, true) == true)
        }
    }
    val source = selected
    if (source != null) {
        key(source) {
            PolicyEditor(controller, source, installed[source]?.label, policies.get(source),
                cancel = { selected = null },
                save = {
                    controller.setAppPolicy(source, it)
                    policies = controller.getAppPolicies()
                    selected = null
                })
        }
        return
    }
    OverlayDialog(show = true, title = "分应用策略", onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = LocalWindowInfo.current.containerDpSize.height * .62f).imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(query, { query = it }, label = "搜索应用名或包名", singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("policy.search"))
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("policy.apps")) {
                items(packages, key = { it }) { pkg ->
                    val app = installed[pkg]
                    val state = if (pkg in policies.packages()) "单独设置" else "继承全局"
                    ArrowPreference(title = app?.label ?: pkg, summary = if (app == null) "$state · 当前不可见" else "$state · $pkg",
                        onClick = { selected = pkg }, modifier = Modifier.testTag("policy.app.$pkg"))
                }
                if (packages.isEmpty()) item { QuietText("未找到匹配的应用", Modifier.padding(16.dp)) }
            }
            TextButton("完成", onDismiss, Modifier.fillMaxWidth().testTag("policy.close"),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

@Composable private fun PolicyEditor(
    controller: SettingsController, source: String, label: String?, initial: AppPolicies.Overrides,
    cancel: () -> Unit, save: (AppPolicies.Overrides) -> Unit,
) {
    val scope = remember { controller.sourceScope() }
    val global = remember { controller.getDragSettings() }
    val globalOcr = remember { controller.recognitionChannels().enabled(RecognitionChannels.Channel.OCR) }
    val globalProbe = remember { controller.scopeLinkProbeEnabled() }
    var ocr by rememberSaveable { mutableStateOf<Boolean?>(initial.ocr()) }
    var probe by rememberSaveable { mutableStateOf<Boolean?>(initial.linkProbe()) }
    var customRecognition by rememberSaveable { mutableStateOf<Int?>(initial.recognitionDelay()) }
    var customDrag by rememberSaveable { mutableStateOf<Int?>(initial.dragDelay()) }
    var actions by rememberSaveable { mutableStateOf<Map<String, String>>(HashMap(initial.actions())) }
    var side by rememberSaveable { mutableStateOf<String?>(null) }
    var preset by rememberSaveable { mutableStateOf(TimingPreset.forDelays(customRecognition, customDrag)) }
    val recognition = preset.recognition ?: customRecognition
    val drag = preset.drag ?: customDrag
    var error by rememberSaveable { mutableStateOf("") }
    val direction = side
    if (direction != null) {
        OverlayDialog(show = true, title = directionLabel(direction) + "操作", onDismissRequest = { side = null }) {
            Column {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalWindowInfo.current.containerDpSize.height * .56f)
                    .testTag("policy.actions")) {
                    items(listOf("inherit") + DragSettings.ACTIONS, key = { it }) { action ->
                        RadioButtonPreference(
                            title = if (action == "inherit") "继承全局 · " + dragActionLabel(global.action(direction))
                                else dragActionLabel(action),
                            selected = (actions[direction] ?: "inherit") == action,
                            onClick = {
                                actions = HashMap(actions).apply {
                                    if (action == "inherit") remove(direction) else put(direction, action)
                                }
                                side = null
                            }, modifier = Modifier.testTag("policy.action.$action"))
                    }
                }
                TextButton("取消", { side = null }, Modifier.fillMaxWidth())
            }
        }
        return
    }
    OverlayDialog(show = true, title = label ?: source, onDismissRequest = cancel) {
        Column(Modifier.fillMaxWidth().heightIn(max = LocalWindowInfo.current.containerDpSize.height * .65f),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("policy.list"),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    QuietText(when {
                        !scope.managed -> "范围沿用传送门设置。系统长按补点需先保存应用名单。"
                        !scope.allows(source) -> "已保存的名单禁止此来源，允许后策略才会生效。"
                        else -> "策略单独保存，生效范围由已保存的名单决定。"
                    })
                }
                item { ChannelChoice("图片文字 OCR", "ocr", ocr, globalOcr) { ocr = it } }
                item {
                    ChannelChoice("不可见点击取链", "probe", probe, globalProbe) { probe = it }
                    QuietText("开启后，未取得链接时可能在松手后点击来源页面的原位置。")
                }
                item { SectionLabel(if (global.enabled) "方向动作" else "方向动作 · 全局拖动已关闭") }
                items(DragSettings.DIRECTIONS, key = { it }) { key ->
                    ArrowPreference(title = directionLabel(key), summary = actions[key]?.let { dragActionLabel(it) }
                        ?: "继承全局 · " + dragActionLabel(global.action(key)),
                        onClick = { side = key }, modifier = Modifier.testTag("policy.direction.$key"))
                }
                item { SectionLabel(if (recognition == null && drag == null) "阶段计时 · 继承全局" else "阶段计时") }
                item {
                    TimingPresets("policy", preset.takeUnless { recognition == null && drag == null }) {
                        if (it == TimingPreset.CUSTOM && customRecognition == null && customDrag == null) {
                            customRecognition = global.recognitionDelayMillis
                            customDrag = global.dragDelayMillis
                        }
                        preset = it
                    }
                }
                item { TimingEstimate("policy", recognition ?: global.recognitionDelayMillis, drag ?: global.dragDelayMillis, global.enabled) }
                item {
                    DelayChoice("识别延迟", "recognitionDelay", recognition, global.recognitionDelayMillis) {
                        customRecognition = it
                        customDrag = drag
                        preset = TimingPreset.CUSTOM
                    }
                }
                item {
                    DelayChoice("拖动延迟", "dragDelay", drag, global.dragDelayMillis) {
                        customRecognition = recognition
                        customDrag = it
                        preset = TimingPreset.CUSTOM
                    }
                }
                item {
                    TextButton("全部继承全局", {
                        ocr = null
                        probe = null
                        customRecognition = null
                        customDrag = null
                        actions = hashMapOf()
                        preset = TimingPreset.CUSTOM
                    }, Modifier.fillMaxWidth().testTag("policy.reset"))
                }
            }
            if (error.isNotEmpty()) QuietText(error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton("取消", cancel, Modifier.weight(1f).testTag("policy.cancel"))
                TextButton("保存策略", {
                    try { save(AppPolicies.Overrides(ocr, probe, recognition, drag, actions)) }
                    catch (failure: RuntimeException) { error = failure.message ?: "策略保存失败，请重试" }
                }, Modifier.weight(1f).testTag("policy.save"), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

@Composable private fun ChannelChoice(title: String, tag: String, value: Boolean?, global: Boolean, change: (Boolean?) -> Unit) {
    SectionLabel("$title · 全局${if (global) "开启" else "关闭"}")
    ChoiceButtons("policy.$tag", listOf("inherit" to "继承", "on" to "开启", "off" to "关闭"),
        when (value) { true -> "on"; false -> "off"; null -> "inherit" }) {
        change(when (it) { "on" -> true; "off" -> false; else -> null })
    }
}

@Composable private fun DelayChoice(title: String, tag: String, value: Int?, global: Int, change: (Int?) -> Unit) {
    SwitchPreference(value == null, { change(if (it) null else global) }, title = "$title · 继承全局", summary = "全局 $global 毫秒",
        modifier = Modifier.testTag("policy.$tag.inherit").semantics {
            toggleableState = if (value == null) ToggleableState.On else ToggleableState.Off
        })
    if (value != null) StageDelayPreference(title, "policy.$tag", value) { change(it) }
}
