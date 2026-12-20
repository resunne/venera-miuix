package com.venera.compose.sync

import android.content.Context
import android.util.Log
import com.venera.compose.data.platform.PreferenceKeys
import com.venera.compose.data.platform.android.AndroidKeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * WebDAV 同步协调管理器
 *
 * 核心特性：
 * 1. 自动打包本地备份并同步至云端
 * 2. 命名规范: `epochDay-timestamp.venera`
 * 3. 云端自动滚动淘汰（仅保留最近 10 份，避免占满网盘空间）
 * 4. 从云端拉取指定备份并即刻无损还原
 */
class WebDavSyncManager private constructor(private val context: Context) {

    private val tag = "WebDavSyncManager"
    private val backupManager = BackupManager.getInstance(context)
    private val prefs = AndroidKeyValueStore(context, PreferenceKeys.PREFS_WEBDAV)

    /** 传输流水：配置与记录分文件，界面直接订阅它显示进度。 */
    val recordStore: WebDavSyncRecordStore = WebDavSyncRecordStore.getInstance(context)

    fun getConfig(): WebDavConfig {
        return WebDavConfig(
            serverUrl = prefs.getString("server_url", "") ?: "",
            username = prefs.getString("username", "") ?: "",
            password = prefs.getString("password", "") ?: "",
            remotePath = prefs.getString("remote_path", "/Venera/") ?: "/Venera/",
            autoSync = prefs.getBoolean("auto_sync", false),
            autoSyncIntervalMinutes = prefs.getLong("auto_sync_interval_minutes", 60L),
            sourceAccountMode = prefs.getString("source_account_mode", SourceAccountMode.NONE.name)
                ?: SourceAccountMode.NONE.name,
            includePreferences = prefs.getBoolean("include_preferences", false),
            includeCookies = prefs.getBoolean("include_cookies", false),
            includeSourceScripts = prefs.getBoolean("include_source_scripts", false),
        )
    }

    fun saveConfig(config: WebDavConfig) {
        // 一次写全套：配置项之间要配套，逐条写会让半套配置有机会被读到
        prefs.putAll(
            mapOf(
                "server_url" to config.serverUrl,
                "username" to config.username,
                "password" to config.password,
                "remote_path" to config.remotePath,
                "auto_sync" to config.autoSync,
                "auto_sync_interval_minutes" to config.autoSyncIntervalMinutes,
                "source_account_mode" to config.sourceAccountMode,
                "include_preferences" to config.includePreferences,
                "include_cookies" to config.includeCookies,
                "include_source_scripts" to config.includeSourceScripts,
            ),
        )
    }

