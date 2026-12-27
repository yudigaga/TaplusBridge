package io.github.yudigaga.taplusbridge.ui

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.provider.CalendarContract
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.yudigaga.taplusbridge.recognition.SceneEntities.Entry
import io.github.yudigaga.taplusbridge.recognition.SceneEntities.Kind
import java.time.ZoneId
import java.time.ZoneOffset
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SceneEntityCard(
    entry: Entry,
    authorized: () -> Boolean = { true },
    onOpenLink: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val cloud = entry.cloud()
    val details = cloud?.description().orEmpty()
    val value = entry.value()
    val url = entry.url()
    fun notice(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun copy(content: String) {
        if (!authorized()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            notice("剪贴板不可用")
            return
        }
        val clip = ClipData.newPlainText(entry.label(), content)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        try {
            clipboard.setPrimaryClip(clip)
            notice("已复制")
        } catch (denied: SecurityException) {
            notice("系统未允许复制")
        }
    }
    fun open() {
        if (!authorized()) return
        try {
            if (url.isNotEmpty() && onOpenLink != null) onOpenLink(url)
            else sceneIntent(entry)?.let { context.startActivity(it) }
        } catch (missing: ActivityNotFoundException) {
            notice("没有可用的目标应用")
        } catch (denied: SecurityException) {
            notice("系统未允许打开")
        }
    }
    val action = when (entry.kind()) {
        Kind.PHONE -> "打开拨号盘"
        Kind.ADDRESS, Kind.COORDINATES -> "在地图查看"
        Kind.EMAIL -> "写邮件"
        Kind.TRACKING -> "联网搜索单号"
        Kind.DATETIME -> "添加到日历"
        Kind.PACKAGE -> "应用详情"
        Kind.FILE_PATH -> if (publicFolder(value) != null) "在文件管理器中查看" else null
        Kind.PRODUCT -> "分享口令"
        else -> if (url.isNotEmpty()) "打开链接" else null
    }
    SettingsCard(Modifier.testTag("scene.card." + entry.kind().name)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entry.label(), fontWeight = FontWeight.Medium)
            QuietText(value)
            if (entry.kind() == Kind.MARKDOWN) QuietText(url)
            if (details.isNotEmpty()) Text(details)
            if (entry.kind() == Kind.IP) QuietText((if (':' in value) "IPv6" else "IPv4") + " · 仅本地校验，未联网查询")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (cloud != null && cloud.code().isNotEmpty()) {
                    TextButton("复制提取码", { copy(cloud.code()) })
                }
                if (cloud != null && cloud.password().isNotEmpty()) {
                    TextButton("复制解压密码", { copy(cloud.password()) })
                }
                if (details.isNotEmpty()) {
                    TextButton("复制组合", { copy(entry.combined()) })
                }
                if (url.isNotEmpty()) TextButton("复制链接", { copy(url) })
                if (url.isEmpty() || entry.kind() == Kind.VIDEO || entry.kind() == Kind.MARKDOWN) {
                    val label = when (entry.kind()) {
                        Kind.MARKDOWN -> "复制标题"
                        Kind.VIDEO -> "复制文案"
                        else -> "复制"
                    }
                    TextButton(label, { copy(value) })
                }
                if (action != null) TextButton(action, { open() }, colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

private val sharedPathPrefix = Regex("^/(?:storage/emulated/0|sdcard)/")
private fun publicFolder(path: String): Uri? {
    val base = sharedPathPrefix.find(path)?.value ?: return null
    val folder = path.removePrefix(base).substringBeforeLast('/', "")
    if (folder.isBlank() || folder.split('/').any { it.isBlank() || it == "." || it == ".." } ||
        folder.substringBefore('/').equals("Android", ignoreCase = true)) return null
    return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder")
}

internal fun sceneIntent(entry: Entry): Intent? {
    val value = entry.value()
    return when (entry.kind()) {
        Kind.PHONE -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value.replace(" ", "").replace("-", ""), null))
        Kind.ADDRESS -> Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(value)).toUri())
        Kind.COORDINATES -> Intent(Intent.ACTION_VIEW, ("geo:" + value).toUri())
        Kind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", value, null))
        Kind.TRACKING -> Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, "快递 " + value)
        Kind.PACKAGE -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", value, null))
        Kind.DATETIME -> {
            val allDay = !value.contains(':')
            val zone = if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()
            val begin = entry.calendarTime().atZone(zone).toInstant().toEpochMilli()
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
        }
        Kind.PRODUCT -> Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value), "分享口令"
        )
        Kind.CLOUD, Kind.VIDEO, Kind.MARKDOWN, Kind.BASE64 ->
            Intent(Intent.ACTION_VIEW, entry.url().toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        Kind.FILE_PATH -> publicFolder(value)?.let {
            Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, it)
        }
        Kind.IP -> null
    }
}
