package io.github.yudigaga.taplusbridge.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.yudigaga.taplusbridge.recognition.DownloadSelection
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor
import java.util.function.Consumer
import java.util.function.IntConsumer
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference

/** The module's post-drop choices share the settings theme without changing drag input. */
object DragMenuUi {
    @JvmStatic fun showActions(
        activity: ComponentActivity,
        title: String,
        labels: List<String>,
        onSelected: IntConsumer,
    ) = install(activity, title, "选择后立即执行", labels, false, null) { checked ->
        onSelected.accept(checked.indexOfFirst { it })
    }

    @JvmStatic fun showSelection(
        activity: ComponentActivity,
        title: String,
        summary: String,
        labels: List<String>,
        multiple: Boolean,
        executeLabel: String,
        onExecute: Consumer<BooleanArray>,
    ) = install(activity, title, boundedSummary(summary, labels), labels, multiple, executeLabel, onExecute = onExecute)

    @JvmStatic fun showLinkSelection(
        activity: ComponentActivity,
        summary: String,
        labels: List<String>,
        checks: BooleanArray,
        onExecute: Consumer<BooleanArray>,
    ) {
        val downloads = DownloadSelection.inspect(labels)
        install(activity, "选择要添加的链接", boundedSummary(summary, labels), downloads.labels(), true, "按规则添加",
            checks = checks, downloads = downloads, onExecute = onExecute)
    }

    @JvmStatic fun showWebLinks(
        activity: ComponentActivity,
        labels: List<String>,
        original: Boolean,
        onOriginalChanged: Consumer<Boolean>?,
        onSelected: IntConsumer,
    ) = install(activity, "选择要打开的网页", boundedSummary("选择后立即执行", labels), labels, false, null,
        original = original, onOriginalChanged = onOriginalChanged) { checked ->
        onSelected.accept(checked.indexOfFirst { it })
    }

    private fun boundedSummary(summary: String, links: List<String>): String =
        if (links.size == LinkExtractor.MAX_RESULTS) "$summary。已达 ${links.size} 条上限，如有更多链接请分段识别" else summary

    private fun install(
        activity: ComponentActivity,
        title: String,
        summary: String,
        labels: List<String>,
        multiple: Boolean,
        executeLabel: String?,
        checks: BooleanArray? = null,
        downloads: DownloadSelection? = null,
        original: Boolean = false,
        onOriginalChanged: Consumer<Boolean>? = null,
        onExecute: Consumer<BooleanArray>,
    ) {
        activity.setContent {
            SettingsTheme {
                BackHandler { activity.finish() }
                Scaffold(
                    modifier = Modifier.fillMaxSize().testTag("drag.menu"),
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    ChoiceDialog(title, summary, labels, multiple, executeLabel, activity::finish, onExecute,
                        checks, downloads, original, onOriginalChanged)
                }
            }
        }
    }
}

@Composable private fun ChoiceDialog(
    title: String,
    summary: String,
    labels: List<String>,
    multiple: Boolean,
    executeLabel: String?,
    cancel: () -> Unit,
    execute: Consumer<BooleanArray>,
    checks: BooleanArray?,
    downloads: DownloadSelection?,
    original: Boolean,
    onOriginalChanged: Consumer<Boolean>?,
) {
    var checked by remember(labels, multiple, executeLabel, checks) {
        mutableStateOf(checks?.copyOf() ?: BooleanArray(labels.size) { multiple || (executeLabel != null && it == 0) })
    }
    var keepOriginal by remember(labels) { mutableStateOf(original) }
    fun update(value: BooleanArray) {
        if (checks != null) value.copyInto(checks)
        checked = value
    }
    val maximumHeight = LocalWindowInfo.current.containerDpSize.height * .45f
    OverlayDialog(show = true, title = title, summary = summary, onDismissRequest = cancel) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsCard {
                if (onOriginalChanged != null) {
                    CheckboxPreference(
                        title = "使用原链接", checked = keepOriginal,
                        onCheckedChange = { keepOriginal = it; onOriginalChanged.accept(it) },
                        modifier = Modifier.testTag("drag.menu.original").semantics {
                            toggleableState = if (keepOriginal) ToggleableState.On else ToggleableState.Off
                        },
                    )
                }
                if (multiple && labels.size > 1) {
                    CheckboxPreference(
                        title = if (downloads == null) "全部内容" else "全选",
                        summary = downloads?.summary(checked) ?: "已选择 ${checked.count { it }} / ${labels.size} 项",
                        checked = checked.all { it },
                        onCheckedChange = { value -> update(BooleanArray(labels.size) { value }) },
                        modifier = Modifier.testTag("drag.menu.all").semantics {
                            toggleableState = if (checked.all { it }) ToggleableState.On else ToggleableState.Off
                        },
                    )
                }
                val duplicates = remember(downloads, checked) { downloads?.duplicates(checked) ?: 0 }
                if (downloads != null && duplicates > 0) {
                    TextButton("排除重复（$duplicates 条）", { update(downloads.withoutDuplicates(checked)) },
                        Modifier.fillMaxWidth().testTag("drag.menu.duplicates"))
                }
                val row: @Composable (Int) -> Unit = { index ->
                    val label = labels[index]
                    val itemTitle = label.substringBefore('\n')
                    val itemSummary = label.substringAfter('\n', "")
                    val modifier = Modifier.testTag("drag.menu.item.$index")
                    when {
                        executeLabel == null -> ArrowPreference(
                            title = itemTitle, summary = itemSummary,
                            onClick = { execute.accept(BooleanArray(labels.size) { it == index }) },
                            modifier = modifier,
                        )
                        multiple -> CheckboxPreference(
                            title = itemTitle, summary = itemSummary, checked = checked[index],
                            onCheckedChange = { value -> update(checked.copyOf().also { it[index] = value }) },
                            modifier = modifier.semantics {
                                toggleableState = if (checked[index]) ToggleableState.On else ToggleableState.Off
                            },
                        )
                        else -> RadioButtonPreference(
                            title = itemTitle, summary = itemSummary, selected = checked[index],
                            onClick = { checked = BooleanArray(labels.size) { it == index } },
                            modifier = modifier.semantics { selected = checked[index] },
                        )
                    }
                }
                val list = Modifier.heightIn(max = maximumHeight).testTag("drag.menu.list")
                if (downloads != null || labels.size > 64) {
                    LazyColumn(list) { items(labels.size) { row(it) } }
                } else {
                    Column(list.verticalScroll(rememberScrollState())) { labels.indices.forEach { row(it) } }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton("取消", cancel, Modifier.weight(1f).testTag("drag.menu.cancel"))
                if (executeLabel != null) TextButton(
                    executeLabel, { execute.accept(checked.copyOf()) },
                    Modifier.weight(1f).testTag("drag.menu.execute"), enabled = checked.any { it },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}
