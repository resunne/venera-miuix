package com.venera.compose.sync

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 周期同步的"变没变动"判据。
 *
 * 指纹只算**真正会被上传的那些 member**（`BackupManager.collectSyncMembers` 的产物），
 * 刻意不含 `meta.json`：那里面有导出时间戳，每次导出都不一样，
 * 把它算进来就等于"永远有变动"，这个检查就白做了。
 */
object SyncChangeDetector {

    /**
     * member 名 + 正文一起算，避免"两栏内容恰好拼起来一样"撞出同一个指纹。
     * 用 SHA-256 而不是 hashCode：后者 32 位，撞上就会漏掉一次该做的同步。
     */
    fun fingerprint(members: List<Pair<String, String>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        members.forEach { (name, json) ->
            digest.update(name.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(json.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 读一份 `.venera` 归档里"同步项"的指纹，口径与 [fingerprint] 完全一致：
     * 只算 `.json` member（跳过含导出时间戳的 `meta.json`），顺序取归档里的写入顺序
     * （[BackupManager.collectSyncMembers] 的写入顺序）。读不开或没有可比较的 member ⇒ null。
     */
    fun fingerprintOfArchive(archiveFile: File): String? = runCatching {
        ZipFile(archiveFile).use { zip ->
            val members = mutableListOf<Pair<String, String>>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                if (entry.name == META_JSON || !entry.name.endsWith(".json")) continue
                val text = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                members += entry.name to text
            }
            if (members.isEmpty()) null else fingerprint(members)
        }
    }.getOrNull()

    private const val META_JSON = "meta.json"

    /**
     * 这次同步"对的是哪一套配置"。
     *
     * 服务器、目录、账号档或整机状态三栏开关一变，上一轮留下的指纹就不再可比 ——
     * 即便本机内容正好一样，也该完整同步一遍（例如换了网盘，云端还是空的，
     * 只因为"本机没变"就跳过，新网盘永远等不到第一份备份）。
     */
    fun scopeOf(
        serverUrl: String,
        remotePath: String,
        sourceAccountMode: SourceAccountMode,
        extras: BackupExtraOptions,
    ): String = listOf(
        serverUrl.trim(),
        remotePath.trim(),
        sourceAccountMode.name,
        extras.includePreferences.toString(),
        extras.includeCookies.toString(),
        extras.includeSourceScripts.toString(),
    ).joinToString("\u0000")
}
