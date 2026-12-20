package com.venera.compose.sync

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.venera.compose.gallery.data.GalleryFavoritesStore
import com.venera.compose.gallery.data.getInstance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

/**
 * 备份包与用户所选位置之间的搬运。
 *
 * 走 ContentResolver 流，因此导出/导入**不需要任何存储权限**：系统「保存为」面板与
 * 文件选择器给的是 uri，位置与文件名由用户当场决定。ZipFile 只能读真实文件，
 * 所以两端都先落一份到私有缓存再解包/打包，用完即删。
 *
 * 导入一侧要认**三种**归档，它们的扩展名彼此重叠而内容物毫无关系，详见 [importArchive]。
 */
object BackupTransfers {

    private val timestampFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    /** 导出面板里的默认文件名（用户可改）。扩展名与 BackupManager 产物保持一致。 */
    fun suggestedFileName(): String = "venera_backup_${timestampFormat.format(Date())}.venera"

    /** 画廊收藏单类别导出的默认文件名。写出去的就是归档里 `gallery_favorites.json` 那一栏的原样 JSON。 */
    fun suggestedGalleryFavoritesFileName(): String =
        "gallery_favorites_${timestampFormat.format(Date())}.json"

    /**
     * 把画廊收藏**单独**导出到用户选中的位置。
     *
     * 格式与全量归档里的 `gallery_favorites.json` 逐字一致（`GalleryBackupRows.encodeFavorites`），
     * 所以从这条路上导出的文件与全量备份里那一栏可以互相倒腾，不需要再转一层格式。
     * 走 ContentResolver 的输出流，不需要任何存储权限。
     *
     * @return 写出去的条数（空收藏也会写出 `[]`，如实报 0）。
     */
    suspend fun exportGalleryFavoritesTo(context: Context, dest: Uri): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val items = GalleryFavoritesStore.getInstance(context).favorites.value
                val raw = GalleryBackupRows.encodeFavorites(items)
                context.contentResolver.openOutputStream(dest).use { out ->
                    requireNotNull(out) { "所选位置不可写" }
                    out.write(raw.toByteArray(Charsets.UTF_8))
                }
                items.size
            }
        }

    /** 单类别导入的结果：真正新增的条数，以及被跳过的条数（重复或无效）。 */
    data class GalleryFavoritesImportResult(val added: Int, val skipped: Int)

    /**
     * 从本地 JSON 导入画廊收藏：**与本机合并、按 uid 去重**，不覆盖。
     *
     * 去重交给 [GalleryFavoritesStore.restore]：本机已有的那一条连 `saved_at` 都不动，
     * 文件内部同 uid 的重复行也只留一条；站点键认不出 / id 为 0 的行在解码时就摘掉了。
     * 这里只负责把字节读进来、解成行，不代它判"哪条算新收藏"。
     */
    suspend fun importGalleryFavoritesFrom(
        context: Context,
        src: Uri,
    ): Result<GalleryFavoritesImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.contentResolver.openInputStream(src).use { input ->
                requireNotNull(input) { "读不到所选文件" }
                input.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            val incoming = GalleryBackupRows.decodeFavorites(raw)
            val added = GalleryFavoritesStore.getInstance(context).restore(incoming)
            GalleryFavoritesImportResult(added = added, skipped = incoming.size - added)
        }
    }

    /** 备份包含九类成员（历史 / 漫画收藏与收藏夹 / 阅读统计 / 屏蔽规则 / 插图收藏 / 画廊关注与收藏 / 元信息），见 [BackupManager] 的表。 */
    suspend fun exportBackupTo(
        context: Context,
        dest: Uri,
        sourceAccountMode: SourceAccountMode = SourceAccountMode.NONE,
        extras: BackupExtraOptions = BackupExtraOptions(),
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val packed = BackupManager.getInstance(context).exportBackup(
                sourceAccountMode = sourceAccountMode,
                extras = extras,
            ).getOrThrow()
            try {
                context.contentResolver.openOutputStream(dest).use { out ->
                    requireNotNull(out) { "所选位置不可写" }
                    packed.inputStream().use { it.copyTo(out) }
                }
                displayName(context, dest)
            } finally {
                packed.delete()
            }
        }
    }

    /**
     * 选取一个备份文件导入。
     *
     * 三种归档都从这里进（本仓 `.venera` / 官方 Venera `.venera` / PicaComic `.picadata`），
     * 靠**内容**分派 —— 本仓与官方 Venera 的扩展名**完全一样**，看后缀必然认错。
     */
    suspend fun importBackupFrom(context: Context, src: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val temp = File(context.cacheDir, "import_archive_${System.currentTimeMillis()}")
            try {
                context.contentResolver.openInputStream(src).use { input ->
                    requireNotNull(input) { "读不到所选文件" }
                    temp.outputStream().use { input.copyTo(it) }
                }
                importArchive(context, temp)
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * 识别归档来源并分派给对应的导入器。
     *
     * 判据只看 ZIP 里有什么，不看扩展名：
     * - 有 `meta.json` ⇒（本应用）`BackupManager` 的 JSON 备份；
     * - 有 `local_favorite.db` / `history.db` ⇒ 官方 Venera 或 PicaComic 的 SQLite 归档；
     * - 都没有 ⇒ 不是备份文件，**在动库之前**就报错。
     */
    private suspend fun importArchive(context: Context, archive: File): BackupSummary {
        val entries = runCatching { entryNames(archive) }.getOrElse {
            throw IllegalArgumentException("这个文件不是压缩包：${it.message}")
        }
        return when {
            entries.contains("meta.json") ->
                BackupManager.getInstance(context).importBackup(archive).getOrThrow()

            entries.any { ForeignArchiveImport.isForeignArchiveEntry(it) } ->
                ForeignArchiveImport.getInstance(context).importArchive(archive).getOrThrow().toSummary()

            else -> throw IllegalArgumentException(
                "不认识这个文件：既不是本应用的备份，也不是 Venera / PicaComic 的归档"
            )
        }
    }

    private fun entryNames(file: File): List<String> = ZipFile(file).use { zip ->
        buildList {
            val entries = zip.entries()
            while (entries.hasMoreElements()) add(entries.nextElement().name)
        }
    }

    /**
     * 导入结果的统一文案。
     *
     * 设置页与云同步页是两个入口，但用户看到的应当是同一件事 —— 各写一套迟早会分叉，
     * 尤其是"跳过了几条"这种必须说出口的信息。零值不占版面（"统计 0 条"没有意义）。
     */
    fun describeResult(summary: BackupSummary): String {
        val head = if (summary.origin == BackupOrigin.LOCAL) "恢复完成" else "已从 ${summary.origin} 导入"
        val parts = buildList {
            add("历史 ${summary.historyCount} 条")
            add("收藏 ${summary.favoriteCount} 部")
            if (summary.folderCount > 0) add("收藏夹 ${summary.folderCount} 个")
            if (summary.imageFavoriteCount > 0) add("插图收藏 ${summary.imageFavoriteCount} 张（图不带，按地址重新加载）")
            if (summary.galleryFavoriteCount > 0) add("画廊收藏 ${summary.galleryFavoriteCount} 条")
            if (summary.galleryFollowCount > 0) add("关注画师 ${summary.galleryFollowCount} 位")
            if (summary.sourceAccountCount > 0) add("漫画源账号 ${summary.sourceAccountCount} 个（本机已装该源才恢复）")
            if (summary.statsCount > 0) add("统计 ${summary.statsCount} 条")
            if (summary.guardRulesCount > 0) add("屏蔽规则 ${summary.guardRulesCount} 条")
            if (summary.sourceScriptCount > 0) add("源脚本 ${summary.sourceScriptCount} 份")
            if (summary.cookieHostCount > 0) add("全局 Cookie ${summary.cookieHostCount} 个域名桶")
            if (summary.preferenceCount > 0) add("偏好设置 ${summary.preferenceCount} 项（重启后生效）")
        }
        return "$head：${parts.joinToString("，")}" + (summary.skippedNotice?.let { "。$it" } ?: "")
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.lastPathSegment ?: "所选文件"
}
