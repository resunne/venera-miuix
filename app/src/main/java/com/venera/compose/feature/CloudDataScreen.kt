package com.venera.compose.feature

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.venera.compose.components.venera.VeneraIconButton
import com.venera.compose.components.venera.VeneraTopAppBar
import com.venera.compose.sync.BackupTransfers
import com.venera.compose.sync.WebDavFileItem
import com.venera.compose.sync.WebDavSyncManager
import com.venera.compose.sync.formatSyncBytes
import com.venera.compose.ui.tokens.LocalBottomBarClearance
import com.venera.compose.ui.tokens.VeneraTokens
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 云数据：网盘备份目录里的**全部**文件，按时间倒序。
 *
 * 与「云同步记录」是两本账：那边记本机发起过的传输（含进度与结果），
 * 这边是云端此刻真实存在的版本列表（可能在别的设备上传的）。
 * 所以两边条数对不上不是 bug —— 各自说各自的事。
 */
@Composable
fun CloudDataScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncManager = remember(context) { WebDavSyncManager.getInstance(context) }

    var backups by remember { mutableStateOf<List<WebDavFileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var restoring by remember { mutableStateOf<String?>(null) }
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    fun refresh() {
        scope.launch {
            loading = true
            val result = syncManager.getRemoteBackups()
            loading = false
            result.onSuccess { backups = it }
                .onFailure { e ->
                    android.util.Log.w("VeneraDebug", "cloud data list failed", e)
                    Toast.makeText(context, "没读到云端列表 🥲 ${e.message ?: "检查连接"}", Toast.LENGTH_LONG).show()
                }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Column(modifier = Modifier.fillMaxSize()) {
        VeneraTopAppBar(
            title = "云数据",
            navigationIcon = {
                VeneraIconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            },
            actions = {
                TextButton(onClick = ::refresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("刷新", color = MiuixTheme.colorScheme.onSurface)
                }
            },
        )

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                loading -> Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = MiuixTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "正在读取云端备份…",
                        fontSize = VeneraTokens.type.badge,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    )
                }

                backups.isEmpty() -> Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "云端还没有备份",
                        fontSize = VeneraTokens.type.sectionTitle,
                        fontWeight = VeneraTokens.type.weightSemibold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "回上一页点「上传」，第一份备份就会出现在这里",
                        fontSize = VeneraTokens.type.badge,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 14.dp,
                        top = 8.dp,
                        end = 14.dp,
                        bottom = 8.dp + LocalBottomBarClearance.current,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(backups.sortedByDescending { it.lastModified }, key = { it.name }) { backup ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = backup.name,
                                        fontSize = VeneraTokens.type.body,
                                        fontWeight = VeneraTokens.type.weightMedium,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${if (backup.lastModified > 0) dateFormat.format(Date(backup.lastModified)) else "时间未知"} · ${formatSyncBytes(backup.size)}",
                                        fontSize = VeneraTokens.type.badge,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        scope.launch {
                                            restoring = backup.name
                                            val result = syncManager.restoreFromWebDav(backup.name)
                                            restoring = null
                                            result.onSuccess { sum ->
                                                Toast.makeText(
                                                    context,
                                                    "已恢复 ${backup.name}。" + (sum.skippedNotice ?: BackupTransfers.describeResult(sum)),
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }.onFailure { e ->
                                                android.util.Log.w("VeneraDebug", "cloud data restore failed", e)
                                                Toast.makeText(context, "这个备份没能还原 🥲 ${e.message ?: ""}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.primary),
                                ) {
                                    Text(
                                        text = if (restoring == backup.name) "恢复中" else "恢复",
                                        fontSize = VeneraTokens.type.badge,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (restoring != null && !loading) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = MiuixTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "正在恢复 ${restoring}…",
                        fontSize = VeneraTokens.type.badge,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    )
                }
            }
        }
    }
}
