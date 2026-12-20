package com.venera.compose.sync

import android.content.Context
import com.google.gson.Gson
import com.venera.compose.data.platform.PreferenceKeys
import com.venera.compose.data.platform.android.AndroidKeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/** 一笔 WebDAV 传输的方向。 */
enum class SyncDirection {
    UPLOAD,
    DOWNLOAD,
}

/** 一笔 WebDAV 传输的结局。RUNNING 只在传输过程中短暂存在。 */
enum class SyncStatus {
    RUNNING,
    SUCCESS,
    FAILED,
}

/**
 * 一条云同步记录。
 *
 * 只记**传输这一件事**：方向、进度、文件名、总大小、时间。不记归档里有什么
 * （那是 `BackupSummary` 的职责，弹一次 Toast 就够了），也不记服务器地址与账号。
 *
 * 进度按字节算而不是按"阶段"算：上传/下载都可能因为包大、网慢停在中途，
 * 一条只有 0% / 100% 的记录说明不了"是不是卡住了"。
 */
data class SyncRecord(
    val id: String = UUID.randomUUID().toString(),
    val direction: SyncDirection,
    val status: SyncStatus,
    val fileName: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val startTime: Long,
    val endTime: Long? = null,
    val error: String? = null,
) {
    /** 0..100。总大小未知时按 0 处理，不假装已经完成。 */
    val progressPercent: Int
        get() = when {
            status == SyncStatus.SUCCESS -> 100
            totalBytes <= 0L -> 0
            else -> ((transferredBytes * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        }

    val isRunning: Boolean get() = status == SyncStatus.RUNNING
}

/** 记录页的统一排序：以结束时间（进行中则开始时间）倒序，新的一笔在最上面。 */
internal fun List<SyncRecord>.newestFirst(): List<SyncRecord> =
    sortedWith(compareByDescending { it.endTime ?: it.startTime })

/** 文件体积的短写法；不足 1 KB 显示字节数，避免"0 KB"糊弄人。 */
internal fun formatSyncBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.getDefault(), "%.2f MB", bytes / (1024.0 * 1024.0))
}

/**
 * 记录表的 JSON 编解码。
 *
 * 用仓库已有的 gson（与备份成员同一套），不碰 `org.json`：后者在 JVM 单测里是返回默认值的桩，
 * 而"解析没报错但读出 0 条"正是记录页最隐蔽的坏法。
 */
internal object SyncRecordCodec {
    private val gson = Gson()

    /** 落盘用的宽松壳：字段全可空，坏行丢掉而不是把 null 塞进 UI。 */
    private data class StoredRecord(
        val id: String? = null,
        val direction: SyncDirection? = null,
        val status: SyncStatus? = null,
        val fileName: String? = null,
        val totalBytes: Long = 0L,
        val transferredBytes: Long = 0L,
        val startTime: Long = 0L,
        val endTime: Long? = null,
        val error: String? = null,
    )

    fun encode(records: List<SyncRecord>): String = gson.toJson(records)

    fun decode(text: String): List<SyncRecord> {
        if (text.isBlank()) return emptyList()
        return runCatching {
            gson.fromJson(text, Array<StoredRecord>::class.java)
                .orEmpty()
                .asList()
                // 老版本/被手改过的表：缺方向或结局的条目没有展示意义，丢了比显示成"null"强。
                .filter { it.id != null && it.direction != null && it.status != null && it.startTime > 0L }
                .map { row ->
                    SyncRecord(
                        id = row.id!!,
                        direction = row.direction!!,
                        status = row.status!!,
                        fileName = row.fileName?.takeIf { it.isNotBlank() } ?: "未命名备份",
                        totalBytes = row.totalBytes.coerceAtLeast(0L),
                        transferredBytes = row.transferredBytes.coerceAtLeast(0L),
                        startTime = row.startTime,
                        endTime = row.endTime,
                        error = row.error,
                    )
                }
        }.getOrDefault(emptyList())
    }
}

/**
 * 云同步记录的唯一事实源。
 *
 * 落盘在独立的 SharedPreferences 文件里（不与 WebDAV 配置混写）：配置是"几项设置"，
 * 记录是"会一直长的流水"，一次 `putAll` 配置不该把流水带着重写一遍。
 * 内存里始终留一份 StateFlow，传输中每 64 KB 报一次进度，界面即时跟着走。
 */
class WebDavSyncRecordStore private constructor(context: Context) {

    private val prefs = AndroidKeyValueStore(context, PreferenceKeys.PREFS_WEBDAV_SYNC_RECORDS)
    private val lock = Any()
    private val mutableRecords = MutableStateFlow<List<SyncRecord>>(emptyList())
    val records: StateFlow<List<SyncRecord>> = mutableRecords.asStateFlow()

    init {
        mutableRecords.value = SyncRecordCodec.decode(prefs.getString(KEY_RECORDS, "").orEmpty())
    }

    /** 开一笔传输。返回的对象 id 用来后续报进度与收尾。 */
    fun begin(
        direction: SyncDirection,
        fileName: String,
        totalBytes: Long,
    ): SyncRecord {
        val record = SyncRecord(
            direction = direction,
            status = SyncStatus.RUNNING,
            fileName = fileName,
            totalBytes = totalBytes.coerceAtLeast(0L),
            transferredBytes = 0L,
            startTime = System.currentTimeMillis(),
        )
        synchronized(lock) {
            mutableRecords.value = (listOf(record) + mutableRecords.value).take(MAX_RECORDS)
            persistLocked()
        }
        return record
    }

    /** 传输中报进度；总大小一开始拿不到时，首帧带上真实值。 */
    fun updateProgress(
        id: String,
        transferredBytes: Long,
        totalBytes: Long? = null,
    ) {
        mutate(id) { record ->
            record.copy(
                transferredBytes = transferredBytes.coerceAtLeast(0L),
                totalBytes = totalBytes?.takeIf { it > 0L } ?: record.totalBytes,
            )
        }
    }

    /** 收尾：成功补齐字节数，失败留下错误文案（不把失败记录悄悄抹掉）。 */
    fun finish(
        id: String,
        status: SyncStatus,
        transferredBytes: Long? = null,
        error: String? = null,
    ) {
        mutate(id) { record ->
            record.copy(
                status = status,
                transferredBytes = transferredBytes?.coerceAtLeast(0L) ?: record.transferredBytes,
                endTime = System.currentTimeMillis(),
                error = error?.takeIf { it.isNotBlank() },
            )
        }
    }

    /** 界面上的「清空记录」：只清流水，不碰 WebDAV 配置和任何备份数据。 */
    fun clear() {
        synchronized(lock) {
            mutableRecords.value = emptyList()
            persistLocked()
        }
    }

    private fun mutate(id: String, transform: (SyncRecord) -> SyncRecord) {
        synchronized(lock) {
            val current = mutableRecords.value
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return
            mutableRecords.value = current.toMutableList().also { it[index] = transform(it[index]) }
            persistLocked()
        }
    }

    private fun persistLocked() {
        prefs.put(KEY_RECORDS, SyncRecordCodec.encode(mutableRecords.value))
    }

    companion object {
        private const val KEY_RECORDS = "records"
        private const val MAX_RECORDS = 200

        @Volatile
        private var INSTANCE: WebDavSyncRecordStore? = null

        fun getInstance(context: Context): WebDavSyncRecordStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: WebDavSyncRecordStore(context.applicationContext).also { INSTANCE = it }
            }
    }
}
