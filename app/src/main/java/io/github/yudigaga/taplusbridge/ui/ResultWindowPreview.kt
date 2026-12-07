package io.github.yudigaga.taplusbridge.ui

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal class ResultWindowPreviewInteraction {
    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { visible = false }
    private var activeSliders = 0

    var visible by mutableStateOf(false)
        private set

    fun contactStarted() {
        activeSliders++
        handler.removeCallbacks(hide)
    }

    fun adjusted() {
        visible = true
        startIdleTimeout()
    }

    fun contactEnded() {
        activeSliders--
        startIdleTimeout()
    }

    fun clear() {
        handler.removeCallbacks(hide)
        visible = false
    }

    private fun startIdleTimeout() {
        if (!visible || activeSliders != 0) return
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, 3_000)
    }
}

@Composable
internal fun ResultWindowPreviewFrame(bounds: Rect, viewport: IntRect, modifier: Modifier) {
    val visible = Rect(bounds)
    if (!visible.intersect(viewport.left, viewport.top, viewport.right, viewport.bottom)) return

    val outline = MiuixTheme.colorScheme.primary
    Layout(
        modifier = modifier,
        content = {
            Box(
                Modifier.clipToBounds().drawBehind {
                    // Draw the original outline so clipping cannot create a border at the screen edge.
                    val stroke = minOf(2.dp.toPx(), bounds.width() / 2f, bounds.height() / 2f)
                    val inset = stroke / 2
                    drawRect(
                        color = outline,
                        topLeft = Offset(bounds.left - visible.left + inset, bounds.top - visible.top + inset),
                        size = Size(bounds.width() - stroke, bounds.height() - stroke),
                        style = Stroke(stroke),
                    )
                }.testTag("result_window.preview.frame"),
            )
        },
    ) { measurables, constraints ->
        val frame = measurables.single().measure(Constraints.fixed(visible.width(), visible.height()))
        layout(constraints.maxWidth, constraints.maxHeight) {
            frame.place(visible.left - viewport.left, visible.top - viewport.top)
        }
    }
}
