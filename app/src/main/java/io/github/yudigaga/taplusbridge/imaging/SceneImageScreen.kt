package io.github.yudigaga.taplusbridge.imaging

import android.content.*
import android.graphics.Bitmap
import androidx.core.net.toUri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.yudigaga.taplusbridge.config.ConfigStore
import io.github.yudigaga.taplusbridge.drag.SceneCropShare
import io.github.yudigaga.taplusbridge.links.LinkToolsActivity
import io.github.yudigaga.taplusbridge.recognition.OcrLinks
import io.github.yudigaga.taplusbridge.recognition.RouteLink
import io.github.yudigaga.taplusbridge.translation.TranslationApps
import io.github.yudigaga.taplusbridge.translation.TranslationRequests
import io.github.yudigaga.taplusbridge.translation.TranslationSettings
import io.github.yudigaga.taplusbridge.translation.TranslationStore
import io.github.yudigaga.taplusbridge.ui.QuietText
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

private enum class Export { COPY, SHARE, SEARCH }
private data class Review(val title: String, val text: String, val sensitive: Boolean = false)

private fun Bitmap.crop(area: ImageSelection): Bitmap =
    Bitmap.createBitmap(this, area.left(), area.top(), area.width(), area.height())

@Composable
internal fun SceneImageScreen(
    activity: SceneImageActivity, image: ImageTickets.Image, area: ImageSelection, select: (ImageSelection) -> Unit,
) {
    val source = image.source()
    val bitmap = image.bitmap()
    val scope = rememberCoroutineScope()
    val full = remember(bitmap) { ImageSelection.full(bitmap.width, bitmap.height) }
    var codes by remember(area) { mutableStateOf(emptyList<SceneCodes.Hit>()) }
    var text by remember(area) { mutableStateOf("") }
    var links by remember(area) { mutableStateOf(emptyList<String>()) }
    var status by remember(area) { mutableStateOf("正在本机识别…") }
    var review by remember(area) { mutableStateOf<Review?>(null) }
    var confirmSearch by remember(area) { mutableStateOf(false) }
    var confirmTranslation by remember(area) { mutableStateOf(false) }
    var export by remember { mutableStateOf<Export?>(null) }
    var search by remember { mutableStateOf<SceneImageSearch?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val config = remember { ConfigStore(activity) }
    fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    fun launch(intent: Intent) {
        if (!activity.authorized()) return
        try { activity.startActivity(intent) }
        catch (_: ActivityNotFoundException) { toast("没有可用的目标应用") }
        catch (_: SecurityException) { toast("当前应用不允许打开此内容") }
    }
    fun copy(data: ClipData) {
        if (!activity.authorized()) return
        data.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(data)
        toast("已复制到剪贴板")
    }
    fun translate() {
        if (!activity.authorized() || !activity.ocrEnabled()) return
        if (TranslationStore(activity).load().mode == TranslationSettings.Mode.NATIVE) {
            val intent = Intent(TranslationApps.ACTION_TRANSLATE).putExtra(Intent.EXTRA_TEXT, text)
            if (intent.resolveActivity(activity.packageManager) == null) toast("请在识别设置中选择翻译应用或 AI 翻译")
            else launch(Intent.createChooser(intent, "翻译选区文字"))
        } else {
            val intent = TranslationRequests.prepare(activity, text, source)
            if (intent == null) toast("请检查翻译设置或缩小选区") else launch(intent)
        }
    }
    fun send(action: Export) {
        if (export != null || !activity.authorized()) return
        if (action == Export.SEARCH && !config.lensEnabled()) { toast("Google Lens 已关闭"); return }
        export = action
        scope.launch {
            try {
                val crop = withContext(Dispatchers.Default) { bitmap.crop(area) }
                if (!activity.authorized()) return@launch
                if (action == Export.SEARCH) {
                    val client = SceneImageSearch()
                    search = client
                    val url = runInterruptible(Dispatchers.IO) {
                        client.search(activity, crop) { !isActive || !config.lensEnabled() ||
                            !ImageTickets.allowed(activity, source) }
                    }
                    if (config.lensEnabled()) launch(Intent(Intent.ACTION_VIEW, url.toUri()))
                } else {
                    val uri = withContext(Dispatchers.IO) { SceneCropShare.expose(activity, crop) }
                    if (action == Export.COPY) copy(ClipData.newUri(activity.contentResolver, "选区图片", uri))
                    else {
                        val intent = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        intent.clipData = ClipData.newRawUri("选区图片", uri)
                        launch(Intent.createChooser(intent, "分享选区图片").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                            arrayOf(ComponentName(activity, ReceiveImageActivity::class.java))))
                    }
                }
            } catch (error: IOException) {
                toast(when {
                    error.message == "crop_too_large" -> "选区图片超过 8 MB，请缩小选区"
                    action == Export.SEARCH -> "识图未完成，请检查网络或重试"
                    else -> "无法创建选区图片"
                })
            } finally { export = null; search = null }
        }
    }
    DisposableEffect(Unit) { onDispose { search?.cancel() } }
    LaunchedEffect(area, revision) {
        delay(320)
        if (!activity.authorized()) return@LaunchedEffect
        val crop = withContext(Dispatchers.Default) { bitmap.crop(area) }
        val x = area.localX(image.x(), bitmap.width)
        val y = area.localY(image.y(), bitmap.height)
        codes = withContext(Dispatchers.Default) { SceneCodes.scan(crop, x, y) }
        if (!activity.authorized()) return@LaunchedEffect
        if (!activity.ocrEnabled()) { status = "文字识别已关闭"; return@LaunchedEffect }
        if (crop.width < 32 || crop.height < 32) { status = "选区过小，请放大选区"; return@LaunchedEffect }
        status = "正在提取选区文字…"
        val recognized = try {
            runInterruptible(Dispatchers.IO) { SceneOcr.read(activity, crop) }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: ExecutionException) { null }
          catch (_: TimeoutException) { null }
          catch (_: IllegalStateException) { null }
          catch (_: SecurityException) { null }
          catch (_: LinkageError) { null }
        if (!activity.authorized() || !activity.ocrEnabled()) return@LaunchedEffect
        status = when {
            recognized == null -> "本机文字识别暂不可用，可调整选区后重试"
            recognized.isBlank() -> if (codes.isEmpty()) "选区内未发现文字或条码" else "未发现其他文字"
            else -> ""
        }
        text = recognized.orEmpty()
        links = withContext(Dispatchers.Default) { OcrLinks.extract(text) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("图片识别", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            TextButton("全图", { if (export == null) select(full) }, Modifier.testTag("image.reset"))
            Spacer(Modifier.width(8.dp))
            TextButton("关闭", activity::finish)
        }
        AndroidView(
            factory = { context -> ImageCropView(context, bitmap, area, select) },
            update = { it.select(area); it.isEnabled = export == null },
            modifier = Modifier.weight(1.2f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).testTag("image.crop")
        )
        QuietText("${area.width()} × ${area.height()}  ·  " +
            if (area == full) "拖动框选，双指缩放" else "拖动框内移动，拉动四角调整")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton("复制图片", { send(Export.COPY) }, Modifier.testTag("image.copy"))
            TextButton("分享图片", { send(Export.SHARE) }, Modifier.testTag("image.share"))
            TextButton("图片搜索", { if (export == null) confirmSearch = true }, Modifier.testTag("image.search"))
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (export != null) QuietText(if (export == Export.SEARCH) "正在搜索选区图片…" else "正在生成图片…")
            codes.forEachIndexed { index, hit ->
                val kind = if (hit.format() == "QR_CODE") "二维码" else "条形码 · ${hit.format()}"
                val title = "${index + 1}  $kind · ${hit.label()}"
                val sensitive = hit.label() in listOf("Wi-Fi", "联系人", "短信")
                Candidate(title, if (sensitive) "点按查看内容" else hit.text()) {
                    review = Review(title, hit.text(), sensitive)
                }
            }
            if (status.isNotBlank()) QuietText(status)
            if (text.isNotBlank()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton("复制文字", { copy(ClipData.newPlainText("选区文字", text)) })
                    TextButton("内容工具", { if (activity.authorized()) LinkToolsActivity.openText(activity, text, source) })
                    TextButton("翻译", { confirmTranslation = true })
                }
                links.forEachIndexed { i, link -> Candidate("候选链接 ${i + 1}", link) {
                    review = Review("确认识别的链接", link)
                } }
                SelectionContainer { Text(text, Modifier.testTag("image.text")) }
            }
            TextButton("重新识别", { revision++ }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
    }
    review?.let { item ->
        val isLink = RouteLink.valid(item.text)
        OverlayDialog(show = true, title = item.title, onDismissRequest = { review = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectionContainer { Text(item.text, Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) }
                TextButton("复制原文", { copy(ClipData.newPlainText("识别内容", item.text)); review = null }, Modifier.fillMaxWidth())
                if (!item.sensitive) TextButton(if (isLink) "链接工具" else "内容工具", {
                    if (activity.authorized()) {
                        if (isLink) LinkToolsActivity.open(activity, item.text, source)
                        else LinkToolsActivity.openText(activity, item.text, source)
                    }
                }, Modifier.fillMaxWidth())
                TextButton("关闭", { review = null }, Modifier.fillMaxWidth())
            }
        }
    }
    if (confirmSearch) Confirm("使用 Google Lens 搜索", "将当前选区（${area.width()} × ${area.height()}）上传至 Google Lens，并在浏览器查看结果。",
        { confirmSearch = false }, { confirmSearch = false; send(Export.SEARCH) })
    if (confirmTranslation) Confirm("翻译选区文字", "将识别出的文字交给所选翻译应用或服务，仅发送文字。",
        { confirmTranslation = false }, { confirmTranslation = false; translate() })
}

@Composable private fun Candidate(title: String, preview: String, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MiuixTheme.colorScheme.surface)
        .clickable(onClick = click).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        QuietText(title)
        Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun Confirm(title: String, detail: String, cancel: () -> Unit, accept: () -> Unit) {
    OverlayDialog(show = true, title = title, onDismissRequest = cancel) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(detail)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton("取消", cancel, Modifier.weight(1f))
                TextButton("确认", accept, Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}
