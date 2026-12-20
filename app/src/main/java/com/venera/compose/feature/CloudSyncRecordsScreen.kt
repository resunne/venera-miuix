package com.venera.compose.feature

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.venera.compose.components.venera.VeneraIconButton
import com.venera.compose.components.venera.VeneraTopAppBar
import com.venera.compose.sync.BackupTransfers
import com.venera.compose.sync.SyncDirection
import com.venera.compose.sync.SyncRecord
import com.venera.compose.sync.SyncStatus
import com.venera.compose.sync.WebDavSyncManager
import com.venera.compose.sync.formatSyncBytes
import com.venera.compose.sync.newestFirst
import com.venera.compose.ui.tokens.LocalBottomBarClearance
import com.venera.compose.ui.tokens.StatusColors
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
 * 云同步记录主 Tab。
 *
 * 只回答一件事：**传了什么、传到哪一步、多大、什么时候**。归档里有什么由恢复 Toast 说，
 * 这里不重复；服务器地址和账号更不该出现在能随手截图的列表里。
 *
 * 记录由 [WebDavSyncManager.recordStore] 在上传/下载全过程实时写入，
 * 手动操作、周期自动同步、云数据页的"恢复此版本"都会进来，没有第二条账。
 */
@Composable
fun CloudSyncRecordsScreen(
    onOpenConfig: () -> Unit,
    onOpenCloudData: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncManager = remember(context) { WebDavSyncManager.getInstance(context) }
    val records by syncManager.recordStore.records.collectAsState()
    val orderedRecords = records.newestFirst()
    val listState = rememberLazyListState()
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    var isBusy by remember { mutableStateOf(false) }

    // 新的一笔出现时滚回顶端：记录是按时间倒序插到最前面的，LazyColumn 默认保持当前
    // 滚动位置，于是周期自动同步/上传/恢复产生的新记录落在屏幕上方，用户根本看不见。
    // 键只取"最上面那条的 id"：同一条的进度刷新不换键，不会把用户来回拽。
    LaunchedEffect(orderedRecords.firstOrNull()?.id) {
        if (orderedRecords.isNotEmpty()) listState.animateScrollToItem(0)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        VeneraTopAppBar(
            title = "云同步记录",
            actions = {
                VeneraIconButton(onClick = onOpenConfig) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "WebDAV 设置",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
                if (records.isNotEmpty()) {
                    TextButton(onClick = { syncManager.recordStore.clear() }) {
                        Text("清空", color = MiuixTheme.colorScheme.onSurface)
                    }
                }
            },
        )

        Box(modifier = Modifier.weight(1f)) {
            if (records.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudSync,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "还没有云同步记录",
                        fontSize = VeneraTokens.type.sectionTitle,
                        fontWeight = VeneraTokens.type.weightSemibold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "上传或恢复一次后，方向、进度、文件名、大小和发生时间都会记在这里",
                        fontSize = VeneraTokens.type.badge,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 14.dp,
                        vertical = 8.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(orderedRecords, key = { it.id }) { record ->
                        SyncRecordCard(record = record, dateFormat = dateFormat)
                    }
                }
            }

            if (isBusy) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = MiuixTheme.colorScheme.primary)
                }
            }
        }

        // 三枚动作并排钉在底部：底栏是 overlay，这里显式让出它的高度。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .padding(bottom = LocalBottomBarClearance.current),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    scope.launch {
                        isBusy = true
                        val result = syncManager.uploadToWebDav()
                        isBusy = false
                        result.onSuccess { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }.onFailure { e ->
                            android.util.Log.w("VeneraDebug", "cloud records upload failed", e)
                            Toast.makeText(context, "这次没同步上去 🥲 ${e.message ?: "检查网络后再试"}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.primary),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudUpload,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("上传", color = Color.White, fontSize = VeneraTokens.type.badge)
            }

            Button(
                onClick = {
                    scope.launch {
                        isBusy = true
                        val result = syncManager.restoreFromWebDav()
                        isBusy = false
                        result.onSuccess { sum ->
                            Toast.makeText(
                                context,
                                "恢复完成。" + (sum.skippedNotice ?: BackupTransfers.describeResult(sum)),
                                Toast.LENGTH_LONG,
                            ).show()
                        }.onFailure { e ->
                            android.util.Log.w("VeneraDebug", "cloud records restore failed", e)
                            Toast.makeText(context, "这次没恢复成 🥲 ${e.message ?: "检查网络后再试"}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(color = StatusColors.Healthy),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudDownload,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("恢复", color = Color.White, fontSize = VeneraTokens.type.badge)
            }

            Button(
                onClick = onOpenCloudData,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(
                    color = MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                ),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudSync,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("云数据", color = MiuixTheme.colorScheme.onSurface, fontSize = VeneraTokens.type.badge)
            }
        }
    }
}

/** 单条记录：方向徽标 + 时间 + 文件名 + 进度条 + 已传/总大小 + 失败原因。 */
@Composable
private fun SyncRecordCard(
    record: SyncRecord,
    dateFormat: SimpleDateFormat,
) {
    val isUpload = record.direction == SyncDirection.UPLOAD
    val directionColor = if (isUpload) MiuixTheme.colorScheme.primary else StatusColors.Healthy
    val statusColor = when (record.status) {
        SyncStatus.SUCCESS -> StatusColors.Healthy
        SyncStatus.FAILED -> StatusColors.Failing
        SyncStatus.RUNNING -> MiuixTheme.colorScheme.primary
    }
    val statusText = when (record.status) {
        SyncStatus.SUCCESS -> "成功"
        SyncStatus.FAILED -> "失败"
        SyncStatus.RUNNING -> "进行中"
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(directionColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isUpload) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                        contentDescription = null,
                        tint = directionColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isUpload) "上传" else "下载",
                        fontSize = VeneraTokens.type.sectionTitle,
                        fontWeight = VeneraTokens.type.weightSemibold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = dateFormat.format(Date(record.endTime ?: record.startTime)),
                        fontSize = VeneraTokens.type.badge,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    )
                }
                Text(
                    text = statusText,
                    fontSize = VeneraTokens.type.badge,
                    fontWeight = VeneraTokens.type.weightMedium,
                    color = statusColor,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = record.fileName,
                fontSize = VeneraTokens.type.body,
                fontWeight = VeneraTokens.type.weightMedium,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(
                    progress = { record.progressPercent / 100f },
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(VeneraTokens.shape.extraSmall)),
                    color = statusColor,
                    trackColor = MiuixTheme.colorScheme.surfaceVariant,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${record.progressPercent}%",
                    fontSize = VeneraTokens.type.badge,
                    fontWeight = VeneraTokens.type.weightMedium,
                    color = statusColor,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "已传 ${formatSyncBytes(record.transferredBytes)}",
                    fontSize = VeneraTokens.type.badge,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                )
                Text(
                    text = "总大小 ${formatSyncBytes(record.totalBytes)}",
                    fontSize = VeneraTokens.type.badge,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                )
            }

            if (record.status == SyncStatus.FAILED && !record.error.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = record.error,
                    fontSize = VeneraTokens.type.badge,
                    color = StatusColors.Failing,
                )
            }
        }
    }
}
