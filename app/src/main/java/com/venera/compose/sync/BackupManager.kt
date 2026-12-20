package com.venera.compose.sync

import android.content.Context
import android.util.Log
import com.google.gson.JsonArray
import com.venera.compose.data.db.CoreTableBackup
import com.venera.compose.data.db.DatabasePorts
import com.venera.compose.data.db.LocalFavoritesManager
import com.venera.compose.data.db.asMap
import com.venera.compose.data.db.jsonArray
import com.venera.compose.data.db.jsonObject
import com.venera.compose.data.db.objectAt
import com.venera.compose.data.db.optLongValue
import com.venera.compose.data.platform.CacheDirs
import com.venera.compose.data.db.optTextValue
import com.venera.compose.data.db.parseJsonArray
import com.venera.compose.data.db.parseJsonObject
import com.venera.compose.data.network.VeneraNetworkClient
import com.venera.compose.data.platform.PreferenceKeys
import com.venera.compose.data.platform.android.AndroidKeyValueStore
import com.venera.compose.feature.favoriteimages.FavoriteImagesManager
import com.venera.compose.feature.favoriteimages.ImageFavoriteBackupRows
import com.venera.compose.gallery.data.GalleryArtistFollowsStore
import com.venera.compose.gallery.data.GalleryFavoritesStore
import com.venera.compose.gallery.data.getInstance
import com.venera.compose.security.guard.GuardRulePattern
import com.venera.compose.source.ComicSourceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 本地数据备份与恢复服务
 *
 * 核心特性：
 * 1. 一键全量打包导出为标准 `.venera` 归档文件
 * 2. 跨设备双向还原
 *
 * ## 一份归档里有什么（9 个必选 member + 4 个可选，格式版本 5）
 *
 * | member | 内容 | 事实源 |
 * | --- | --- | --- |
 * | `meta.json` | 格式版本、导出时刻、各类条数 | —— |
 * | `history.json` | 阅读历史与已读进度 | `comic_history` |
 * | `favorites.json` | 漫画收藏条目 | `local_favorite.db`（一夹一表） |
 * | `favorite_folders.json` | 收藏夹清单、顺序、网络夹绑定 | 同上 |
 * | `stats.json` | 阅读统计（时长 / 页数 / 日期） | `reading_stats` |
 * | `guard_rules.json` | 屏蔽规则 | `content_guard_rules` |
 * | `gallery_follows.json` | 画廊关注画师名单 | `filesDir/gallery_artist_follows.json` |
 * | `gallery_favorites.json` | 画廊收藏（含地址与尺寸，离线也能铺出收藏页） | `filesDir/gallery_favorites.json` |
 * | `image_favorites.json` | 插图收藏的**元数据 + 地址** | `favorite_images` |
 * | `source_accounts.json` | **可选**：漫画源登录态与源内设置 | `filesDir/comic_source/<key>.data` + 源元数据 |
 * | `preferences.json` | **可选**：主偏好表整表（含类型标签） | `venera_preferences` |
 * | `cookies.json` | **可选**：全局 Cookie 罐（按域名分桶） | `venera_cookies` |
 * | `source_scripts.json` | **可选**：源脚本正文 + 已安装元数据 | `filesDir/comic_source` 下 `.js` + `venera_sources` |
 *
 * 统计页与首页摘要卡上的每个读数都是从 `reading_stats` 现算的，所以这张表进包 = 整页统计复现。
 *
 * 后三栏是**整机状态**，默认全开（见 [BackupExtraOptions]）：它们含凭据与可执行脚本，
 * 而归档是会被下载到别处、被别的东西读到的文件，归档不应分享给他人。导入是**合并**语义，
 * 不覆盖归档里没带的那部分本机数据。
 *
 * ## 漫画源那一栏为什么是"可选的"
 *
 * 它是**唯一一栏默认不进包**的数据，理由是安全性而非体积：`.data` 档里装的是账密、session
 * token 与 `_localStorage` 里的 accessToken，而一份归档是用户会随手分享出去的文件。
 * 所以"没勾选"必须表现为**归档里根本没有这个 member**，而不是"有一个空数组"——
 * 后者让导入侧无从区分"这次没导出账号"与"导出时一个源都没登录"。
 * 见 [SourceAccountMode] 与 [SourceAccountBackup]。
 *
 * 这一栏**只带账号与设置，不带源脚本**：脚本是可以从仓库重装的可再生物，
 * 混进来只会让"恢复登录态"被"要不要覆盖本机的源"这个无关问题拖住。
 * 导入时本机没装的源**跳过并计数**（那个数要报到屏上，见 [BackupSummary.sourceAccountSkipped]）。
 *
 * ## 仍然不进包的东西，以及各自真实的理由
 *
 * - **插图收藏的那份图片文件**：包里只带元数据与 `image_url`，恢复后按地址现加载。
 *   不带图是因为一份归档要能分享出去，而整页原图按收藏张数线性膨胀。真实代价明写着：
 *   禁漫那批画质受降采样影响、EH 那类动态源解析出的地址带临时签名（几天后 403）、离线时是裂图。
 *   被排除的是**图片字节**与那条指向它的 `local_path`，不是整行记录。
 * - **画师头像地址档**（`gallery_artist_avatars.json`）：可随时重取的解析结果，不是用户攒下的关系。
 *   代价是新设备第一次打开关注面板要为一位画师重发 2~4 笔 JSON。
 * - **画廊的 Feed 缓存与标签词典**：都可再生。
 * - 源脚本本来也可从仓库重装；默认随整机状态备份进包，关闭
 *   [BackupExtraOptions.includeSourceScripts] 后才会省略，避免遗漏**用户手改过的那份**。
 * - **下载任务与下载下来的图片**：体积大且可再生，始终不进包。
 *
 * **收藏这一路必须走 [LocalFavoritesManager]，不能直接写 SQL。**
 * 早期版本读写的是 `venera_core.db` 里的单表 `comic_favorite`，而那张表在
 * `LocalFavoritesManager.migrateLegacyFavorites()` 迁移完就被清空、运行期再没有写入点，
 * 于是"导出收藏"恒导出 0 条、"恢复收藏"写进一张没有任何 UI 会读的表 —— 全程不报错，
 * 用户看到的就是"备份里怎么一本收藏都没有""恢复了但收藏页还是空的"。
 * 走 Manager 还有第二个必要性：它每次写完会 `notifyChanged()` 刷新 `folders`/`counts` 缓存，
 * 直接写库的话恢复出来的收藏要等重启才看得见 —— 那只是把"看不见"往后推了一格。
 *
 * 跨库的原子性限制（是结构不是遗漏）：收藏在 `local_favorite.db`，历史/统计/屏蔽/插图在
 * `venera_core.db`，画廊那两份是 `filesDir` 下的 JSON 档 —— 三者不可能共用一个事务。所以先把整包
 * 解析进内存（格式不认识就在**动任何一处存储之前**失败），再分四段写：核心库一笔事务 →
 * 收藏与夹子（另一库）→ 插图收藏（核心库第二笔，同库嵌套事务会抛）→ 画廊两块。
 * 中途失败时重跑一次导入即可补齐 —— [LocalFavoritesManager.addComic] 对已存在的条目返回 false，
 * 画廊与插图那三路也各自按身份键去重，都不会写重。
 *
 * **画廊那两块也必须走 store 单例，理由与上面同一条、只是换了一层。**
 * `GalleryFavoritesStore` / `GalleryArtistFollowsStore` 的内存 `StateFlow` 才是收藏页与
 * 首页那排入口运行期读的东西，直接改 `filesDir` 上那份 JSON 会让「导入报了成功」和
 * 「画廊还是空的」同时成立 —— 值确实进盘了，只是没人再读盘。插图收藏同理走
 * [FavoriteImagesManager]，它的去重键（`image_url`）也是在这一层判的。
 *
 * ## 与 JSON 那一层的分工
 *
 * `org.json` 换成了 gson，但归档的**文本格式一字未改**：键序、`null` 的表示方式、数字形状
 * 都按改造前 android `JSONObject` 的行为对齐（逐字节锚点用例在 `:desktop:test` 的
 * `CoreTableBackupTest` / `BackupJsonTest`）。三张核心库表 ↔ JSON 的读写全在
 * [CoreTableBackup]，那颗不碰 Android 类型、因此能被真库用例跑住；这里留下的都是
 * Android 才有的事：`cacheDir` 默认落点、`ZipFile`、logcat，以及那几个必须走单例的管理器。
 */
