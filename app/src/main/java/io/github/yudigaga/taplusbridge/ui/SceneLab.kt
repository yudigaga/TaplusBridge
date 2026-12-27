package io.github.yudigaga.taplusbridge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.yudigaga.taplusbridge.imaging.SceneImageActivity
import io.github.yudigaga.taplusbridge.recognition.SceneBench
import io.github.yudigaga.taplusbridge.recognition.SceneEntities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable internal fun SceneLab(examine: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SceneBench.Report?>(null) }
    val samples = remember {
        SceneEntities.samples() + listOf(
            SceneEntities.Sample("卡片链接和正文", "<a href='https://reader.example/page?utm_medium=feed'>阅读全文</a>"),
            SceneEntities.Sample("多条网址与评论","第一集 https://reader.example/1\n第二集 https://reader.example/2"),
            SceneEntities.Sample("断行磁力","magnet:?xt=urn:btih:0123456789abcdef0123\n456789abcdef01234567")
        )
    }
    OverlayDialog(show = true, title = "场景测试台", onDismissRequest = close) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalWindowInfo.current.containerDpSize.height * .62f)
                .testTag("scene.samples")) {
                item {
                    TextButton(if (running) "测试中…" else "运行 240 组本地文字测试", {
                        scope.launch {
                            running = true
                            result = withContext(Dispatchers.Default) { SceneBench.run() }
                            running = false
                        }
                    }, Modifier.fillMaxWidth().testTag("scene.run"), enabled = !running)
                    result?.let {
                        QuietText("通过 ${it.passed()} / ${it.total()} · 漏识别 ${it.missing()} · 多识别 ${it.unexpected()}\n" +
                            "提取耗时中位数 ${it.medianUs()} 微秒 · P95 ${it.p95Us()} 微秒", Modifier.testTag("scene.stats"))
                    }
                    QuietText("使用合成文字、卡片标记和断行样例。耗时不含触摸、截图和图片识别。")
                }
                item { ArrowPreference(title = "从图片框选", summary = "图片文字、二维码和条形码",
                    onClick = { context.startActivity(SceneImageActivity.pickIntent(context)) }, modifier = Modifier.testTag("scene.image")) }
                items(samples) { sample ->
                    ArrowPreference(title = sample.title(), summary = sample.text().lineSequence().first().take(45),
                        onClick = { examine(sample.text()) })
                }
            }
            TextButton("返回", close, Modifier.fillMaxWidth())
        }
    }
}
