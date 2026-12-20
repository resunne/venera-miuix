package com.venera.compose.feature

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.venera.compose.sync.BackupExtraOptions
import com.venera.compose.sync.BackupManager
import com.venera.compose.sync.BackupTransfers
import com.venera.compose.sync.SourceAccountMode
import com.venera.compose.sync.WebDavConfig
import com.venera.compose.sync.WebDavAutoSyncScheduler
import com.venera.compose.sync.WebDavFileItem
import com.venera.compose.sync.WebDavSyncManager
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.venera.compose.components.venera.VeneraIconButton
import com.venera.compose.components.venera.VeneraTextField
import com.venera.compose.feature.settings.SettingsToggle
import com.venera.compose.ui.tokens.VeneraTokens

/**
 * 生产级云同步与备份恢复配置页面
 */
@Composable
fun SyncBackupScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncManager = remember { WebDavSyncManager.getInstance(context) }
    val backupManager = remember { BackupManager.getInstance(context) }

    var config by remember { mutableStateOf(syncManager.getConfig()) }
    var serverUrl by remember { mutableStateOf(config.serverUrl) }
    var username by remember { mutableStateOf(config.username) }
    var password by remember { mutableStateOf(config.password) }
    var remotePath by remember { mutableStateOf(config.remotePath) }

    // 周期同步：开关、分钟数、账号档都从已保存配置读；分钟数用文本态，避免输入中就被钳成 15。
    var autoSync by remember { mutableStateOf(config.autoSync) }
    var autoSyncIntervalText by remember { mutableStateOf(config.autoSyncIntervalMinutes.toString()) }
    val normalizedInterval = autoSyncIntervalText.toLongOrNull()
        ?.let { WebDavAutoSyncScheduler.normalizeIntervalMinutes(it) }
        ?: 60L

    // 整机状态三栏：默认跟随已保存配置；改了但没点保存也照样作用于本次上传/导出。
    var includePreferences by remember { mutableStateOf(config.includePreferences) }
    var includeCookies by remember { mutableStateOf(config.includeCookies) }
    var includeSourceScripts by remember { mutableStateOf(config.includeSourceScripts) }
    val extraOptions = BackupExtraOptions(includePreferences, includeCookies, includeSourceScripts)

    var isOperating by remember { mutableStateOf(false) }
    var remoteBackups by remember { mutableStateOf<List<WebDavFileItem>>(emptyList()) }

    // 「立即上传云端」「导出本地备份」「周期同步」共用这一档。
    var sourceAccountMode by remember {
        mutableStateOf(
            runCatching { SourceAccountMode.valueOf(config.sourceAccountMode) }
                .getOrDefault(SourceAccountMode.NONE)
        )
    }

    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    // 本地备份文件导入器（与设置页共用搬运链：拷进缓存 → 解包 → 删缓存）
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isOperating = true
                val res = BackupTransfers.importBackupFrom(context, uri)
                isOperating = false
                res.onSuccess { sum ->
                    Toast.makeText(context, BackupTransfers.describeResult(sum), Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    android.util.Log.w("VeneraDebug", "sync-backup import failed", e)
                    Toast.makeText(context, "这个备份没能导入 🥲 确认选的是 Venera 导出的文件", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VeneraIconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "云同步与备份恢复",
                    fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.chevron,
                    fontWeight = com.venera.compose.ui.tokens.VeneraTokens.type.weightBold,
                    color = MiuixTheme.colorScheme.onSurface
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. WebDAV 云同步配置
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(com.venera.compose.ui.tokens.VeneraTokens.shape.badge))
                                    .background(com.venera.compose.ui.tokens.SettingsBadgeColors.Connectivity),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.CloudSync, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(text = "WebDAV 云端同步", fontSize = 15.sp, fontWeight = com.venera.compose.ui.tokens.VeneraTokens.type.weightSemibold)
                                Text(text = "支持坚果云、Nextcloud、Alist 等标准 WebDAV 网盘", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        VeneraTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            label = "服务器地址 (URL)",
                            placeholder = "https://dav.jianguoyun.com/dav/",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VeneraTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = "账号",
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            VeneraTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = "密码 / 应用令牌",
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        VeneraTextField(
                            value = remotePath,
                            onValueChange = { remotePath = it },
                            label = "远程备份目录",
                            placeholder = "/Venera/",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        SettingsToggle(
                            title = "周期性自动同步",
                            summary = "按周期检查同步项，有变动才上传；上传前若云端比本地新会先恢复再传，无变动跳过（任意已连接网络）",
                            checked = autoSync,
                            onCheckedChange = {
                                autoSync = it
                                if (it) {
                                    WebDavAutoSyncScheduler.enable(context, normalizedInterval)
                                } else {
                                    WebDavAutoSyncScheduler.disable(context)
                                }
                            },
                        )
                        VeneraTextField(
                            value = autoSyncIntervalText,
                            onValueChange = { raw -> autoSyncIntervalText = raw.filter { it.isDigit() }.take(6) },
                            label = "同步周期（分钟）",
                            placeholder = "60",
                            singleLine = true,
                            enabled = autoSync,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "最小 2 分钟；填得过小会按 2 分钟执行，改动后点「保存配置」生效",
                            fontSize = VeneraTokens.type.badge,
                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // 整机状态三栏：默认全关。这三栏含凭据与可执行脚本，必须显式勾选。
                        Text(
                            text = "整机状态（默认不进包，含凭据/脚本请勿分享备份文件）",
                            fontSize = VeneraTokens.type.badge,
                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        )
                        SettingsToggle(
                            title = "偏好设置",
                            summary = "上传/导出整个主偏好表；导入后需重启应用生效",
                            checked = includePreferences,
                            onCheckedChange = { includePreferences = it },
                        )
                        SettingsToggle(
                            title = "全局 Cookie",
                            summary = "含各站登录态与 Cloudflare 过盾结果，明文进包",
                            checked = includeCookies,
                            onCheckedChange = { includeCookies = it },
                        )
                        SettingsToggle(
                            title = "漫画源脚本",
                            summary = "带走手改过的 .js 与启用/置顶/排序；本机没装的源也能一并装回",
                            checked = includeSourceScripts,
                            onCheckedChange = { includeSourceScripts = it },
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // 保存与测试
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val newCfg = WebDavConfig(
                                        serverUrl = serverUrl.trim(),
                                        username = username.trim(),
                                        password = password.trim(),
                                        remotePath = remotePath.trim(),
                                        autoSync = autoSync,
                                        autoSyncIntervalMinutes = normalizedInterval,
                                        sourceAccountMode = sourceAccountMode.name,
                                        includePreferences = includePreferences,
                                        includeCookies = includeCookies,
                                        includeSourceScripts = includeSourceScripts,
                                    )
                                    syncManager.saveConfig(newCfg)
                                    config = newCfg
                                    if (autoSync) {
                                        WebDavAutoSyncScheduler.enable(context, normalizedInterval)
                                    } else {
                                        WebDavAutoSyncScheduler.disable(context)
                                    }
                                    Toast.makeText(context, "配置已保存", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存配置")
                            }

                            Button(
                                onClick = {
                                    scope.launch {
                                        isOperating = true
                                        val testCfg = WebDavConfig(
                                            serverUrl = serverUrl.trim(),
                                            username = username.trim(),
                                        password = password.trim(),
                                        remotePath = remotePath.trim(),
                                        autoSync = autoSync,
                                        autoSyncIntervalMinutes = normalizedInterval,
                                        sourceAccountMode = sourceAccountMode.name,
                                        includePreferences = includePreferences,
                                        includeCookies = includeCookies,
                                        includeSourceScripts = includeSourceScripts,
                                    )
                                        val res = com.venera.compose.sync.WebDavClient(testCfg).testConnection()
                                        isOperating = false
                                        if (res.isSuccess) {
                                            Toast.makeText(context, "WebDAV 连通成功！", Toast.LENGTH_SHORT).show()
                                            // 顺便拉取云端备份列表
                                            val listRes = syncManager.getRemoteBackups()
                                            if (listRes.isSuccess) {
                                                remoteBackups = listRes.getOrNull() ?: emptyList()
                                            }
                                        } else {
                                            android.util.Log.w("VeneraDebug", "webdav testConnection failed", res.exceptionOrNull())
                                            Toast.makeText(context, "没连上 🥲 检查地址、账号密码和网络，再试一次", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("测试连接", color = MiuixTheme.colorScheme.onSurface)
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // 上传与还原
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isOperating = true
                                        val res = syncManager.uploadToWebDav(sourceAccountMode, extraOptions)
                                        isOperating = false
                                        if (res.isSuccess) {
                                            Toast.makeText(context, res.getOrNull(), Toast.LENGTH_SHORT).show()
                                            val listRes = syncManager.getRemoteBackups()
                                            if (listRes.isSuccess) {
                                                remoteBackups = listRes.getOrNull() ?: emptyList()
                                            }
                                        } else {
                                            android.util.Log.w("VeneraDebug", "webdav upload failed", res.exceptionOrNull())
                                            Toast.makeText(context, "这次没同步上去 🥲 ${res.exceptionOrNull()?.message ?: "检查网络后再试一次"}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.primary),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.CloudUpload, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("立即上传云端", color = Color.White)
                            }

                            Button(
                                onClick = {
                                    scope.launch {
                                        isOperating = true
                                        val res = syncManager.restoreFromWebDav()
                                        isOperating = false
                                        if (res.isSuccess) {
                                            // 与设置页共用同一句结果文案：这里曾硬编码"历史 + 收藏"两项，
                                            // 归档多带一栏就只在一个入口看得见，另一处会一直少说。
                                            Toast.makeText(context, BackupTransfers.describeResult(res.getOrNull()!!), Toast.LENGTH_LONG).show()
                                        } else {
                                            android.util.Log.w("VeneraDebug", "webdav restore failed", res.exceptionOrNull())
                                            Toast.makeText(context, "这次没恢复成 🥲 ${res.exceptionOrNull()?.message ?: "检查网络后再试一次"}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(color = com.venera.compose.ui.tokens.StatusColors.Healthy),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.CloudDownload, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("恢复最新备份", color = Color.White)
                            }
                        }
                    }
                }
            }

            // 2. 本地归档导出与导入
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(com.venera.compose.ui.tokens.VeneraTokens.shape.badge))
                                    .background(com.venera.compose.ui.tokens.SettingsBadgeColors.Library),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.FolderZip, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(text = "本地归档文件 (.venera)", fontSize = 15.sp, fontWeight = com.venera.compose.ui.tokens.VeneraTokens.type.weightSemibold)
                                Text(text = "含阅读历史、漫画收藏与收藏夹、画廊收藏、关注画师、插图收藏的地址、阅读统计、屏蔽规则", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                                Text(text = "无需网络。可导入本应用备份，也可导入官方 Venera / PicaComic 的归档（那两种只带漫画收藏与历史）", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                                Text(text = "可选整机状态：偏好设置 / 全局 Cookie / 源脚本（上方三枚开关，默认关）", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // 与设置页同一档选择。默认不导出：登录凭据进了包，
                        // 这份文件就不再适合随手发给别人。
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "漫画源账号", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.sectionTitle)
                                Text(
                                    text = "登录凭据会以明文写进备份文件，请勿分享给他人；导入时只补齐本机已安装的源",
                                    fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.badge,
                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    sourceAccountMode = when (sourceAccountMode) {
                                        SourceAccountMode.NONE -> SourceAccountMode.ACCOUNT_ONLY
                                        SourceAccountMode.ACCOUNT_ONLY -> SourceAccountMode.ALL
                                        SourceAccountMode.ALL -> SourceAccountMode.NONE
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                            ) {
                                Text(
                                    text = when (sourceAccountMode) {
                                        SourceAccountMode.NONE -> "不导出"
                                        SourceAccountMode.ACCOUNT_ONLY -> "只导登录"
                                        SourceAccountMode.ALL -> "登录+设置"
                                    },
                                    fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isOperating = true
                                        val res = backupManager.exportBackup(
                                            sourceAccountMode = sourceAccountMode,
                                            extras = extraOptions,
                                        )
                                        isOperating = false
                                        if (res.isSuccess) {
                                            val file = res.getOrNull()!!
                                            Toast.makeText(context, "导出成功: ${file.name}", Toast.LENGTH_SHORT).show()
                                            try {
                                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                                val share = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/zip"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(share, "分享/保存备份文件"))
                                            } catch (e: Exception) {
                                                // 不吞：同 LocalComicScreen 那条 —— 落点不在
                                                // file_paths 里时这里必抛却被静默，
                                                // 表现为"导出成功"但分享从未发生。
                                                android.util.Log.w("VeneraDebug", "share backup file failed", e)
                                                Toast.makeText(context, "分享没打开 🥲 文件已经导出，可在「文件」里找到", Toast.LENGTH_LONG).show()
                                            }
                                        } else {
                                            android.util.Log.w("VeneraDebug", "export backup failed", res.exceptionOrNull())
                                            Toast.makeText(context, "导出没成功 🥲 换个位置再试一次", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("导出本地备份")
                            }

                            Button(
                                onClick = {
                                    importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                },
                                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("选取文件导入", color = MiuixTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }

            // 3. 云端历史备份记录 (若已获取)
            if (remoteBackups.isNotEmpty()) {
                item {
                    Text(
                        text = "云端可用备份版本 (${remoteBackups.size})",
                        fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.body,
                        fontWeight = com.venera.compose.ui.tokens.VeneraTokens.type.weightBold,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                }

                items(remoteBackups.sortedByDescending { it.lastModified }) { backup ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = backup.name,
                                    fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.sectionTitle,
                                    fontWeight = com.venera.compose.ui.tokens.VeneraTokens.type.weightMedium,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "时间: ${if (backup.lastModified > 0) dateFormat.format(Date(backup.lastModified)) else "未知"} · 大小: ${backup.size / 1024} KB",
                                    fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.badge,
                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                )
                            }

                            Button(
                                onClick = {
                                    scope.launch {
                                        isOperating = true
                                        val res = syncManager.restoreFromWebDav(backup.name)
                                        isOperating = false
                                        if (res.isSuccess) {
                                            Toast.makeText(context, "成功从 ${backup.name} 恢复数据！" + (res.getOrNull()?.skippedNotice?.let { "。$it" } ?: ""), Toast.LENGTH_LONG).show()
                                        } else {
                                            android.util.Log.w("VeneraDebug", "restore backup file failed", res.exceptionOrNull())
                                            Toast.makeText(context, "这个备份没能还原 🥲 ${res.exceptionOrNull()?.message ?: "确认选的是 Venera 导出的文件"}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.4f))
                            ) {
                                Text("恢复此版本", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.overline, color = MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }

        if (isOperating) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f)),
                contentAlignment = Alignment.Center
            ) {
                Card(modifier = Modifier.padding(24.dp)) {
                    Row(
                        modifier = Modifier.padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(color = MiuixTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Spacer(modifier = Modifier.width(16.dp))
                        Text("正在处理云端/数据操作，请稍候...", fontSize = com.venera.compose.ui.tokens.VeneraTokens.type.body)
                    }
                }
            }
        }
    }
}
