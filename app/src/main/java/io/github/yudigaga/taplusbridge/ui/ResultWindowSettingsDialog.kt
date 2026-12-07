package io.github.yudigaga.taplusbridge.ui

import android.graphics.Rect
import android.os.Build
import android.view.Surface
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings.Placement
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun ResultWindowSettingsDialog(
    initial: ResultWindowSettings,
    onSave: (ResultWindowSettings) -> Unit,
    onDismiss: () -> Unit,
    usable: Rect = Rect(),
    onPreview: (Rect?) -> Unit = {},
) {
    val defaults = Placement.scriptDefault(LocalView.current.display?.rotation ?: Surface.ROTATION_0)
    val initialPlacement = initial.placement()
    var swapGestures by rememberSaveable { mutableStateOf(initial.swapGestures()) }
    var customPixels by rememberSaveable {
        mutableStateOf(initialPlacement?.let { intArrayOf(it.widthPx(), it.heightPx(), it.leftPx(), it.topPx()) })
    }
    val customPlacement = customPixels?.let { Placement(it[0], it[1], it[2], it[3]) }
    val draft = customPlacement ?: defaults
    val width = draft.widthPx()
    val height = draft.heightPx()
    val left = draft.leftPx()
    val top = draft.topPx()
    var error by rememberSaveable { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val dialogHeight = LocalWindowInfo.current.containerDpSize.height * .70f
    val preview = remember { ResultWindowPreviewInteraction() }
    val publishPreview by rememberUpdatedState(onPreview)
    val previewBounds = if (preview.visible) draft.bounds() else null
    SideEffect { publishPreview(previewBounds) }
    val clearPreview = {
        preview.clear()
        publishPreview(null)
    }
    LifecycleStartEffect(preview) {
        onStopOrDispose { clearPreview() }
    }
    val dismiss = {
        clearPreview()
        onDismiss()
    }

    OverlayDialog(show = true, title = "小窗设置", onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = dialogHeight),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (supported) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (customPlacement == null) QuietText("默认使用脚本的初始位置和大小。")
                    QuietText("蓝框显示提交给系统的范围，实际小窗由系统调整。")
                    SwitchPreference(
                        checked = swapGestures,
                        onCheckedChange = { swapGestures = it },
                        title = "单击小窗打开",
                        summary = if (swapGestures) "长按正常打开" else "单击正常打开，长按小窗打开",
                    )
                    WindowPixelSlider("宽度", width, 1..sliderMax(usable.width(), defaults.widthPx(), width, left), preview) {
                        customPixels = intArrayOf(it, height, left, top)
                    }
                    WindowPixelSlider("高度", height, 1..sliderMax(usable.height(), defaults.heightPx(), height, top), preview) {
                        customPixels = intArrayOf(width, it, left, top)
                    }
                    WindowPixelSlider("左边位置", left, 0..sliderMax(usable.width(), defaults.leftPx(), left, width), preview) {
                        customPixels = intArrayOf(width, height, it, top)
                    }
                    WindowPixelSlider("顶部位置", top, 0..sliderMax(usable.height(), defaults.topPx(), top, height), preview) {
                        customPixels = intArrayOf(width, height, left, it)
                    }
                }
            } else {
                QuietText("当前系统版本不支持识别结果小窗")
            }
            if (error.isNotEmpty()) QuietText(error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton("取消", dismiss, Modifier.weight(1f))
                TextButton(
                    "保存",
                    onClick = {
                        if (!saved) {
                            try {
                                onSave(ResultWindowSettings(swapGestures, customPlacement))
                                saved = true
                            } catch (failure: RuntimeException) {
                                error = failure.message ?: "小窗设置保存失败，请重试"
                            }
                            if (saved) dismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = supported && !saved,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

private fun sliderMax(screenSize: Int, default: Int, current: Int, other: Int): Int =
    maxOf(1, screenSize, default, current).coerceAtMost(Int.MAX_VALUE - other)

@Composable
private fun WindowPixelSlider(
    label: String,
    value: Int,
    range: IntRange,
    preview: ResultWindowPreviewInteraction,
    onChange: (Int) -> Unit,
) {
    val displayText = "$value px"
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            QuietText(displayText)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                val pixels = it.roundToInt().coerceIn(range)
                if (pixels != value) {
                    onChange(pixels)
                    preview.adjusted()
                }
            },
            modifier = Modifier.fillMaxWidth()
                .semantics {
                    contentDescription = label
                    stateDescription = displayText
                }
                .pointerInput(preview) {
                    awaitEachGesture {
                        // Observe the gesture while the slider and scroll container handle it.
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        preview.contactStarted()
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                            } while (event.changes.any { it.pressed })
                        } finally {
                            preview.contactEnded()
                        }
                    }
                },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            height = 48.dp,
        )
    }
}
