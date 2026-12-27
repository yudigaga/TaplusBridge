@file:JvmName("LinkToolsUi")
package io.github.yudigaga.taplusbridge.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.yudigaga.taplusbridge.links.LinkToolsActivity
import io.github.yudigaga.taplusbridge.links.ShortLinks
import io.github.yudigaga.taplusbridge.config.QueryCleanup
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor
import io.github.yudigaga.taplusbridge.recognition.OcrLinks
import io.github.yudigaga.taplusbridge.recognition.SceneCandidates
import io.github.yudigaga.taplusbridge.recognition.SceneEntities
import io.github.yudigaga.taplusbridge.imaging.SceneImageActivity
import io.github.yudigaga.taplusbridge.recognition.RouteLink
import io.github.yudigaga.taplusbridge.runtime.RuntimePublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

fun install(activity: LinkToolsActivity, controller: SettingsController, data: android.os.Bundle) {
    val links = data.getStringArrayList("links").orEmpty()
    activity.setContent {
        SettingsTheme {
            var apps by remember { mutableStateOf(emptyList<SettingsController.AppEntry>()) }
            LaunchedEffect(controller) { controller.loadInstalledApps { apps = it } }
            Scaffold(modifier = Modifier.fillMaxSize(), containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
                Tools(controller, apps, links, data.getString("source").orEmpty(), false, activity::finish, activity::finish,
                    activity::current, data)
            }
        }
    }
}

@Composable internal fun LinkLab(controller: SettingsController, apps: List<SettingsController.AppEntry>,
                                dismiss: () -> Unit, changed: () -> Unit) {
    Tools(controller, apps, emptyList(), "", true, dismiss, changed)
}