    /**
     * 上传当前数据到 WebDAV 云端。
     *
     * **上传前先比版本**（用户口径）：先看云端最新一份与本地同步项是否相同、谁更新；
     * 云端比本地新（或两边都变了 / 还没有比较基线）就**先恢复云端最新一份再上传**，
     * 否则直接上传。比较与恢复都在 [uploadToWebDav] 里，周期同步与两个手动上传入口共用。
     *
     * @param sourceAccountMode 漫画源账号那一栏打包程度，默认不导出
     *   （云端那份归档同样是一份会被下载到别处、被别的东西读到的文件）。
     */
    suspend fun uploadToWebDav(
        sourceAccountMode: SourceAccountMode = SourceAccountMode.NONE,
        extras: BackupExtraOptions? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val config = getConfig()
        // 不传就沿用已保存的开关；界面上改了但没点「保存配置」的，由调用方显式传入。
        val extraOptions = extras ?: BackupExtraOptions(
            includePreferences = config.includePreferences,
            includeCookies = config.includeCookies,
            includeSourceScripts = config.includeSourceScripts,
        )
        if (config.serverUrl.isBlank()) {
            return@withContext Result.failure(Exception("请先在设置中配置 WebDAV 服务器地址"))
        }

        val client = WebDavClient(config)
        val connRes = client.testConnection()
        if (connRes.isFailure) {
            return@withContext Result.failure(Exception("WebDAV 连接失败: ${connRes.exceptionOrNull()?.message}"))
        }

        // 0. 上传前比版本：云端最新一份比本地新就先恢复，恢复走合并语义（只增不删）。
        val relation = compareWithCloud(client, config, sourceAccountMode, extraOptions)
        val pulledFromCloud = when (relation) {
            CloudVersionRelation.CLOUD_NEWER -> {
                val restore = restoreFromWebDav()
                if (restore.isFailure) {
                    val error = restore.exceptionOrNull()
                    return@withContext Result.failure(
                        Exception("云端版本比本地新，先恢复时失败：${error?.message ?: "未知错误"}")
                    )
                }
                true
            }
            else -> false
        }

        // 1. 本地生成备份
        val backupRes = backupManager.exportBackup(
            sourceAccountMode = sourceAccountMode,
            extras = extraOptions,
        )
        if (backupRes.isFailure) {
            return@withContext Result.failure(backupRes.exceptionOrNull() ?: Exception("生成备份失败"))
        }
        val file = backupRes.getOrNull()!!

        // 2. 规范命名与上传: epochDay_timestamp.venera
        val epochDay = System.currentTimeMillis() / 86400000L
        val fileName = "${epochDay}_${System.currentTimeMillis()}.venera"
        val record = recordStore.begin(SyncDirection.UPLOAD, fileName, file.length())
        val uploadRes = client.uploadFile(fileName, file) { transferred, total ->
            recordStore.updateProgress(record.id, transferred, total)
        }
        if (uploadRes.isFailure) {
            val error = uploadRes.exceptionOrNull()
            recordStore.finish(record.id, SyncStatus.FAILED, error = error?.message ?: "上传云端失败")
            return@withContext Result.failure(error ?: Exception("上传云端失败"))
        }
        recordStore.finish(record.id, SyncStatus.SUCCESS, transferredBytes = file.length())

        // 3. 清理云端超过 10 份的旧备份
        try {
            val listRes = client.listBackups()
            if (listRes.isSuccess) {
                val backups = listRes.getOrNull() ?: emptyList()
                if (backups.size > 10) {
                    val sorted = backups.sortedBy { it.lastModified }
                    val toDelete = sorted.take(backups.size - 10)
                    for (delItem in toDelete) {
                        client.deleteFile(delItem.name)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(tag, "Clean old backups failed", e)
        }

        prefs.put("last_sync_time", System.currentTimeMillis())
        rememberUploadBaseline(sourceAccountMode, extraOptions)
        Result.success(
            if (pulledFromCloud) {
                "云端有更新，已先恢复再上传: $fileName"
            } else {
                "备份已成功同步至云端: $fileName"
            }
        )
    }

    /**
     * 上传前比版本：云端最新一份归档的指纹 vs 本地同步项指纹。
     *
     * 拿到云端列表失败、或云端最新一份读不开 ⇒ 返回 [CloudVersionRelation.NO_CLOUD]，
     * 按"没有可比对象"直接上传。云端最新一份下载到私有缓存算完指纹即删，不记下载流水。
     */
    private suspend fun compareWithCloud(
        client: WebDavClient,
        config: WebDavConfig,
        sourceAccountMode: SourceAccountMode,
        extras: BackupExtraOptions,
    ): CloudVersionRelation {
        val local = backupManager.computeSyncFingerprint(sourceAccountMode, extras)
            .onFailure { Log.w(tag, "计算本地指纹失败，上传前不比较版本", it) }
            .getOrNull()
        val latest = client.listBackups().getOrNull().orEmpty().maxByOrNull { it.lastModified }
            ?: return CloudVersionRelation.NO_CLOUD
        val probe = File(context.cacheDir, "webdav_probe_${latest.name}")
        val cloud = try {
            client.downloadFile(latest.name, probe).getOrNull()?.let { SyncChangeDetector.fingerprintOfArchive(it) }
        } finally {
            probe.delete()
        } ?: return CloudVersionRelation.NO_CLOUD

        val scope = SyncChangeDetector.scopeOf(config.serverUrl, config.remotePath, sourceAccountMode, extras)
        val savedFingerprint = prefs.getString(KEY_LAST_SYNC_FINGERPRINT, "").orEmpty()
        val savedScope = prefs.getString(KEY_LAST_SYNC_SCOPE, "").orEmpty()
        return CloudVersionPolicy.relate(
            localFingerprint = local,
            cloudFingerprint = cloud,
            baselineFingerprint = savedFingerprint,
            baselineScopeMatches = savedScope == scope,
        ).also { Log.i(tag, "上传前版本比较：local=${local?.take(8)} cloud=${cloud.take(8)} → $it") }
    }

    /**
     * 成功上传后记下基线，供周期同步/下次上传比较：内容取"本次上传的本地状态"，
     * 而不是上传前可能已经过期的值（上传前若先恢复过，基线应反映恢复后的结果）。
     */
    private suspend fun rememberUploadBaseline(
        sourceAccountMode: SourceAccountMode,
        extras: BackupExtraOptions,
    ) {
        val config = getConfig()
        val scope = SyncChangeDetector.scopeOf(config.serverUrl, config.remotePath, sourceAccountMode, extras)
        val after = backupManager.computeSyncFingerprint(sourceAccountMode, extras).getOrNull() ?: return
        prefs.putAll(
            mapOf(
                KEY_LAST_SYNC_FINGERPRINT to after,
                KEY_LAST_SYNC_SCOPE to scope,
            ),
        )
    }

    /**
     * 从 WebDAV 下载并还原最新备份
     */
    suspend fun restoreFromWebDav(remoteFileName: String? = null): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val config = getConfig()
        if (config.serverUrl.isBlank()) {
            return@withContext Result.failure(Exception("请先配置 WebDAV 服务器"))
        }

        val client = WebDavClient(config)
        // 先列一次：既用来挑最新的一份，也顺便拿到总大小（下载记录要显示"共多大"）。
        // 指定文件名时列表失败也不拦下载 —— 那条路本来就不依赖列表。
        val backups = client.listBackups().getOrNull().orEmpty()
        val targetName = if (remoteFileName.isNullOrBlank()) {
            backups.maxByOrNull { it.lastModified }?.name
                ?: return@withContext Result.failure(Exception("云端未找到任何有效的备份文件"))
        } else {
            remoteFileName
        }
        val totalBytes = backups.firstOrNull { it.name == targetName }?.size ?: 0L

        val localDest = File(context.cacheDir, "webdav_download_$targetName")
        val record = recordStore.begin(SyncDirection.DOWNLOAD, targetName, totalBytes)
        val dlRes = client.downloadFile(targetName, localDest) { transferred, total ->
            recordStore.updateProgress(record.id, transferred, total)
        }
        if (dlRes.isFailure) {
            val error = dlRes.exceptionOrNull()
            recordStore.finish(record.id, SyncStatus.FAILED, error = error?.message ?: "下载备份失败")
            return@withContext Result.failure(error ?: Exception("下载备份失败"))
        }

        val restoreRes = backupManager.importBackup(localDest)
        val downloadedBytes = localDest.length().takeIf { it > 0L } ?: totalBytes
        localDest.delete()
        // 记录说的是"这次恢复成没成"，导入失败也算这次下载白做了，不能报成功。
        if (restoreRes.isFailure) {
            val error = restoreRes.exceptionOrNull()
            recordStore.finish(record.id, SyncStatus.FAILED, error = error?.message ?: "恢复备份失败")
        } else {
            recordStore.finish(
                record.id,
                SyncStatus.SUCCESS,
                transferredBytes = downloadedBytes,
            )
        }
        restoreRes
    }

    /**
     * 周期任务入口：**先检查本机同步项有没有变动；有变动才上传，无变动直接跳过**。
     *
     * 判据是 [BackupManager.computeSyncFingerprint] 与上一轮成功同步/上传后记下的指纹是否一致：
     * - 一致（且服务器/目录/账号档/三栏开关都没变）⇒ 本周期直接跳过，不打包、不联网、不写流水；
     * - 不一致 ⇒ 交给 [uploadToWebDav]：上传前先比云端最新一份与本地，云端更新则先恢复再上传；
     * - 指纹算不出来 ⇒ **照旧同步**，不能把"算不出"当成"没变动"。
     *
     * 恢复走 [BackupManager.importBackup] 的合并语义，不是"云端为准覆盖本机"；
     * 上传失败不会留下半截状态，基线只在成功上传后记。
     */
    suspend fun syncNow(): Result<String> {
        val config = getConfig()
        if (!config.autoSync) return Result.failure(Exception("自动同步未开启"))
        val mode = runCatching { SourceAccountMode.valueOf(config.sourceAccountMode) }
            .getOrDefault(SourceAccountMode.NONE)
        val extras = BackupExtraOptions(
            includePreferences = config.includePreferences,
            includeCookies = config.includeCookies,
            includeSourceScripts = config.includeSourceScripts,
        )
        val scope = SyncChangeDetector.scopeOf(
            serverUrl = config.serverUrl,
            remotePath = config.remotePath,
            sourceAccountMode = mode,
            extras = extras,
        )
        val before = backupManager.computeSyncFingerprint(mode, extras)
            .onFailure { Log.w(tag, "计算同步指纹失败，本周期照常同步", it) }
            .getOrNull()
        val savedFingerprint = prefs.getString(KEY_LAST_SYNC_FINGERPRINT, "").orEmpty()
        val savedScope = prefs.getString(KEY_LAST_SYNC_SCOPE, "").orEmpty()
        if (before != null && before == savedFingerprint && scope == savedScope) {
            Log.i(tag, "同步项无变动，跳过本周期")
            return Result.success(SYNC_SKIPPED_NO_CHANGE)
        }

        // uploadToWebDav 自带「上传前比版本：云端更新则先恢复再上传」与成功后的基线记录。
        return uploadToWebDav(mode, extras)
    }

    /**
     * 获取远程所有备份列表
     */
    suspend fun getRemoteBackups(): Result<List<WebDavFileItem>> = withContext(Dispatchers.IO) {
        val config = getConfig()
        if (config.serverUrl.isBlank()) return@withContext Result.failure(Exception("未配置 WebDAV"))
        val client = WebDavClient(config)
        client.listBackups()
    }

    companion object {
        /** 上一次成功同步后记下的同步项指纹与配置口径；只用于周期同步的"有没有变动"判断。 */
        private const val KEY_LAST_SYNC_FINGERPRINT = "last_sync_fingerprint"
        private const val KEY_LAST_SYNC_SCOPE = "last_sync_scope"

        /** [syncNow] 在同步项无变动时返回的固定文案；调用方据此区分"跳过"与"真的同步了"。 */
        const val SYNC_SKIPPED_NO_CHANGE = "同步项无变动，已跳过"

        @Volatile
        private var INSTANCE: WebDavSyncManager? = null

        fun getInstance(context: Context): WebDavSyncManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: WebDavSyncManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
