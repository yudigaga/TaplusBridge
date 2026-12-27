package io.github.yudigaga.taplusbridge.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry
import io.github.yudigaga.taplusbridge.rules.RuleRepository
import io.github.yudigaga.taplusbridge.config.QueryCleanup
import io.github.yudigaga.taplusbridge.config.SettingsBackup
import io.github.yudigaga.taplusbridge.hook.HostPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private class TransferPreview(val title: String, val lines: List<String>, val apply: () -> String)

private fun RuleRepository.ImportPreview.summaryLines(): List<String> = buildList {
    add("新增 " + additions().size + " 条，重复 " + duplicates().size + " 条，冲突 " + conflicts().size + " 组")
    if (conflicts().isNotEmpty()) {
        add("同优先级有多个目标，同时可用时无法自动选择")
        addAll(conflicts())
    }
    fun describe(rule: LinkRuleEntry) = (if (rule.sourcePackage == "*") "所有来源" else rule.sourcePackage) +
        " · " + rule.host + " → " + rule.targetPackage
    if (additions().isNotEmpty()) add("新增规则")
    additions().forEach { add(describe(it)) }
    if (duplicates().isNotEmpty()) add("重复规则，将跳过")
    duplicates().forEach { add(describe(it)) }
}

@Composable internal fun RuleSettingsScreen(
    controller: SettingsController,
    apps: List<SettingsController.AppEntry>,
    revision: Int,
    nativeEnabled: Boolean,
    cloudLinkHandoffEnabled: Boolean,
    bottomBar: @Composable () -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember(revision) { controller.ruleEntries() }
    val manual = remember(revision) { controller.manualRuleEntries() }
    val disabled = remember(revision) { controller.disabledTargets() }
    val online = remember(revision) { controller.onlineRulesState() }
    val appMap = remember(apps) { apps.associateBy { it.packageName } }
    var query by rememberSaveable { mutableStateOf("") }
    var editor by rememberSaveable { mutableStateOf(false) }
    var manualIndex by rememberSaveable { mutableIntStateOf(-1) }
    var draftHost by rememberSaveable { mutableStateOf("") }
    var draftTarget by rememberSaveable { mutableStateOf("") }
    var draftSource by rememberSaveable { mutableStateOf("*") }
    var draftNote by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var formError by remember { mutableStateOf("") }
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var onlyInstalled by rememberSaveable { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var backupFile by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<TransferPreview?>(null) }
    var deleting by remember { mutableStateOf<List<LinkRuleEntry>?>(null) }
    var saving by remember { mutableStateOf(false) }
    val toast: (String) -> Unit = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    fun changeRules(action: () -> Unit) {
        try { action(); onChanged() }
        catch (error: RuntimeException) {
            onChanged(); message = error.message ?: "规则保存失败，请重试"; dialog = "message"
        }
    }
    fun openEditor(entry: LinkRuleEntry? = null, target: String = "") {
        manualIndex = if (entry?.source == LinkRuleEntry.SOURCE_MANUAL) manual.indexOf(entry) else -1
        draftHost = entry?.host.orEmpty(); draftTarget = entry?.targetPackage ?: target
        draftSource = entry?.sourcePackage ?: "*"
        draftNote = entry?.note.orEmpty(); advanced = false; formError = ""; editor = true
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val restore = backupFile
            val work = io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle.acquire()
            try {
                pending = withContext(Dispatchers.IO) {
                    if (restore) {
                        val backup = SettingsBackup(context.applicationContext)
                        val preview = backup.preview(readRuleFile(context, uri, SettingsBackup.MAX_BYTES))
                        TransferPreview("恢复设置", preview.summary().lines()) {
                            backup.restore(preview)
                            "设置已恢复"
                        }
                    } else {
                        val preview = controller.previewRules(readRuleFile(context, uri, 1_048_576))
                        TransferPreview("导入手动规则", preview.summaryLines()) {
                            "已导入 " + controller.confirmRules(preview) + " 条手动规则"
                        }
                    }
                }
                dialog = null
            } catch (error: Exception) { message = error.message ?: "无法读取所选文件"; dialog = "message" }
            finally { work.close() }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val backup = backupFile
            val work = io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle.acquire()
            try {
                withContext(Dispatchers.IO) {
                    val export = if (backup) SettingsBackup(context.applicationContext).exportJson() else controller.exportRules()
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }
                        .use { it.write(export.toByteArray(Charsets.UTF_8)) }
                }
                toast(if (backup) "设置已备份" else "手动规则已导出")
            } catch (error: Exception) { message = error.message ?: "导出失败"; dialog = "message" }
            finally { work.close() }
        }
    }
    fun openFile(backup: Boolean) {
        backupFile = backup
        importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }
    BackHandler(editor) { editor = false; formError = "" }
    Scaffold(
        modifier = Modifier.testTag(if (editor) "page.rule_editor" else "page.rules"),
        topBar = {
            TopAppBar(title = if (editor) if (manualIndex < 0) "添加规则" else "编辑规则" else "流转规则",
                subtitle = if (editor) "选择目标应用，填写域名或协议" else "按域名或协议匹配应用",
                navigationIcon = {
                    if (editor) IconButton({ editor = false }) { Icon(SettingsIcons.Back, "返回") }
                }, actions = {
                    if (!editor) IconButton({ openEditor() }, Modifier.testTag("rules.add")) { Icon(SettingsIcons.Plus, "添加规则") }
                    else TextButton("保存", {
                        try {
                            controller.saveIceRule(manualIndex, draftSource, draftHost, draftTarget, LinkRuleEntry.CONVERSION_NONE, draftNote)
                            onChanged(); editor = false; toast("规则已保存")
                        } catch (error: RuntimeException) { formError = error.message ?: "规则格式有误" }
                    }, Modifier.testTag("editor.save"))
                })
        },
        bottomBar = { if (!editor) bottomBar() },
    ) { padding ->
        if (editor) {
            LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { SectionLabel("应用与网站") }
                item {
                    SettingsCard {
                        ArrowPreference(title = "目标应用", summary = appMap[draftTarget]?.label ?: draftTarget.ifBlank { "选择已安装或冻结的应用" },
                            onClick = { picker = "target" }, modifier = Modifier.testTag("editor.pick_target"),
                            startAction = { AppIcon(controller, appMap[draftTarget]) })
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextField(draftHost, { draftHost = it }, label = "域名、网址或协议", singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("editor.host"))
                            QuietText("网页填写域名或完整网址；磁力填写 magnet:，电驴填写 ed2k:。也可粘贴完整链接，保存时提取匹配条件，按目标应用支持的入口打开。")
                        }
                    }
                }
                item {
                    SettingsCard {
                        ArrowPreference(title = "高级选项", summary = if (advanced) "来源应用与备注" else "默认所有来源，备注可选",
                            onClick = { advanced = !advanced }, modifier = Modifier.testTag("editor.advanced"))
                    }
                }
                if (advanced) item {
                    SettingsCard {
                        ArrowPreference(title = "来源应用", summary = if (draftSource == "*" || draftSource.isBlank()) "所有应用" else appMap[draftSource]?.label ?: draftSource,
                            onClick = { picker = "source" }, modifier = Modifier.testTag("editor.pick_source"))
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            TextField(draftSource, { draftSource = it }, label = "来源包名，* 表示所有应用", singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("editor.source"))
                        }
                    }
                }
                if (advanced) item {
                    SettingsCard {
                        Column(Modifier.padding(16.dp)) {
                            TextField(draftNote, { draftNote = it }, label = "备注（选填）", maxLines = 3,
                                modifier = Modifier.fillMaxWidth().testTag("editor.note"))
                        }
                    }
                }
                if (formError.isNotEmpty()) item { Text(formError, Modifier.padding(8.dp).testTag("editor.error"), color = MiuixTheme.colorScheme.error, fontSize = 14.sp) }
                if (manualIndex >= 0) item { TextButton("删除这条规则", { dialog = "delete" }, Modifier.fillMaxWidth().testTag("editor.delete")) }
                item { Spacer(Modifier.height(24.dp)) }
            }
        } else {
            val groups = entries.groupBy { it.targetPackage }.filter { (pkg, rules) ->
                (!onlyInstalled || pkg in appMap) && (query.isBlank() || pkg.contains(query, true)
                    || appMap[pkg]?.label?.contains(query, true) == true || rules.any { it.host.contains(query, true) || it.sourcePackage.contains(query, true) })
            }.toList().sortedWith(compareBy({ it.first !in appMap }, { appMap[it.first]?.label ?: it.first }))
            LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("rules.list"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    SettingsCard {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { Text("${entries.size} 条规则", fontSize = 21.sp, fontWeight = FontWeight.SemiBold); QuietText("${entries.map { it.targetPackage }.distinct().size} 个目标应用 · 手动优先") }
                                Tag("IceBridge", true)
                            }
                            TextField(query, { query = it }, label = "搜索应用、域名、协议或来源", singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("rules.search"))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(if (onlyInstalled) "仅已安装 ✓" else "全部应用", { onlyInstalled = !onlyInstalled }, Modifier.testTag("rules.installed"))
                                TextButton("匹配预览", { dialog = "preview" }, Modifier.testTag("rules.preview"))
                            }
                            TextButton("内容与链接测试台", { dialog = "lab" }, Modifier.fillMaxWidth().testTag("rules.lab"))
                        }
                    }
                }
                item {
                    SettingsCard {
                        ArrowPreference(title = "打开行为", summary = "网盘适配${if (cloudLinkHandoffEnabled) "已开启" else "已关闭"} · 原生兜底${if (nativeEnabled) "已开启" else "已关闭"} · 链接清理",
                            onClick = { dialog = "behavior" }, modifier = Modifier.testTag("rules.behavior"))
                        ArrowPreference(title = "规则管理", summary = "在线规则、手动规则导入导出、设置备份与恢复",
                            onClick = { dialog = "manage" }, modifier = Modifier.testTag("rules.manage"))
                    }
                }
                if (groups.isEmpty()) item {
                    SettingsCard {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (entries.isEmpty()) "尚无规则" else if (query.isNotBlank()) "没有搜索结果" else "没有符合已安装筛选的应用", fontWeight = FontWeight.SemiBold)
                            QuietText(if (entries.isEmpty()) "可以同步在线规则，或选择应用添加网站规则。"
                                else "本地仍保留 ${entries.size} 条规则，可清除搜索或切换全部应用查看。")
                        }
                    }
                }
                items(groups, key = { it.first }) { (pkg, rules) ->
                    val open = expanded == pkg || query.isNotBlank()
                    val app = appMap[pkg]
                    SettingsCard {
                        Row(Modifier.fillMaxWidth().clickable { expanded = if (open) null else pkg }.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppIcon(controller, app)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(app?.label ?: pkg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                QuietText("${rules.size} 条规则" + if (app == null) " · 未安装" else "")
                            }
                            if (rules.any { it.source == LinkRuleEntry.SOURCE_MANUAL }) {
                                TextButton("删除", {
                                    deleting = rules.filter { it.source == LinkRuleEntry.SOURCE_MANUAL }
                                }, Modifier.testTag("rule.delete.$pkg"))
                            }
                            Switch(pkg !in disabled, { value -> changeRules { controller.setTargetEnabled(pkg, value) } }, Modifier.testTag("rule.target.$pkg"))
                        }
                        if (open) {
                            rules.forEach { rule ->
                                ArrowPreference(title = rule.host,
                                    summary = (if (rule.source == LinkRuleEntry.SOURCE_MANUAL) "手动" else "在线") + " · " +
                                        (if (rule.sourcePackage == "*") "所有来源" else appMap[rule.sourcePackage]?.label ?: rule.sourcePackage),
                                    onClick = { openEditor(rule) },
                                    modifier = Modifier.testTag("rule.row.${rule.host}.$pkg"))
                            }
                            TextButton("为此应用添加手动规则", { openEditor(target = pkg) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
                        } else QuietText(rules.map { it.host }.distinct().take(3).joinToString(" · ") + if (rules.size > 3) " …" else "",
                            Modifier.padding(start = 68.dp, end = 16.dp, bottom = 16.dp))
                    }
                }
                item { QuietText("同一域名或协议有多个可用目标时不会猜测。停用不使用的应用，或添加更明确的来源条件。", Modifier.padding(8.dp)) }
            }
        }
    }
    val transfer = pending
    val removal = deleting
    if (removal != null) {
        val pkg = removal.first().targetPackage
        val name = appMap[pkg]?.label ?: pkg
        val onlineCount = entries.count { it.targetPackage == pkg && it.source == LinkRuleEntry.SOURCE_ONLINE }
        val result = if (onlineCount > 0) "保留 $onlineCount 条在线规则和当前开关状态。"
            else "该应用将从规则列表中移除，不会被卸载。"
        ConfirmDialog("删除应用规则", "将删除「$name」在所有来源下的 ${removal.size} 条手动规则。$result", { deleting = null }) {
            deleting = null
            changeRules {
                controller.deleteManualRulesForTarget(pkg, removal)
                if (expanded == pkg && onlineCount == 0) expanded = null
                toast("已删除 ${removal.size} 条手动规则")
            }
        }
    } else if (transfer != null) {
        val dismiss = { if (!saving) pending = null }
        OverlayDialog(show = true, title = transfer.title, onDismissRequest = dismiss) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LazyColumn(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .46f)
                    .testTag("transfer.summary"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(transfer.lines) { text -> QuietText(text) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton("取消", dismiss, Modifier.weight(1f).testTag("transfer.cancel"), enabled = !saving)
                    TextButton(if (saving) "处理中…" else "确认", {
                        saving = true
                        scope.launch {
                            val work = io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle.acquire()
                            try {
                                val result = withContext(Dispatchers.IO) { transfer.apply() }
                                onChanged()
                                toast(result)
                            } catch (error: Exception) { message = error.message ?: "保存失败"; dialog = "message" }
                            finally { pending = null; saving = false; work.close() }
                        }
                    }, Modifier.weight(1f).testTag("transfer.confirm"), enabled = !saving, colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    } else if (picker != null) {
        ApplicationPicker(controller, apps, picker == "source", {
            if (picker == "source") draftSource = it else draftTarget = it
            picker = null
        }) { picker = null }
    } else key(dialog) { when (dialog) {
        "message" -> MessageDialog("规则操作", message) { dialog = null }
        "delete" -> ConfirmDialog("删除规则", "只删除这条手动规则，在线规则仍保留。", { dialog = null }) {
            changeRules { controller.deleteIceRule(manualIndex); editor = false; dialog = null }
        }
        "clear" -> ConfirmDialog("清空手动规则", "已保存的手动规则将被删除，在线缓存不会改变。", { dialog = "manage" }) {
            changeRules { controller.clearManualRules(); dialog = "manage" }
        }
        "preview" -> RulePreview(controller) { dialog = null }
        "lab" -> LinkLab(controller, apps, { dialog = null }, onChanged)
        "cleanup" -> CleanupDialog(controller, { dialog = "behavior" }) { onChanged(); dialog = "behavior" }
        "behavior" -> OverlayDialog(show = true, title = "打开行为", onDismissRequest = { dialog = null }) {
            Column(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .60f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    SwitchPreference(cloudLinkHandoffEnabled, { value -> changeRules { controller.setCloudLinkHandoffEnabled(value) } },
                        title = "网盘链接适配", summary = "使用已适配网盘的应用入口打开分享链接；关闭后按原网址流转。切换立即保存。",
                        modifier = Modifier.testTag("toggle.cloud_handoff")
                            .semantics { toggleableState = if (cloudLinkHandoffEnabled) ToggleableState.On else ToggleableState.Off })
                    if (cloudLinkHandoffEnabled) QuietText("已适配：123、百度、阿里、夸克、115、迅雷的指定分享地址。115、迅雷使用应用内网页；阿里暂仅无提取码链接。其他网盘保留原网址。磁力与 ed2k 始终按协议规则流转。", Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(nativeEnabled, { value -> changeRules { controller.setNativeEnabled(value) } },
                        title = "原生目标兜底", summary = "无匹配规则时，接管传送门提供的原生目标；规则命中不受影响。切换立即保存。",
                        modifier = Modifier.testTag("toggle.native")
                            .semantics { toggleableState = if (nativeEnabled) ToggleableState.On else ToggleableState.Off })
                    ArrowPreference(title = "链接清理", summary = if (controller.queryCleanup().enabled()) "自动清理追踪参数，可补充规则" else "已关闭",
                        onClick = { dialog = "cleanup" }, modifier = Modifier.testTag("rules.cleanup"))
                }
                TextButton("完成", { dialog = null }, Modifier.fillMaxWidth().testTag("rules.behavior.close"),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
        "manage" -> OverlayDialog(show = true, title = "规则管理", onDismissRequest = { dialog = null }) {
            Column(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .60f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    ArrowPreference(title = "在线规则", summary = "本地缓存 r${online.revision} · ${online.ruleCount} 条" + if (online.sourceName.isNullOrBlank()) "" else " · ${online.sourceName}",
                        onClick = { dialog = "online" }, modifier = Modifier.testTag("rules.online"), endActions = { Tag(if (updating) "同步中" else "管理") })
                    ArrowPreference(title = "导入手动规则", summary = "兼容 IceBridge JSON 规则文件",
                        onClick = { openFile(false) }, modifier = Modifier.testTag("rules.import"))
                    ArrowPreference(title = "导出手动规则", summary = "保存来源、网站、目标与备注", onClick = {
                        try { controller.exportRules(); backupFile = false; exporter.launch("TaplusBridge-rules.json") }
                        catch (error: RuntimeException) { message = error.message ?: "导出失败"; dialog = "message" }
                    }, modifier = Modifier.testTag("rules.export"))
                    ArrowPreference(title = "清空手动规则", summary = "保留已校验的在线规则", onClick = { dialog = "clear" }, modifier = Modifier.testTag("rules.clear"))
                    ArrowPreference(title = "备份设置", summary = "保存规则与偏好，不含密钥、授权或在线缓存",
                        onClick = { backupFile = true; exporter.launch("TaplusBridge-settings.json") }, modifier = Modifier.testTag("settings.backup"))
                    ArrowPreference(title = "恢复设置", summary = "查看差异，确认后替换本机可迁移设置",
                        onClick = { openFile(true) }, modifier = Modifier.testTag("settings.restore"))
                }
                TextButton("完成", { dialog = null }, Modifier.fillMaxWidth().testTag("rules.manage.close"),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
        "online" -> OverlayDialog(show = true, title = "在线规则", onDismissRequest = { dialog = "manage" }) {
            Column(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .60f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuietText("使用 IceBridge 自有规则源，完整快照校验后替换，手动规则不受刷新影响。")
                    SwitchPreference(online.enabled, { value -> changeRules { controller.setOnlineUpdatesEnabled(value) } }, title = "允许在线更新", summary = "关闭后仍使用已校验的缓存", modifier = Modifier.testTag("online.enabled"))
                    QuietText("缓存修订：r${online.revision}\n缓存规则：${online.ruleCount} 条\n来源：${online.sourceName}\n状态：${online.status}", Modifier.testTag("online.cache"))
                    QuietText("关闭更新仍使用已有缓存，重新打开页面不会清空规则。")
                    TextButton(if (updating) "正在同步…" else "立即同步", {
                        if (!updating) {
                            updating = true
                            controller.refreshOnlineRules { result -> updating = false; onChanged(); toast(result.message) }
                        }
                    }, Modifier.fillMaxWidth().testTag("online.refresh"), enabled = online.enabled && !updating, colors = ButtonDefaults.textButtonColorsPrimary())
                }
                TextButton("返回规则管理", { dialog = "manage" }, Modifier.fillMaxWidth().testTag("online.close"))
            }
        }
    } }
}

@Composable internal fun ApplicationPicker(controller: SettingsController, apps: List<SettingsController.AppEntry>, source: Boolean,
                                          selected: (String) -> Unit, dismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val maxHeight = LocalWindowInfo.current.containerDpSize.height * .60f
    val found = remember(query, apps, source) { apps.filter { (source || HostPolicy.validTarget(it.packageName)) && (it.label.contains(query, true) || it.packageName.contains(query, true)) } }
    OverlayDialog(show = true, title = if (source) "选择来源应用" else "选择目标应用", onDismissRequest = dismiss) {
        Column(Modifier.heightIn(max = maxHeight), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(query, { query = it }, label = "搜索应用名或包名", singleLine = true, modifier = Modifier.fillMaxWidth().testTag("picker.search"))
            LazyColumn(Modifier.weight(1f, fill = false).testTag("picker.apps")) {
                if (source) item { ArrowPreference(title = "所有应用", summary = "不限来源", onClick = { selected("*") }) }
                items(found, key = { it.packageName }) { app ->
                    ArrowPreference(title = app.label, summary = app.packageName, startAction = { AppIcon(controller, app) },
                        onClick = { selected(app.packageName) }, modifier = Modifier.testTag("picker.${app.packageName}"))
                }
                if (found.isEmpty()) item { QuietText("没有找到应用，请确认已安装在当前用户中。", Modifier.padding(16.dp)) }
            }
            TextButton("取消", dismiss, Modifier.fillMaxWidth())
        }
    }
}

@Composable private fun RulePreview(controller: SettingsController, dismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<SettingsController.Preview?>(null) }
    OverlayDialog(show = true, title = "匹配预览", summary = "只检查规则，不打开或解冻应用", onDismissRequest = dismiss) {
        Column(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .60f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(url, { url = it; result = null }, label = "粘贴网页、磁力或 ed2k 链接", singleLine = true, modifier = Modifier.fillMaxWidth().testTag("preview.url"))
            TextField(source, { source = it; result = null }, label = "来源包名（可留空）", singleLine = true, modifier = Modifier.fillMaxWidth().testTag("preview.source"))
            result?.let {
                Text(it.sourceStatus, modifier = Modifier.testTag("preview.permission"))
                Text(it.title, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("preview.result"))
                QuietText(it.detail)
            }
            TextButton("检查匹配", { result = controller.matchPreview(url, source) }, Modifier.fillMaxWidth().testTag("preview.check"), colors = ButtonDefaults.textButtonColorsPrimary())
            TextButton("关闭", dismiss, Modifier.fillMaxWidth())
        }
    }
}

@Composable private fun CleanupDialog(controller: SettingsController, dismiss: () -> Unit, saved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = remember { controller.queryCleanup() }
    var enabled by rememberSaveable { mutableStateOf(original.enabled()) }
    var rules by rememberSaveable { mutableStateOf(original.editorText()) }
    var exceptions by rememberSaveable { mutableStateOf(original.exceptionsText()) }
    var showBuiltIns by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var trial by remember { mutableStateOf<QueryCleanup.Preview?>(null) }
    var transferring by remember { mutableStateOf(false) }
    fun draft() = QueryCleanup.fromEditor(enabled, rules, exceptions)
    fun invalidate() { trial = null; error = "" }
    fun transfer(uri: Uri?, importing: Boolean) {
        if (uri == null) return
        transferring = true
        invalidate()
        scope.launch {
            val work = io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle.acquire()
            try {
                if (importing) {
                    val imported = withContext(Dispatchers.IO) {
                        QueryCleanup.parse(readRuleFile(context, uri, 32_768))
                    }
                    rules = imported.editorText()
                    exceptions = imported.exceptionsText()
                    Toast.makeText(context, "已导入草稿，保存后生效", Toast.LENGTH_SHORT).show()
                } else {
                    val json = draft().toJson()
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }
                            .use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                    Toast.makeText(context, "已导出链接清理规则", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "无法读写清理规则文件" }
            finally { transferring = false; work.close() }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { transfer(it, true) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { transfer(it, false) }
    OverlayDialog(show = true, title = "链接清理", onDismissRequest = dismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height * .45f)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SwitchPreference(enabled, { enabled = it; invalidate() }, title = "自动清理追踪参数",
                    summary = "已内置常用规则，无需填写。关闭后手动规则也会停用。",
                    modifier = Modifier.testTag("cleanup.enabled")
                        .semantics { toggleableState = if (enabled) ToggleableState.On else ToggleableState.Off })
                TextButton(if (showBuiltIns) "收起内置规则" else "查看内置规则", { showBuiltIns = !showBuiltIns },
                    Modifier.fillMaxWidth().testTag("cleanup.builtins"))
                if (showBuiltIns) {
                    Text("所有网站", fontWeight = FontWeight.Medium)
                    QuietText(QueryCleanup.COMMON_NAMES.joinToString("、"), Modifier.testTag("cleanup.common"))
                    Text("指定网站及其子域名", fontWeight = FontWeight.Medium)
                    QuietText(QueryCleanup.SITES.joinToString("\n") { site ->
                        site.domains().joinToString("、") + " · " + site.names().joinToString("、")
                    }, Modifier.testTag("cleanup.sites"))
                    QuietText("微信仅清理公众号文章链接。带签名、授权标记的地址、磁力和 ed2k 保留原文。")
                }
                TextField(rules, { rules = it; invalidate() }, label = "手动补充规则（可留空）",
                    minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth().testTag("cleanup.rules"))
                QuietText("每行填写完整域名和要删除的参数名，例如 example.com spm。手动规则只匹配该域名，参数名区分大小写。")
                TextField(exceptions, { exceptions = it; invalidate() }, label = "例外域名（每行一个）",
                    minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("cleanup.exceptions"))
                QuietText("例外域名及其子域名保留原链接，优先于内置和手动规则。")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton("导入清理规则", {
                        importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }, Modifier.weight(1f).testTag("cleanup.import"), enabled = !transferring)
                    TextButton("导出清理规则", {
                        try { draft(); exporter.launch("taplus-cleanup.json") }
                        catch (failure: RuntimeException) { error = failure.message ?: "无法导出清理规则" }
                    }, Modifier.weight(1f).testTag("cleanup.export"), enabled = !transferring)
                }
                QuietText("导入会替换草稿中的手动规则和例外域名，保留当前开关。可先试跑再保存。")
                TextField(url, { url = it; invalidate() }, label = "粘贴链接试跑", singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("cleanup.url"))
                QuietText("试跑、纯净复制和分享会离线展开最多 4 层明确跳转。普通打开只清理原网址的参数。")
                TextButton("用当前草稿试跑", {
                    invalidate()
                    try { trial = draft().preview(url.trim()) }
                    catch (failure: IllegalArgumentException) { error = failure.message ?: "请检查清理规则" }
                }, Modifier.fillMaxWidth().testTag("cleanup.try"), enabled = !transferring && url.isNotBlank())
                trial?.let { result ->
                    if (result.redirects() > 0) QuietText("已展开 " + result.redirects() + " 层跳转")
                    if (result.removed().isNotEmpty())
                        QuietText("已删除 " + result.removed().joinToString("、"), Modifier.testTag("cleanup.removed"))
                    if (result.reason().isNotEmpty()) QuietText(result.reason(), Modifier.testTag("cleanup.reason"))
                    Text(result.url(), modifier = Modifier.testTag("cleanup.result"))
                }
            }
            if (error.isNotEmpty()) Text(error, color = MiuixTheme.colorScheme.error, modifier = Modifier.testTag("cleanup.error"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton("取消", dismiss, Modifier.weight(1f).testTag("cleanup.cancel"))
                TextButton("保存", {
                    try { controller.setQueryCleanup(draft()); saved() }
                    catch (failure: RuntimeException) { error = failure.message ?: "保存失败" }
                }, Modifier.weight(1f).testTag("cleanup.save"), enabled = !transferring, colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

private fun readRuleFile(context: Context, uri: Uri, limit: Int): String {
    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开所选文件" }.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) {
                if (limit < 1_048_576) "文件超过 " + limit / 1024 + " KiB" else "文件超过 " + limit / 1_048_576 + " MiB"
            }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
}