@Composable private fun Tools(controller: SettingsController, apps: List<SettingsController.AppEntry>,
                              initial: List<String>, origin: String, lab: Boolean, dismiss: () -> Unit, changed: () -> Unit,
                              current: () -> Boolean = { true }, evidence: android.os.Bundle? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var samples by remember { mutableStateOf(false) }
    var entities by remember { mutableStateOf<List<SceneEntities.Entry>>(emptyList()) }
    var labels by remember { mutableStateOf(evidence?.getIntArray("origins") ?: intArrayOf()) }
    val deliveredText = evidence?.getString("scene_text").orEmpty()
    val ocr = evidence?.getString("scene_ocr").orEmpty()
    var source by remember { mutableStateOf(origin) }
    var links by remember { mutableStateOf(initial) }
    var index by remember { mutableIntStateOf(if (initial.size == 1 && deliveredText.isEmpty() && ocr.isEmpty()) 0 else -1) }
    var resolved by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<String?>(null) }
    var localOnly by remember { mutableStateOf(origin.isNotBlank()) }
    var confirmNetwork by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val url = resolved ?: links.getOrNull(index)
    val validSource = source.isBlank() || source == "*" || io.github.yudigaga.taplusbridge.hook.HostPolicy.validPackage(source)
    fun authorized(): Boolean {
        if (!current()) {
            Toast.makeText(context, "配置已更改或链接已过期，请重新识别", Toast.LENGTH_LONG).show()
            dismiss()
            return false
        }
        return true
    }
    fun copy(value: String) {
        if (!authorized()) return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("链接", value))
        Toast.makeText(context, "已复制链接", Toast.LENGTH_SHORT).show()
    }
    fun send(intent: Intent, title: String) {
        if (!authorized()) return
        try { context.startActivity(Intent.createChooser(intent, title)) }
        catch (failure: android.content.ActivityNotFoundException) { message = "没有可用的目标应用" }
    }
    fun select(next: Int) { index = next; resolved = null; message = ""; picked = null }
    fun inspect(input: String, fromImage: String = "", fromLab: Boolean = false) {
        busy = true
        scope.launch {
            try {
                val (found, ranked) = withContext(Dispatchers.Default) {
                    val scene = SceneCandidates()
                    if (!fromLab) initial.forEachIndexed { i, link ->
                        val mask = evidence?.getIntArray("origins")?.getOrNull(i)
                        if (mask == null) scene.add(link, SceneCandidates.Origin.NATIVE)
                        else for (kind in SceneCandidates.Origin.entries) {
                            if ((mask and (1 shl kind.ordinal)) != 0) scene.add(link,kind)
                        }
                    }
                    val possible = if (fromLab) input else fromImage
                    if (possible.isNotBlank()) {
                        val reading = OcrLinks.read(possible, fromLab)
                        scene.addAll(reading.literal(), if (fromLab) SceneCandidates.Origin.SELECTED else SceneCandidates.Origin.OCR)
                        scene.addAll(reading.repaired(), SceneCandidates.Origin.REPAIRED)
                    }
                    val cards = (SceneEntities.extract(input) + SceneEntities.extract(fromImage)).distinct()
                    cards to scene.ordered()
                }
                if (fromLab && text != input) return@launch
                links = ranked.map { it.url() }
                labels = ranked.map { it.mask() }.toIntArray()
                entities = found
                select(if (ranked.size == 1 && found.isEmpty()) 0 else -1)
                if (links.isEmpty() && found.isEmpty()) message = "未发现可用的内容或链接"
            } catch (error: IllegalArgumentException) {
                message = "内容或链接数量超限，请分批测试"
            } finally { busy = false }
        }
    }
    LaunchedEffect(evidence) {
        if (deliveredText.isNotEmpty() || ocr.isNotEmpty()) inspect(deliveredText, ocr)
    }
    if (samples) {
        SceneLab({ sample ->
            samples = false; text = sample; links = emptyList(); entities = emptyList(); inspect(sample, fromLab = true)
        }) { samples = false }
        return
    }
    if (picker) {
        ApplicationPicker(controller, apps, false, { picked = it; picker = false; localOnly = source.isNotBlank() && source != "*" }) { picker = false }
        return
    }
    val target = picked
    if (target != null && url != null) {
        val key = RouteLink.ruleKey(url) ?: return
        val from = if (localOnly) source else "*"
        val targetName = apps.firstOrNull { it.packageName == target }?.label ?: target
        val same = controller.manualRuleEntries().filter { it.host == key && it.sourcePackage == from }
        OverlayDialog(show = true, title = "添加打开规则", onDismissRequest = { picked = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$key → $targetName", fontWeight = FontWeight.Medium)
                if (source.isNotBlank() && source != "*") SwitchPreference(localOnly, { localOnly = it },
                    title = "仅限当前来源", summary = source, modifier = Modifier.testTag("tools.local"))
                else QuietText("适用于所有来源")
                QuietText(if (same.isEmpty()) "只保存匹配条件，不保存完整网址。" else
                    "相同来源和条件已有手动规则，请在规则页检查后再添加。")
                if (message.isNotEmpty()) QuietText(message)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton("取消", { picked = null }, Modifier.weight(1f))
                    TextButton("保存规则", {
                        if (authorized()) try {
                            controller.saveIceRule(-1, from, key, target, "none", "")
                            RuntimePublisher.publishSavedSettings(context)
                            picked = null; revision++; message = "规则已保存"
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            changed()
                        } catch (failure: IllegalArgumentException) { message = failure.message ?: "规则保存失败" }
                        catch (failure: IllegalStateException) { message = failure.message ?: "规则保存失败" }
                    }, Modifier.weight(1f).testTag("tools.save"), enabled = same.isEmpty(), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
        return
    }
    if (confirmNetwork && url != null) {
        ConfirmDialog("联网解析短链接", "将向 ${url.toUri().host} 发送此短链接以获取跳转地址。最多访问 3 个受支持的短链地址，不打开落地页。",
            { confirmNetwork = false }) {
            confirmNetwork = false
            if (authorized()) {
                busy = true
                scope.launch {
                    try {
                        val policy = controller.queryCleanup()
                        val expanded = withContext(Dispatchers.IO) {
                            ShortLinks.expand(url) { !policy.excludes(it) && !QueryCleanup.defaults().forRouting(it).signed() }
                        }
                        if (authorized()) { resolved = expanded; message = "" }
                    } catch (e: java.io.IOException) { message = "未能解析短链接，仍保留原链接" }
                    finally { busy = false }
                }
            }
        }
        return
    }
    OverlayDialog(show = true, title = if (lab) "内容与链接测试台" else "识别结果", onDismissRequest = dismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            key(index, resolved) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalWindowInfo.current.containerDpSize.height * .62f)
                    .testTag("tools.list"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (lab && url == null) {
                        item {
                            TextField(text, { text = it; links = emptyList(); entities = emptyList(); message = "" },
                                label = "粘贴文字、卡片、文件或链接", minLines = 2, maxLines = 5,
                                modifier = Modifier.fillMaxWidth().testTag("tools.input"))
                        }
                        item {
                            TextField(source, { source = it.trim(); message = "" }, label = "来源包名（可留空）",
                                singleLine = true, modifier = Modifier.fillMaxWidth().testTag("tools.source"))
                        }
                        item {
                            TextButton(if (busy) "正在识别…" else "本地识别", {
                                inspect(text, fromLab = true)
                            }, Modifier.fillMaxWidth().testTag("tools.inspect"), enabled = !busy && validSource && text.isNotBlank(),
                                colors = ButtonDefaults.textButtonColorsPrimary())
                            if (!validSource) QuietText("请填写有效的应用包名")
                        }
                        item {
                            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton("框选图片", { context.startActivity(SceneImageActivity.pickIntent(context)) },
                                    Modifier.weight(1f).testTag("tools.image"))
                                TextButton("场景样例", { samples = true }, Modifier.weight(1f).testTag("tools.samples"), enabled = !busy)
                            }
                        }
                    }
                    if (message.isNotEmpty()) item { QuietText(message, Modifier.testTag("tools.message")) }
                    if (url == null) {
                        if (busy) item { QuietText("正在本地识别…") }
                        itemsIndexed(entities) { _, entry ->
                            SceneEntityCard(entry, ::authorized) { targetUrl ->
                                val request = LinkToolsActivity.destination(context, targetUrl, origin.ifBlank { null })
                                if (request != null) context.startActivity(request)
                                else Toast.makeText(context, "未找到可用目标，请检查打开规则", Toast.LENGTH_SHORT).show()
                            }
                        }
                        if (!lab && entities.isEmpty() && links.isEmpty() && !busy) {
                            val original = deliveredText.ifEmpty { ocr }
                            item {
                                QuietText(original)
                                TextButton("复制文字", { copy(original) }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (url == null && links.isNotEmpty()) {
                        item { SectionLabel("识别到 ${links.size} 条链接，选择一条查看") }
                        itemsIndexed(links) { i, link ->
                            val via = labels.getOrNull(i)?.let { SceneCandidates.describe(it) }
                            ArrowPreference(title = "${i+1} · " + RouteLink.ruleKey(link), summary = listOfNotNull(via,link.take(120)).joinToString("\n"),
                                onClick = { select(i) }, modifier = Modifier.testTag("tools.item.$i"))
                        }
                    } else if (url != null) {
                        val policy = controller.queryCleanup()
                        val cleanup = policy.preview(url)
                        val clean = cleanup.url()
                        item {
                            labels.getOrNull(index)?.let { QuietText(SceneCandidates.describe(it), Modifier.testTag("tools.origin")) }
                            SectionLabel(if (resolved == null) "原始链接" else "短链解析结果")
                            QuietText(url, Modifier.testTag("tools.original"))
                            if (clean != url) {
                                SectionLabel("纯净链接")
                                QuietText(clean, Modifier.testTag("tools.cleaned"))
                            }
                            if (cleanup.removed().isNotEmpty()) QuietText("移除参数 " + cleanup.removed().joinToString("、"))
                            if (cleanup.redirects() > 0) QuietText("已展开 ${cleanup.redirects()} 层跳转")
                            if (cleanup.reason().isNotBlank()) QuietText(cleanup.reason())
                        }
                        item {
                            val preview = remember(url, source, revision) { controller.matchPreview(url, source) }
                            SectionLabel("打开规则")
                            QuietText(preview.sourceStatus)
                            Text(preview.title, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("tools.route"))
                            QuietText(preview.detail)
                        }
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton("复制原链接", { copy(links[index]) }, Modifier.weight(1f).testTag("tools.copy"))
                                TextButton("复制纯净链接", { copy(clean) }, Modifier.weight(1f).testTag("tools.copyClean"))
                            }
                        }
                        item {
                            TextButton("分享纯净链接", { send(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, clean), "分享纯净链接") },
                                Modifier.fillMaxWidth().testTag("tools.share"))
                        }
                        if (RouteLink.validHttp(clean)) item {
                            TextButton("使用其他应用打开", { send(Intent(Intent.ACTION_VIEW, clean.toUri()).addCategory(Intent.CATEGORY_BROWSABLE), "打开链接") },
                                Modifier.fillMaxWidth().testTag("tools.open"))
                        }
                        if (ShortLinks.supports(url) && !policy.excludes(url) && !QueryCleanup.defaults().forRouting(url).signed()) item {
                            TextButton(if (busy) "解析中…" else "联网解析短链接", { confirmNetwork = true },
                                Modifier.fillMaxWidth().testTag("tools.expand"), enabled = !busy)
                        }
                        item {
                            TextButton("为 ${RouteLink.ruleKey(url)} 添加规则", { if (authorized()) { message = ""; picker = true } },
                                Modifier.fillMaxWidth().testTag("tools.add"), enabled = !busy, colors = ButtonDefaults.textButtonColorsPrimary())
                        }
                    }
                }
            }
            if (url != null && (lab || entities.isNotEmpty() || links.size > 1 || resolved != null)) {
                TextButton(if (resolved != null) "返回原链接" else if (entities.isNotEmpty()) "返回识别结果" else if (links.size > 1) "返回链接列表" else "重新测试",
                    { if (resolved != null) resolved = null else select(-1) }, Modifier.fillMaxWidth().testTag("tools.back"), enabled = !busy)
            }
            TextButton("关闭", dismiss, Modifier.fillMaxWidth().testTag("tools.close"))
        }
    }
}