class BackupManager private constructor(private val context: Context) {

    private val tag = "BackupManager"

    /** 懒取：`DatabasePorts.of` 会建 helper（虽然不碰 SQLite），与下面几个管理器同一口径。 */
    private val core by lazy { DatabasePorts.of(context).core }

    /** 懒取：`getInstance` 会打开数据库并触发旧表迁移，构造 BackupManager 时不该发生这些。 */
    private val favoritesManager by lazy { LocalFavoritesManager.getInstance(context) }

    /** 同上：画廊那两个 store 构造时会同步读一次自己的 JSON 档。 */
    private val galleryFollows by lazy { GalleryArtistFollowsStore.getInstance(context) }
    private val galleryFavorites by lazy { GalleryFavoritesStore.getInstance(context) }
    private val favoriteImagesManager by lazy { FavoriteImagesManager.getInstance(context) }

    /** 懒取：源的元数据表与账号数据档都在它手里（`getInstance` 会开 prefs 并异步装源）。 */
    private val sourceManager by lazy { ComicSourceManager.getInstance(context) }

    /**
     * 导出全量备份为标准 ZIP / .venera 文件
     *
     * @param sourceAccountMode 漫画源账号那一栏打包到什么程度。默认 [SourceAccountMode.NONE]
     *   —— 包里含登录凭据，**只有用户明确勾选才装进去**，不能让一次顺手点"导出"静默
     *   把全部源的账密与 token 写进一份会被随手分享出去的文件。
     * @param targetFile 落点；默认写应用私有 cache。
     * @param extras 整机状态三栏；默认全开，归档含凭据/脚本，不应分享给他人。
     */
    suspend fun exportBackup(
        targetFile: File? = null,
        sourceAccountMode: SourceAccountMode = SourceAccountMode.NONE,
        extras: BackupExtraOptions = BackupExtraOptions(),
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val outDir = CacheDirs.inCache(context.cacheDir, CacheDirs.BACKUPS)
            val timestamp = System.currentTimeMillis()
            val backupFile = targetFile ?: File(outDir, "venera_backup_$timestamp.venera")
            if (backupFile.exists()) backupFile.delete()

            val bundle = collectSyncMembers(sourceAccountMode, extras)

            // 键序就是改造前逐次 put 的顺序，一个都没动（这份 JSON 要跨端、跨版本读）；
            // 计数由 collectSyncMembers 按同一顺序产出，新增的计数一律**追加在末尾**。
            val metaFields = mutableListOf<Pair<String, Any?>>(
                "version" to FavoriteBackupRows.CURRENT_VERSION,
                "timestamp" to timestamp,
                "app" to "Venera Compose",
            )
            metaFields += bundle.metaCounts
            val metaJson = jsonObject(metaFields)

            ZipOutputStream(BufferedOutputStream(FileOutputStream(backupFile))).use { zos ->
                addJsonEntry(zos, "meta.json", metaJson.toString())
                bundle.members.forEach { (name, json) -> addJsonEntry(zos, name, json) }
            }

            Result.success(backupFile)
        } catch (e: Exception) {
            Log.e(tag, "exportBackup failed", e)
            Result.failure(e)
        }
    }

    /** 一次导出的产物：member 名 → 正文，以及要写进 `meta.json` 的计数（顺序与旧版一致）。 */
    private data class SyncMemberBundle(
        val members: List<Pair<String, String>>,
        val metaCounts: List<Pair<String, Any?>>,
    )

    /**
     * 把"这次要同步的内容"收齐。
     *
     * 导出与指纹共用这一段：两处若各写一份，将来加一栏就会漏一边，
     * 表现为"明明加了新数据，周期同步却说没变动"。
     * member 顺序 = 旧版 zip 里的写入顺序，未勾选的可选栏**不写 member**（与旧版一致）。
     */
    private suspend fun collectSyncMembers(
        sourceAccountMode: SourceAccountMode,
        extras: BackupExtraOptions,
    ): SyncMemberBundle {
        val db = core.reader()
        val historyJson = CoreTableBackup.exportTable(db, "comic_history")
        val statsJson = CoreTableBackup.exportTable(db, "reading_stats")
        val guardJson = CoreTableBackup.exportTable(db, "content_guard_rules")
        val favoriteFoldersJson = exportFavoriteFolders()
        val favoriteJson = exportFavoriteItems()
        val imageFavoritesJson = exportImageFavorites()
        // 一次取快照：打包期间用户又点了颗心，不该让 meta 的计数与包里的内容对不上。
        val followsSnapshot = galleryFollows.follows.value
        val galleryFavoritesSnapshot = galleryFavorites.favorites.value
        val sourceAccountsJson = exportSourceAccounts(sourceAccountMode)

        val members = mutableListOf<Pair<String, String>>()
        members += "history.json" to historyJson.toString()
        members += FAVORITE_ENTRIES_JSON to favoriteJson.toString()
        members += FAVORITE_FOLDERS_JSON to favoriteFoldersJson.toString()
        members += "stats.json" to statsJson.toString()
        members += "guard_rules.json" to guardJson.toString()
        members += IMAGE_FAVORITES_JSON to imageFavoritesJson.toString()
        members += GALLERY_FOLLOWS_JSON to GalleryBackupRows.encodeFollows(followsSnapshot)
        members += GALLERY_FAVORITES_JSON to GalleryBackupRows.encodeFavorites(galleryFavoritesSnapshot)

        val metaCounts = mutableListOf<Pair<String, Any?>>(
            "historyCount" to historyJson.size(),
            "favoriteCount" to favoriteJson.size(),
            "favoriteFolderCount" to favoriteFoldersJson.size(),
            "statsCount" to statsJson.size(),
            "guardCount" to guardJson.size(),
            "imageFavoriteCount" to imageFavoritesJson.size(),
            "galleryFollowCount" to followsSnapshot.size,
            "galleryFavoriteCount" to galleryFavoritesSnapshot.size,
            SourceAccountBackup.META_COUNT_KEY to (sourceAccountsJson?.size() ?: 0),
        )
        // 没勾选就不写这个 member（而不是写一个空数组）：归档里"没有这一栏"
        // 与"这一栏是空的"必须分得开，否则导入侧无从判断该不该清本机的登录态。
        if (sourceAccountsJson != null) {
            members += SourceAccountBackup.MEMBER to sourceAccountsJson.toString()
        }

        if (extras.includePreferences) {
            val values = AndroidKeyValueStore(context, PreferenceKeys.PREFS_NAME).allValues()
            members += SyncExtrasBackup.PREFERENCES_MEMBER to SyncExtrasBackup.encodePreferences(values)
            metaCounts += "preferenceCount" to values.size
        }
        if (extras.includeCookies) {
            val values = AndroidKeyValueStore(context, PreferenceKeys.PREFS_COOKIES).allValues()
            val cookiesJson = SyncExtrasBackup.encodeCookies(values)
            members += SyncExtrasBackup.COOKIES_MEMBER to cookiesJson
            metaCounts += "cookieHostCount" to (SyncExtrasBackup.decodeCookies(cookiesJson)?.size ?: 0)
        }
        if (extras.includeSourceScripts) {
            val sourceScripts = exportSourceScripts()
            members += SyncExtrasBackup.SOURCE_SCRIPTS_MEMBER to sourceScripts.first
            metaCounts += "sourceScriptCount" to sourceScripts.second
        }
        return SyncMemberBundle(members, metaCounts)
    }

    /**
     * 当前同步项的指纹，供周期任务判断"这一周期有没有必要动"。
     *
     * 内容与 [exportBackup] 完全同源，只是不写 zip、不含时间戳。
     * 算不出来时返回失败，调用方应当**照旧同步**，别把"算不出指纹"当成"没变动"。
     */
    suspend fun computeSyncFingerprint(
        sourceAccountMode: SourceAccountMode = SourceAccountMode.NONE,
        extras: BackupExtraOptions = BackupExtraOptions(),
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val bundle = collectSyncMembers(sourceAccountMode, extras)
            Result.success(SyncChangeDetector.fingerprint(bundle.members))
        } catch (e: Exception) {
            Log.e(tag, "computeSyncFingerprint failed", e)
            Result.failure(e)
        }
    }

    /**
     * 导入并恢复备份数据
     */
    suspend fun importBackup(backupFile: File): Result<BackupSummary> = withContext(Dispatchers.IO) {
        try {
            if (!backupFile.exists()) return@withContext Result.failure(Exception("备份文件不存在"))

            val zip = ZipFile(backupFile)
            // 先把整包解析进内存再动库：格式问题必须在这一阶段暴露，
            // 否则半路抛在写入过程中，就成了"历史已经进库、收藏没进"的半截状态。
            val history = readArray(zip, "history.json")
            val stats = readArray(zip, "stats.json")
            val guardRules = readArray(zip, "guard_rules.json")
            val favoriteFolders = readArray(zip, FAVORITE_FOLDERS_JSON)
            // v3 及更早的归档里这一栏叫 favorite.json，行是旧单表的列名；
            // FavoriteBackupRows.decode 认得它，所以老备份照样导得进来。
            val favorites = readArray(zip, FAVORITE_ENTRIES_JSON)
                .let { if (it.size() > 0) it else readArray(zip, "favorite.json") }
            val imageFavoriteRows = readArray(zip, IMAGE_FAVORITES_JSON)
            // 画廊那两份：归档格式与 filesDir 上的磁盘格式是同一套定义（见 GalleryBackupRows），
            // 所以这里交原文、不转 JsonArray —— 少一层列名映射就少一处能各自漂移的地方。
            val galleryFollowsJson = readText(zip, GALLERY_FOLLOWS_JSON)
            val galleryFavoritesJson = readText(zip, GALLERY_FAVORITES_JSON)
            // 账号那一栏：缺 member（没勾选导出，或 v6 之前的归档）⇒ null，
            // 与"有这一栏但是空数组"分得开 —— 后者是"明确导出了、一个源都没有"。
            val sourceAccountsJson = readText(zip, SourceAccountBackup.MEMBER)
            // 整机状态三栏：缺 member = 这次没带，与"带了但是空的"分得开。
            val preferencesJson = readText(zip, SyncExtrasBackup.PREFERENCES_MEMBER)
            val cookiesJson = readText(zip, SyncExtrasBackup.COOKIES_MEMBER)
            val sourceScriptsJson = readText(zip, SyncExtrasBackup.SOURCE_SCRIPTS_MEMBER)
            val timestamp = readTimestamp(zip)
            zip.close()

            // 解析全部留在动库之前：画廊那两份解不开就抛，一笔库都不会被写过。
            val incomingFollows = GalleryBackupRows.decodeFollows(galleryFollowsJson)
            val incomingGalleryFavorites = GalleryBackupRows.decodeFavorites(galleryFavoritesJson)
            val incomingSourceAccounts = SourceAccountBackup.decode(sourceAccountsJson)
            // 这三栏也在动库之前解完：坏 JSON 必须在写任何存储之前就失败。
            val incomingPreferences = SyncExtrasBackup.decodePreferences(preferencesJson)
            val incomingCookies = SyncExtrasBackup.decodeCookies(cookiesJson)
            val incomingSourceScripts = SyncExtrasBackup.decodeSourceScripts(sourceScriptsJson)
            val incomingImageFavorites = buildList {
                for (i in 0 until imageFavoriteRows.size()) {
                    ImageFavoriteBackupRows.fromMap(asMap(imageFavoriteRows.objectAt(i)))?.let { add(it) }
                }
            }

            var historyCount = 0
            var statsCount = 0
            var guardCount = 0
            var guardSkipped = 0
            val db = core.writer()
            db.inTransaction {
                // 1. 恢复阅读历史 2. 恢复阅读统计 3. 恢复屏蔽规则
                //    三段的列名、类型判据与被跳过的那条正则规则都在 CoreTableBackup 里，
                //    任一行读不出或写不下去就从这里抛出 = 整笔不提交。
                historyCount = CoreTableBackup.importHistory(db, history)
                statsCount = CoreTableBackup.importStats(db, stats)
                val guard = CoreTableBackup.importGuardRules(db, guardRules, GuardRulePattern::compiles)
                guardCount = guard.imported
                guardSkipped = guard.skipped
            }

            // 4. 恢复本地收藏（另一个 db 文件，单独一笔）
            val folderCount = restoreFavoriteFolders(favoriteFolders)
            val favoriteCount = restoreFavoriteItems(favorites)
            // 5. 插图收藏（回到 venera_core.db，但必须在上面那笔事务结束之后 —— 同一库里嵌套事务会抛）
            val imageFavoriteCount = favoriteImagesManager.restoreBackupRows(incomingImageFavorites)
            // 6. 画廊两块：写 store 单例，收藏页与首页那排入口当帧就看见，不需要重启
            val galleryFollowCount = galleryFollows.restore(incomingFollows)
            val galleryFavoriteCount = galleryFavorites.restore(incomingGalleryFavorites)
            // 7. 整机状态三栏，顺序有讲究：先装脚本，账号那一栏按已装源合并，
            //    脚本装好之后它才认得出同一批源；偏好与 Cookie 是独立的桶，先后无所谓。
            val sourceScriptOutcome = restoreSourceScripts(incomingSourceScripts)
            val sourceAccountOutcome = restoreSourceAccounts(incomingSourceAccounts)
            val preferenceCount = restorePreferences(incomingPreferences)
            val cookieHostCount = restoreCookies(incomingCookies)
            Log.i(
                tag,
                "导入完成：$folderCount 个收藏夹 / $favoriteCount 本漫画收藏 / $imageFavoriteCount 张插图收藏 / " +
                    "$galleryFavoriteCount 条画廊收藏 / $galleryFollowCount 位关注画师 / " +
                    "跳过 $guardSkipped 条写法有误的屏蔽规则",
            )
            if (sourceAccountsJson != null) {
                Log.i(
                    tag,
                    "源账号：恢复 ${sourceAccountOutcome.count} 个源，" +
                        "跳过 ${sourceAccountOutcome.skipped} 个（本机未装该源）",
                )
            }
            if (incomingSourceScripts != null) {
                Log.i(
                    tag,
                    "源脚本：恢复 ${sourceScriptOutcome.count} 份，跳过 ${sourceScriptOutcome.skipped} 份",
                )
            }
            if (incomingPreferences != null) Log.i(tag, "偏好设置：恢复 $preferenceCount 枚（重启后生效）")
            if (incomingCookies != null) Log.i(tag, "全局 Cookie：恢复 $cookieHostCount 个域名桶")

            Result.success(
                BackupSummary(
                    historyCount = historyCount,
                    favoriteCount = favoriteCount,
                    statsCount = statsCount,
                    guardRulesCount = guardCount,
                    guardRulesSkipped = guardSkipped,
                    timestamp = timestamp,
                    folderCount = folderCount,
                    imageFavoriteCount = imageFavoriteCount,
                    galleryFavoriteCount = galleryFavoriteCount,
                    galleryFollowCount = galleryFollowCount,
                    sourceAccountCount = sourceAccountOutcome.count,
                    sourceAccountSkipped = sourceAccountOutcome.skipped,
                    preferenceCount = preferenceCount,
                    cookieHostCount = cookieHostCount,
                    sourceScriptCount = sourceScriptOutcome.count,
                    sourceScriptSkipped = sourceScriptOutcome.skipped,
                )
            )
        } catch (e: Exception) {
            Log.e(tag, "importBackup failed", e)
            Result.failure(e)
        }
    }

    // region ---- 收藏 ----

    private suspend fun exportFavoriteFolders(): JsonArray {
        val syncByFolder = favoritesManager.getFolderSync().associateBy { it.folder }
        // currentFolders() 已按 folder_order 排好，导入侧就按数组顺序还原
        return jsonArray(
            favoritesManager.currentFolders().map { folder ->
                val sync = syncByFolder[folder]
                mapOf(
                    "folder" to folder,
                    "sourceKey" to sync?.sourceKey.orEmpty(),
                    "sourceFolder" to sync?.sourceFolder.orEmpty(),
                )
            }
        )
    }

    private suspend fun exportFavoriteItems(): JsonArray =
        jsonArray(
            favoritesManager.currentFolders().flatMap { folder ->
                favoritesManager.getFolderComics(folder).map { FavoriteBackupRows.encode(it, folder) }
            }
        )

    /**
     * 插图收藏那一栏。走 [FavoriteImagesManager] 而不是 `SELECT *`：后者会把 `id` 与
     * `local_path` 一起打进包 —— 前者是本地自增主键，后者换台机器就指向一个不存在的文件，
     * 而收藏墙的取图口径是「路径为空才按地址加载」。
     */
    private suspend fun exportImageFavorites(): JsonArray =
        jsonArray(favoriteImagesManager.exportBackupRows().map { ImageFavoriteBackupRows.toMap(it) })

    // endregion

    // region ---- 漫画源账号与设置 ----

    /**
     * 打包漫画源那一栏。
     *
     * [SourceAccountMode.NONE] ⇒ **返回 null，整个 member 不写进归档**。
     * 这一条是安全判据而不是省字节：包里含账密与 token，而归档本身是一份用户会随手
     * 分享出去的文件。"没勾选"必须表现为"包里根本没有这一栏"，不能是"有一栏但是空的"，
     * 否则导入侧无法区分"这次没导出账号"与"导出时一个源都没登录"。
     *
     * 只带**已安装源**的数据档：`comic_source` 目录里可能有已卸载源的残留 `.data`
     * （`deleteSource` 会删，但历史版本或异常路径留下的不保证清干净），带上它们
     * 就是恢复一批指向不存在脚本的幽灵登录态。以元数据为准，不看目录。
     *
     * **单个源读不出来只跳过它，不让整包导出失败**。账号这一栏是附属物 ——
     * 历史/收藏/统计那九栏才是主体。一个源的 `.data` 档权限坏掉、被外部进程删到一半、
     * 从没存过数据的源被判成"文件不存在"而抛 ENOENT，整个导出直接失败。）
     */
    private suspend fun exportSourceAccounts(mode: SourceAccountMode): JsonArray? {
        if (mode == SourceAccountMode.NONE) return null
        val kind = if (mode == SourceAccountMode.ACCOUNT_ONLY) {
            SourceAccountBackup.Kind.ACCOUNT_ONLY
        } else {
            SourceAccountBackup.Kind.ALL
        }
        return withContext(Dispatchers.IO) {
            val rows = sourceManager.installedMetaSnapshot().mapNotNull { meta ->
                val raw = runCatching { sourceManager.sourceDataFileText(meta.key) }
                    .onFailure { Log.w(tag, "读取源 ${meta.key} 的账号档失败，这一栏跳过该源", it) }
                    .getOrNull()
                val data = SourceAccountBackup.filterData(
                    SourceAccountBackup.decodeSourceData(raw),
                    kind,
                )
                // 只导出账号时，"没有账号"的源不进包 —— 否则一栏里全是空行，
                // 用户无从判断到底带走了几个登录态。
                if (mode == SourceAccountMode.ACCOUNT_ONLY && data.isEmpty()) {
                    return@mapNotNull null
                }
                SourceAccountBackup.Row(
                    fileName = meta.fileName,
                    key = meta.key,
                    name = meta.name,
                    version = meta.version,
                    enabled = meta.enabled,
                    pinned = meta.pinned,
                    data = data,
                )
            }
            SourceAccountBackup.encode(rows)
        }
    }

    /**
     * 打包源脚本正文与已安装元数据。
     *
     * 与账号那一栏的分别：这里带的是**代码**（用户可能手改过），不是凭据。
     * 单个文件读不出来就跳过它，不让整包导出失败 —— 主体那九栏不该被一颗坏文件拖垮。
     *
     * @return `编码后的 member 文本` 与 `实际带走的脚本数`。
     */
    private fun exportSourceScripts(): Pair<String, Int> {
        val metas = sourceManager.installedMetaSnapshot()
        val files = metas.mapNotNull { meta ->
            if (!SyncExtrasBackup.isValidScriptFileName(meta.fileName)) {
                Log.w(tag, "源文件名不合法，跳过脚本导出：${meta.fileName}")
                return@mapNotNull null
            }
            val content = runCatching { File(sourceManager.sourceFilePath(meta.fileName)).readText() }
                .onFailure { Log.w(tag, "读源脚本 ${meta.fileName} 失败，跳过", it) }
                .getOrNull() ?: return@mapNotNull null
            meta.fileName to content
        }
        val encoded = SyncExtrasBackup.encodeSourceScripts(files, metas)
        return encoded to files.size
    }

    /**
     * 恢复账号与源设置。返回**实际恢复了数据的源数**，以及因本机没装该源而跳过的源数。
     *
     * 口径与收藏/历史那两路一致，是**逐源合并**而非整目录覆盖：
     * - 本机没装这个源 ⇒ 跳过并计数。账号那一栏**不装脚本**（脚本可从仓库重装，见
     *   [SourceAccountBackup]；显式勾选的 `source_scripts.json` 是另一条独立路径），
     *   硬塞一份只有账号、没有脚本的数据档只会变成读不到的垃圾；这个数必须报到屏上，
     *   否则用户会以为"导入成功但登录态没回来"是备份坏了。
     * - 本机装了 ⇒ 只覆盖归档里**带了的那些键**，没带的（源自己的其它本地状态）保持不动。
     *   整份 `.data` 覆盖会连带把本机上更新的字段抹回归档时的旧值。
     */
    private suspend fun restoreSourceAccounts(rows: List<SourceAccountBackup.Row>): SourceAccountOutcome =
        withContext(Dispatchers.IO) {
            if (rows.isEmpty()) return@withContext SourceAccountOutcome(0, 0)
            val installed = managerMetaByFile()
            var restored = 0
            var skipped = 0
            for (row in rows) {
                val meta = installed[row.fileName]
                if (meta == null) {
                    skipped++
                    continue
                }
                // 空 data 的行照样恢复状态位（启用/置顶/展示名）—— 那也是用户的状态。
                if (row.data.isNotEmpty()) {
                    sourceManager.restoreSourceData(
                        key = meta.key,
                        entries = row.data.entries.map { it.key to it.value },
                    )
                }
                sourceManager.restoreSourceMeta(
                    fileName = row.fileName,
                    name = row.name,
                    enabled = row.enabled,
                    pinned = row.pinned,
                )
                restored++
            }
            SourceAccountOutcome(restored, skipped)
        }

    /** fileName → 元数据。每次导入现取一次，避免和导入过程中被改写的元数据表对不上。 */
    private fun managerMetaByFile(): Map<String, com.venera.compose.source.InstalledSourceMeta> =
        sourceManager.installedMetaSnapshot().associateBy { it.fileName }

    /** 恢复结果的两项计数。 */
    private data class SourceAccountOutcome(val count: Int, val skipped: Int)

    /** 源脚本恢复结果：装进去的份数，与写法有误而跳过的份数。 */
    private data class SourceScriptOutcome(val count: Int, val skipped: Int)

    /**
     * 恢复源脚本正文与状态位。合并语义：本机独有的源不动，归档里的按文件名覆盖。
     *
     * 单个脚本解析失败只跳过它 —— 一颗坏脚本不该让整包恢复失败；这个数要报到屏上，
     * 否则用户看到的就是「脚本栏明明带了，恢复完还是没有那个源」。
     */
    private suspend fun restoreSourceScripts(
        restore: SyncExtrasBackup.SourceScriptRestore?,
    ): SourceScriptOutcome = withContext(Dispatchers.IO) {
        if (restore == null || restore.files.isEmpty()) return@withContext SourceScriptOutcome(0, 0)
        val metaByFile = restore.metas.associateBy { it.fileName }
        val installedNames = mutableListOf<String>()
        var skipped = 0
        for (file in restore.files) {
            val meta = metaByFile[file.fileName]
            val ok = runCatching {
                sourceManager.installJsSource(file.content, file.fileName, meta?.name)
            }.onFailure { Log.w(tag, "安装源脚本 ${file.fileName} 失败，跳过", it) }
                .getOrNull()?.isSuccess == true
            if (!ok) {
                skipped++
                continue
            }
            // 空 data 的行也要恢复这两枚状态位：它们也是用户的状态。
            if (meta != null) {
                sourceManager.setSourceEnabled(file.fileName, meta.enabled)
                sourceManager.setSourcePinned(file.fileName, meta.pinned)
            }
            installedNames += file.fileName
        }
        // 顺序按归档那份 meta 排，本机独有的源自然接在后面（与收藏夹恢复同一口径）。
        val current = sourceManager.installedMetaSnapshot().map { it.fileName }.toMutableList()
        restore.metas.map { it.fileName }.filter { it in installedNames }
            .forEachIndexed { target, name ->
                val from = current.indexOf(name)
                if (from >= 0 && from != target) {
                    sourceManager.moveSource(from, target)
                    current.removeAt(from)
                    current.add(target, name)
                }
            }
        SourceScriptOutcome(installedNames.size, skipped)
    }

    /**
     * 恢复主偏好表。写盘即完成，但 StateFlow 镜像是单例构造时读的：
     * **要重启应用才生效**，这一点由结果文案告诉用户，不假装"即时生效"。
     */
    private fun restorePreferences(values: Map<String, Any>?): Int {
        if (values == null) return 0
        AndroidKeyValueStore(context, PreferenceKeys.PREFS_NAME).putAll(values)
        return values.size
    }

    /** 恢复全局 Cookie 罐，并让长命的 jar 重新读盘，否则请求仍是匿名。 */
    private fun restoreCookies(values: Map<String, String>?): Int {
        if (values == null) return 0
        AndroidKeyValueStore(context, PreferenceKeys.PREFS_COOKIES).putAll(values)
        VeneraNetworkClient.getInstance(context).cookieJar.reloadFromPrefs()
        return values.size
    }

    /**
     * 建收藏夹 + 恢复顺序 + 恢复网络夹绑定。返回恢复到的收藏夹数量。
     *
     * 顺序是「备份里的夹子在前，本机原有而这份备份里没有的夹子接在后面」：导入是**合并**，
     * 不该把本机已有的夹子挤到未知位置去。
     */
    private suspend fun restoreFavoriteFolders(folders: JsonArray): Int = withContext(Dispatchers.IO) {
        if (folders.size() == 0) return@withContext 0
        val restored = mutableListOf<String>()
        for (i in 0 until folders.size()) {
            val row = folders.objectAt(i)
            val name = row.optTextValue("folder").trim()
            if (name.isBlank() || name in restored) continue
            if (!favoritesManager.existsFolder(name)) {
                // renameWhenInvalidName 保持默认 false：夹名是用户起的，静默改名会让
                // "这一本在哪个夹子里"和备份对不上号。
                favoritesManager.createFolder(name)
            }
            val sourceKey = row.optTextValue("sourceKey")
            val sourceFolder = row.optTextValue("sourceFolder")
            if (sourceKey.isNotBlank() && sourceFolder.isNotBlank()) {
                favoritesManager.linkFolderToNetwork(name, sourceKey, sourceFolder)
            }
            restored += name
        }
        val localOnly = favoritesManager.currentFolders().filterNot { it in restored }
        favoritesManager.updateOrder(restored + localOnly)
        restored.size
    }

    /** 逐条写回收藏，返回**实际新增**的条数（本机已有的不重复写，也不计入）。 */
    private suspend fun restoreFavoriteItems(items: JsonArray): Int = withContext(Dispatchers.IO) {
        if (items.size() == 0) return@withContext 0
        val knownFolders = favoritesManager.currentFolders().toHashSet()
        var added = 0
        for (i in 0 until items.size()) {
            val row = FavoriteBackupRows.decode(asMap(items.objectAt(i)))
            // 没有 id 的行落库就是一行看不见也删不掉的垃圾（主键是 id + type），直接跳掉。
            if (row.item.id.isBlank()) continue
            if (row.folder !in knownFolders) {
                favoritesManager.createFolder(row.folder)
                knownFolders += row.folder
            }
            if (favoritesManager.addComic(row.folder, row.item, row.order)) added++
        }
        added
    }

    // endregion

    // region ---- 归档读写 ----

    /** member 不存在交回空数组（旧版归档就是没有这一栏）；内容不是合法 JSON 数组 ⇒ 抛。 */
    private fun readArray(zip: ZipFile, entryName: String): JsonArray {
        val entry = zip.getEntry(entryName) ?: return JsonArray()
        return parseJsonArray(zip.getInputStream(entry).bufferedReader().use { it.readText() })
    }

    /** member 不存在交回 null（v4 及更早的归档就是没有这一栏），与"存在但内容坏掉"是两件事。 */
    private fun readText(zip: ZipFile, entryName: String): String? {
        val entry = zip.getEntry(entryName) ?: return null
        return zip.getInputStream(entry).bufferedReader().use { it.readText() }
    }

    private fun readTimestamp(zip: ZipFile): Long {
        val entry = zip.getEntry("meta.json") ?: return System.currentTimeMillis()
        val meta = runCatching {
            parseJsonObject(zip.getInputStream(entry).bufferedReader().use { it.readText() })
        }.getOrNull() ?: return System.currentTimeMillis()
        return meta.optLongValue("timestamp", System.currentTimeMillis())
    }

    private fun addJsonEntry(zos: ZipOutputStream, entryName: String, jsonContent: String) {
        val entry = ZipEntry(entryName)
        zos.putNextEntry(entry)
        zos.write(jsonContent.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    // endregion

    companion object {
        private const val FAVORITE_ENTRIES_JSON = "favorites.json"
        private const val FAVORITE_FOLDERS_JSON = "favorite_folders.json"
        private const val IMAGE_FAVORITES_JSON = "image_favorites.json"
        private const val GALLERY_FOLLOWS_JSON = "gallery_follows.json"
        private const val GALLERY_FAVORITES_JSON = "gallery_favorites.json"

        @Volatile
        private var INSTANCE: BackupManager? = null

        fun getInstance(context: Context): BackupManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: BackupManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}

/**
 * 导出时「漫画源账号」那一栏打包到什么程度。
 *
 * 三档而非一个布尔：用户实际会做的选择有三种，而"是否连源设置一起搬"与
 * "要不要把凭据写进这份会被分享出去的文件"是两个独立的问题。
 */
enum class SourceAccountMode {
    /** 不导出（默认）。归档里**没有** `source_accounts.json` 这个 member。 */
    NONE,

    /** 只导出登录凭据（`account` / `token` / `_cookies` / `_localStorage`），源设置留在本机。 */
    ACCOUNT_ONLY,

    /** 账号凭据 + 源设置（`settings` 及其它源自存键）整行带走。 */
    ALL,
}
