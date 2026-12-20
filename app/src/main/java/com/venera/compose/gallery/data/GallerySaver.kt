package com.venera.compose.gallery.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import com.venera.compose.data.network.HttpRejectedException
import com.venera.compose.data.network.VeneraNetworkClient
import com.venera.compose.data.platform.CacheDirs
import com.venera.compose.data.platform.android.AndroidKeyValueStore
import com.venera.compose.data.prefs.VeneraPreferences
import com.venera.compose.download.ComicStorageRoot
import com.venera.compose.gallery.domain.GalleryDownloadLedger
import com.venera.compose.gallery.domain.GallerySettingsModel
import com.venera.compose.gallery.domain.GallerySaveFormatHelper
import com.venera.compose.gallery.domain.GalleryTagCategory
import com.venera.compose.gallery.domain.PixivSaveFormatHelper
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 把画廊的一条**原图/原片原样**存下来。
 *
 * ## 落点：画廊设置里另设的目录，没设时是 `<本地漫画存储根>/图库`
 *
 * 默认漫画根是应用私有的 `files/downloads`，用户已把它设成
 * `/storage/emulated/0/Download/漫画`（设置 → 本地漫画存储路径），
 * 所以不设时的实际落点是 `/storage/emulated/0/Download/漫画/图库/<site>-<id>.<ext>`。
 *
 * ## 文件名由「命名规则」那一档定
 *
 * 判据是纯函数（`GallerySettingsModel.fileName`，有用例钉着），这里只负责取偏好值与时间戳。
 * 默认那一档就是原来那个 `<site>-<id>.<ext>`，所以不改设置的用户看不到任何变化。
 *
 * ## 三条写入路径（先试 MediaStore，落点不被接受才直写文件）
 *
 * 1. **MediaStore 显式插入**。按 MIME 选 `MediaStore.Images` / `MediaStore.Video` 的
 *    一律 `MediaStore.Files.getContentUri("external")`（`content://media/external/file`），
 *    系统当场回 `Primary directory Pictures not allowed for content://media/external/file`，
 *    也就是用户截图里那条 toast：**图库的图一张都存不下来**。
 *    `file` 这个 collection 对顶级目录另有约束，而 Images/Video 宽松得多 ——
 *    走 MediaStore 还有个附加好处：**即便父目录里有 `.nomedia`**（漫画根由
 *    [ComicStorageRoot.ensureRoot] 建过一枚，防离线漫画污染系统相册），显式插入的行
 *    仍然登记在册，系统相册收得到。
 * 2. **直接 File 写入**。落点换算不出公共存储相对路径（换到外置卡、或用户选了别处）、
 *    或 MediaStore 一条路走不通时兜底。
 *    直写公共目录要求应用持有 `MANAGE_EXTERNAL_STORAGE`（「所有文件访问」），
 *    没持有时如实抛可读报错（去授权或改回默认目录），不扔裸 EPERM。
 *    写完后 `scanFile` 通知媒体库 —— 这一条会被 `.nomedia` 挡住，所以它只是"尽力"，
 *    返回给 UI 的路径**始终是真实落点**，不拿"已存进相册"糊弄。
 * 3. **应用私有目录**（默认那一档，`files/downloads/图库`）。这一档**不需要**任何存储权限，
 *    因此它走的是 2 但不过权限那道闸（判据见 [GallerySaveTarget.needsAllFilesAccess]）。
 *    从前这里也拿 `isExternalStorageManager()` 卡着，结果是"什么都不改的用户一张都存不下来"，
 *    而报错还指向一个跟私有目录无关的开关。
 *
 * ## 五条刻意的选择
 *
 * - **原样落字节**，不解码不重编码。全仓另外两条"保存图片"的路都是
 *   `bitmap.compress(JPEG, 95)` —— 那会把 png 的 alpha 洗掉、把原图降质。
 * - **存的永远是 `file_url` 那一档**，不是屏上正在看的 large 档：
 *   "下载"在用户心里就是"把这张原图拿走"，与 HD 开关无关。
 * - **失败一律交回异常并带成因**：静默 `false` 会让 Toast 说"已保存"而磁盘上什么都没有。
 * - **先下到私有缓存里的临时档，再落盘**（[save]）。从前是"整份进 `ByteArray` 再写"：
 *   26 MB 的视频要同时占住 OkHttp 的缓冲和交回来的数组，低端机上就是一次 OOM，
 *   而且写盘写到一半失败会留下半张坏图。现在下载段只写一次磁盘、内存恒定，
 *   重试只需覆盖那个临时档，落盘失败也只脏一个可删的临时文件。
 * - **直写先写 `.part` 再改名**：`rename(2)` 在同一个目录里是原子的，
 *   相册里因此不会出现一张"名字对、内容只有一半"的图。
 */
object GallerySaver {

    /**
     * 下载重试次数（含第一次）。三档的判据：一次是运气、两次还可能是抖动、
     * 三次都不过就是这条路真的不通 —— 再重只是在拖住信号量名额。
     */
    private const val DOWNLOAD_ATTEMPTS = 3

    /** 重试之间的退避基数（毫秒）。第 n 次退 `n × 基数`：400 / 800。 */
    private const val RETRY_BACKOFF_MS = 400L

    /** 落盘复制的搬运块大小。64KB，与 [VeneraNetworkClient.downloadTo] 同一档。 */
    private const val COPY_BUFFER_BYTES = 64 * 1024

    /**
     * 取一条的**原档**并落进分享缓存，交回那个文件（不读进内存）。
     *
     * 给「分享」用：与 [save] 是同一条下载链路、同一档（原图/原片），
     * 所以分享出去的东西和保存下来的**是同一份**，不会出现"分享的和保存的不一样"。
     *
     * 从前这里交回的是 `ByteArray`，再由调用方写一次文件 —— 26 MB 的视频要过两遍内存，
     * 批量分享 5 条就是 130 MB，直接撞 OOM。现在下载直接写进那个文件，一次到位。
     *
     * 落点必须是 [CacheDirs.SHARED_IMAGES]（`FileProvider` 那张表里配过的根），
     * 否则 `getUriForFile` 会抛 `Failed to find configured root`。
     * 失败时把半截文件删掉：留在分享目录里的半张图会被下一次 `getUriForFile` 当成完整档交出去。
     */
    suspend fun fetchToCache(context: Context, post: GalleryPost): Result<File> = withContext(Dispatchers.IO) {
        val file = File(
            CacheDirs.inCache(context.cacheDir, CacheDirs.SHARED_IMAGES),
            "${post.site.routeKey}-${post.id}.${post.fileExt.ifBlank { "bin" }}",
        )
        runCatching {
            downloadWithRetry(context, resolveDownloadUrl(context, post), file)
            file
        }.onFailure { file.delete() }
    }

    internal suspend fun resolveBooruArtist(context: Context, post: GalleryPost): String {
        // 图库三站一律走"页面分类 → 离线词典"那两档：Moebooru（yande.re / Konachan）的 `author`
        // 与 Gelbooru 的 `owner` 都是**上传者**账号名，不是画师，直接落文件名就是把上传者当画师。
        //  没有这种字段，捷径删掉而不是换成拿 `author` 顶 —— 那是同一种错，只是换了字段。）
        // 1. 先查缓存或从帖子页 HTML 获取的 tag-type 分类（最权威）
        val categories = runCatching {
            GalleryPorts.of(context).lexicon.fetchTagCategories(post.pageUrl)
        }.getOrNull()
        if (!categories.isNullOrEmpty()) {
            val artistTags = categories.filter { it.value == GalleryTagCategory.ARTIST }.keys
            if (artistTags.isNotEmpty()) {
                return artistTags.first()
            }
        }

        // 2. 查离线标签词典中的画师分类
        val dict = runCatching { GalleryTagDictionary.getInstance(context) }.getOrNull()
        val artists = dict?.lookupArtists(post.tagList)?.filter { it.isNotBlank() }.orEmpty()
        return if (artists.isNotEmpty()) {
            artists.first()
        } else {
            ""
        }
    }

    /** @param path 真实落点的绝对路径（给 UI 如实报位置）；@param bytesSaved 实际落盘字节数。 */
    data class Saved(val path: String, val bytesSaved: Long)

    private fun resolveDownloadUrl(context: Context, post: GalleryPost): String {
        val originalUrl = post.fileUrl
        if (post.site == GallerySite.PIXIV) {
            val customHost = VeneraPreferences.getInstance(context).pixivImageHost.value
            if (customHost.isNotBlank() && customHost != "i.pximg.net" && originalUrl.contains("i.pximg.net")) {
                return originalUrl.replace("i.pximg.net", customHost)
            }
        }
        return originalUrl
    }

    /**
     * 下载一段到 [target]，**流式**、带重试。
     *
     * 三条口径：
     * - 走 [VeneraNetworkClient.downloadTo]（那只客户端不设整笔时限）——
     *   共享客户端那 45 秒 `callTimeout` 是给并发检索调的，拿它下 26 MB 原片必然撞线，
     *   报出来只是一句 `InterruptedIOException`，看起来像"站方不给"。
     * - **4xx 不重试**：403/404 是"这个地址不给"，再试一次只是再挨一次同样的拒绝，
     *   而每试一次都占着一个下载名额。5xx 与网络异常才退避重试。
     * - 0 字节判失败：OkHttp 这条路上它是"成功但空 body"，不是一张图。
     *
     * 失败时交回**最后一次**的异常（带成因），不吞。
     */
    private suspend fun downloadWithRetry(context: Context, url: String, target: File): Long {
        var last: Throwable? = null
        for (attempt in 1..DOWNLOAD_ATTEMPTS) {
            // 用户点了「取消这一笔」之后，socket 会被掐断、这里收到的是 IOException ——
            // 但那**不是**一次失败，不能拿它去重试（取消掉的下载又爬起来一遍是最坏的结果）。
            // `ensureActive()` 把"协程已取消"和"这一笔真的失败了"分开。
            currentCoroutineContext().ensureActive()
            val result = runCatching {
                target.outputStream().use { out ->
                    val written = VeneraNetworkClient.getInstance(context).downloadTo(url, out)
                    if (written <= 0L) throw IOException("站方给了 0 字节")
                    written
                }
            }
            result.onSuccess { return it }
            val error = result.exceptionOrNull() ?: IOException("下载失败")
            last = error
            currentCoroutineContext().ensureActive()
            if (error is HttpRejectedException && error.code in 400..499) break
            if (attempt < DOWNLOAD_ATTEMPTS) {
                // 半截内容不能当下一轮的起点：覆盖写之前先清掉，失败也只脏这一个临时档。
                target.delete()
                delay(RETRY_BACKOFF_MS * attempt)
            }
        }
        throw last ?: IOException("下载失败")
    }

    /** 下载段的临时档：应用私有缓存，永远可写，不需要任何权限。 */
    private fun tempDownloadFile(context: Context): File {
        val dir = File(context.cacheDir, TEMP_DIR).apply { if (!exists()) mkdirs() }
        return File(dir, "dl-${System.nanoTime()}.bin")
    }

    /**
     * @param force 强制重新下载：true 时**跳过台账命中**，原图照取、照落一份新的。
     *   仅跳过"已有就不下"这一道闸；成功后的 `ledger.remember` 照常执行，
     *   新落点会顶掉台账里那条旧记录，后续普通下载指向的也是这份新的。
     *   重名由 [GallerySaveTarget.uniqueName] 让位（`名字 (1).jpg`），不会覆盖用户手上的旧文件。
     */
    suspend fun save(
        context: Context,
        post: GalleryPost,
        title: String? = null,
        userId: Long? = null,
        artistName: String? = null,
        force: Boolean = false,
    ): Result<Saved> = withContext(Dispatchers.IO) {
        runCatching {
            // 本机已有这一张：直接交回旧落点，连原图请求和画师解析都不发。
            // 台账命中会验盘，用户把文件删了就落空、照常重下（见 GalleryDownloadLedger 头注）。
            // force 是画廊收藏多选条「长按重新下载」那条路：连查都不查，否则这一道会把
            // GalleryDownloadManager 那边的 force 悄悄抵消掉 —— 两道闸必须一起让开。
            val ledger = GalleryDownloadLedger(
                AndroidKeyValueStore(context, GalleryDownloadLedger.STORE_NAME)
            )
            if (!force) {
                ledger.lookup(post) { path -> runCatching { File(path).length() }.getOrDefault(0L) }
                    ?.let { return@runCatching Saved(it.path, it.bytes) }
            }

            val url = resolveDownloadUrl(context, post)
            val mime = mimeOf(post)
            val prefs = VeneraPreferences.getInstance(context)
            val dir = if (post.site == GallerySite.PIXIV) {
                val customPixivDir = prefs.pixivDownloadPath.value
                if (customPixivDir.isNotBlank()) File(customPixivDir)
                else File(ComicStorageRoot.resolve(context), "Pixiv")
            } else {
                GallerySaveTarget.directory(context)
            }
            // 先做权限前置检查，避免已经配置过公共 Download 目录的用户在无权限时
            // 仍然先下载完整原图，最后才在 File 回落阶段失败。授权页由保存层统一拉起，
            // 因此画廊首页、收藏、Pixiv 和历史导出都能覆盖到。
            ensureSharedDirectoryAccess(context, dir)

            val wanted = if (post.site == GallerySite.PIXIV) {
                val formatTpl = prefs.pixivSaveFormat.value
                val ext = post.fileExt.ifBlank { "jpg" }
                val effectiveTitle = title?.takeIf { it.isNotBlank() } ?: ""
                val effectiveArtist = artistName?.takeIf { it.isNotBlank() } ?: post.author
                PixivSaveFormatHelper.format(
                    template = formatTpl,
                    illustId = post.id,
                    part = post.pageOrdinal ?: 0,
                    title = effectiveTitle,
                    userId = userId,
                    artistName = effectiveArtist,
                    ext = ext,
                )
            } else {
                val formatTpl = prefs.gallerySaveFormat.value
                val stamp = LocalDateTime.now().format(TIMESTAMP)
                val ext = post.fileExt.ifBlank { "jpg" }
                val artist = artistName?.takeIf { it.isNotBlank() } ?: resolveBooruArtist(context, post)
                GallerySaveFormatHelper.format(
                    template = formatTpl,
                    post = post,
                    artistName = artist,
                    timestamp = stamp,
                    ext = ext,
                )
            }

            val name = GallerySaveTarget.uniqueName(dir, wanted)
            val temp = tempDownloadFile(context)
            try {
                val written = downloadWithRetry(context, url, temp)
                val path = saveToAlbum(context, dir, name, mime, temp)
                    ?: saveToFile(context, dir, name, mime, temp)
                Saved(path, written).also { ledger.remember(post, it.path, written) }
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * 把一张**画出来的位图**（水彩画作）存进相册。
     *
     * 与 [save] 的分工：[save] 落的是站方原档字节（不解码不重编码），
     * 这一个落的是我们自己生成的 PNG —— 位图没有"原档字节"可存，只能编码。
     * 落点、命名、两条写入路径与 [save] 完全同一套（[GallerySaveTarget] +
     * MediaStore 优先 / 直写兜底），不另起第二套口径。
     *
     * PNG 而不是 JPEG：画作有纸色平 staff 区与大量淡彩渐层，JPEG 的 8×8 块效应
     * 会把纸的尿点变成一圈圈脏斑；无损才保得住"画"的观感。
     *
     * @param name 调用方给的文件名（含扩展名），重名由我们按 `name (1).png` 让位。
     */
    suspend fun saveArtwork(context: Context, bitmap: Bitmap, name: String): Result<Saved> =
        withContext(Dispatchers.IO) {
            runCatching {
                // 编码也落到临时档：下面两条写入路径吃的都是 File，不另开一份「吃 ByteArray」的分支。
                val temp = tempDownloadFile(context)
                try {
                    val bytes = temp.outputStream().use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            throw IOException("这张画编码不出 PNG")
                        }
                        temp.length()
                    }
                    val dir = GallerySaveTarget.directory(context)
                    // 重名由我们先处理掉（`name (1).png`），与 [save] 同一条理由：
                    // MediaStore 自己改完的名只能再查一次才拿得到，"存到哪了"会变成猜的话。
                    val unique = GallerySaveTarget.uniqueName(dir, name)
                    val path = saveToAlbum(context, dir, unique, "image/png", temp)
                        ?: saveToFile(context, dir, unique, "image/png", temp)
                    Saved(path, bytes)
                } finally {
                    temp.delete()
                }
            }
        }

    /**
     * 走 MediaStore。**任何一步走不通都返回 null** 交由调用方直写文件：
     * - 落点换算不出相对路径、插入返回 null / 抛参数错 —— 老的回落条件；
     *   `RELATIVE_PATH=图片` 的顶级目录不在 MediaProvider 认的名册里，插入即被拒；
     *   还有 ROM 对 pending 写入报 EPERM）—— 从前这条照原样抛错，结果整次保存就死在
     *   「相册不收、直写又没试」的半路上。
     * 失败时先清掉占位行再回落，不会留下 0 字节坏图，也不会写出两份。
     *
     * 正文从 [source] **流式**复制进去：26 MB 的原片不再整份过内存。
     */
    private fun saveToAlbum(
        context: Context,
        dir: File,
        name: String,
        mime: String,
        source: File,
    ): String? {
        val relative = GallerySaveTarget.mediaStoreRelativePath(dir) ?: return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (mime.startsWith("video/")) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri: Uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { it.copyTo(out, COPY_BUFFER_BYTES) }
            } ?: throw IOException("打不开相册的写入流")
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            File(dir, name).absolutePath
        } catch (e: Exception) {
            // 半途失败清掉占位记录（否则相册里留一张 0 字节的"坏图"），回落直写。
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    /**
     * 直写文件兜底。目录建不出来或写不进去就如实抛错，不换地方藏。
     *
     * 权限那道闸只在**落点真的在共享外部存储**时才问（[GallerySaveTarget.needsAllFilesAccess]）：
     * 写应用私有目录（默认那一档）本来就不需要「所有文件访问」，从前无条件卡着，
     * 等于把"什么都没改"的用户挡在门外。
     *
     * 先写 `<名字>.part` 再 `renameTo`：同目录内的 rename 是原子的，
     * 半途失败（断网、空间满、进程被杀）只会留下一个 `.part`，不会让相册里多一张打不开的图。
     */
    private fun saveToFile(
        context: Context,
        dir: File,
        name: String,
        mime: String,
        source: File,
    ): String {
        if (GallerySaveTarget.needsAllFilesAccess(context, dir) && !Environment.isExternalStorageManager()) {
            throw IOException(
                "没有「所有文件访问」权限，写不进 ${dir.absolutePath}；去系统设置授权，或在画廊设置里恢复默认下载目录"
            )
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("目标目录建不出来：${dir.absolutePath}")
        }
        val file = File(dir, name)
        val part = File(dir, "$name.part")
        try {
            source.inputStream().use { input ->
                part.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
            }
            if (!part.renameTo(file)) throw IOException("写不进 ${file.absolutePath}")
        } finally {
            part.delete()
        }
        // 尽力通知媒体库（`.nomedia` 之下会被忽略，成功与否都不影响"文件已落盘"这个事实）。
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
        }
        return file.absolutePath
    }

    /** 公共存储目录必须先取得「所有文件访问」；系统页只拉起一次，避免批量下载叠开多个页面。 */
    private suspend fun ensureSharedDirectoryAccess(context: Context, dir: File) {
        if (!GallerySaveTarget.needsAllFilesAccess(context, dir) || Environment.isExternalStorageManager()) return
        withContext(Dispatchers.Main.immediate) {
            GallerySaveTarget.openAllFilesSettings(context)
        }
        throw IOException(
            "没有「所有文件访问」权限，已打开系统授权页；授权后请重试下载"
        )
    }

    /**
     * MIME 按**站方给的扩展名**映射。
     *
     * 未知扩展名退回 `application/octet-stream` 而不是猜一个 `image/jpeg`：
     * MediaStore 会照我们声明的类型记账，报错的类型就是相册里一张打不开的"图"。
     */
    internal fun mimeOf(post: GalleryPost): String = when (post.fileExt.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        else -> "application/octet-stream"
    }

    /** 下载临时档所在的缓存子目录（不进 `file_paths.xml`，不对外暴露）。 */
    private const val TEMP_DIR = "gallery_dl"
}

/**
 * 下载落点：画廊设置里另设的目录，没设时是**本地漫画存储根 + `图库`**。
 *
 * 只做路径换算与建目录，不碰字节 —— 落地点与"怎么写进去"（MediaStore / File）
 * 是两件事，混在一起就会出现"为了用 MediaStore 而偷偷改目录"。
 */
internal object GallerySaveTarget {

    @Volatile
    private var lastPermissionSettingsLaunchAt: Long = 0L

    const val DIR_NAME = "图库"

    /**
     * 落点。
     *
     * 优先用户为画廊**另设**的目录（画廊设置 → 下载 → 下载目录）；没设时沿用
     * 「本地漫画存储根 + `图库`」—— 不设第二份默认值，否则改了漫画根这边会悄悄不跟。
     */
    fun directory(context: Context): File {
        val custom = VeneraPreferences.getInstance(context).galleryDownloadPath.value
        if (custom.isNotBlank()) return File(custom)
        return File(ComicStorageRoot.resolve(context), DIR_NAME)
    }

    /**
     * 目录换成 MediaStore 的 `RELATIVE_PATH`（形如 `Download/漫画/图库`）。
     *
     * **只在主外部存储下才返回非空**：外置卡的相对路径属于另一个 volume，
     * 拿 `VOLUME_EXTERNAL_PRIMARY` 去写它会落到内置卡的某个同名字段上 —— 那是"存了但不在你要的地方"。
     * 绑定挂载下设 `/storage/emulated/0` 与 `/mnt/...` 两种形态都存在，两种都比一次。
     */
    fun mediaStoreRelativePath(dir: File): String? {
        val root = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull() ?: return null
        val candidates = listOf(dir.absolutePath, runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath))
        for (path in candidates.distinct()) {
            if (path != root && !path.startsWith(root + File.separator)) continue
            val relative = path.removePrefix(root).trim(File.separatorChar)
            if (relative.isEmpty()) continue
            return relative
        }
        return null
    }

    /**
     * 这个落点要不要「所有文件访问」。
     *
     * 判据只有一条：**它是不是共享外部存储上的目录**。
     * - 应用私有目录（`files/downloads/图库`、`cacheDir`、`Android/data/<pkg>/…`）永远不需要；
     *   分区存储起，自己的目录自己随便写。
     * - 主存储与外置卷上的普通目录才需要 —— 那是"别人的地方"。
     *
     * 从前这里不区分，一律拿 `isExternalStorageManager()` 卡着：
     * 默认落点（私有目录）因此**一张都存不下来**，而报错指向一个跟它无关的开关。
     * 在拿不到这个权限的容器环境（鸿蒙的安卓兼容层）里，那等于画廊下载全灭。
     */
    fun needsAllFilesAccess(context: Context, dir: File): Boolean {
        val appPrivate = buildList {
            add(context.filesDir)
            add(context.cacheDir)
            runCatching { add(context.noBackupFilesDir) }
            context.getExternalFilesDirs(null).orEmpty().filterNotNull().forEach { add(it) }
        }
        return needsAllFilesAccessFor(
            target = pathForms(dir),
            appPrivateRoots = appPrivate.flatMap(::pathForms),
            sharedRoots = sharedStorageRoots(context),
        )
    }

    /** 打开本应用的「所有文件访问」页；定制 ROM 不支持包名页时退到总列表。 */
    fun openAllFilesSettings(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPermissionSettingsLaunchAt < 1500L) return
        lastPermissionSettingsLaunchAt = now
        val byPackage = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        val listOnly = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        val opened = listOf(byPackage, listOnly).any { intent ->
            runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
        if (!opened) {
            throw IOException(
                "打不开系统授权页，请在设置 → 应用 → 特殊应用权限 → 所有文件访问中打开"
            )
        }
    }

    /**
     * 纯函数版本（只吃路径，可脱离 Android 单测）。
     *
     * 顺序是有意的：**先判私有**再判共享 —— 应用的外部私有目录本身就在共享存储根之下，
     * 反过来判会把它当成"别人的地方"。
     */
    internal fun needsAllFilesAccessFor(
        target: List<String>,
        appPrivateRoots: List<String>,
        sharedRoots: List<String>,
    ): Boolean {
        if (target.any { t -> appPrivateRoots.any { root -> isUnder(root, t) } }) return false
        return target.any { t -> sharedRoots.any { root -> isUnder(root, t) } }
    }

    /** 主存储根 + 各外置卷根（由应用的外部私有目录反推卷根）。 */
    private fun sharedStorageRoots(context: Context): List<String> {
        val roots = linkedSetOf<String>()
        runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrNull()
            ?.let(roots::add)
        context.getExternalFilesDirs(null).orEmpty().filterNotNull().forEach { appDir ->
            // `/storage/XXXX-XXXX/Android/data/<pkg>/files` → `/storage/XXXX-XXXX`
            appDir.absolutePath.substringBefore("/Android/").takeIf { it.isNotBlank() }?.let(roots::add)
        }
        return roots.toList()
    }

    /** 绝对路径与规范化路径两种形态（绑定挂载下二者不同，只比一种会误判）。 */
    private fun pathForms(file: File): List<String> =
        listOf(file.absolutePath, runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)).distinct()

    /**
     * 前缀判定。**写死 `'/'` 而不是 `File.separatorChar`**：这些是 Android 的绝对路径，
     * 分隔符恒为 `/`；用 `File.separatorChar` 会让这段判据在 Windows 上跑的 JVM 单测里
     * 把每一条都判成"不在根之下"（宿主是 `\`），于是一整类权限判定在测试里假通过。
     */
    private fun isUnder(root: String, path: String): Boolean {
        val normalized = root.trimEnd('/')
        return path == normalized || path.startsWith("$normalized/")
    }

    /** 重名时按 `名字 (1).jpg` 让位，与 MediaStore 自己的命名习惯一致。 */
    fun uniqueName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        var index = 1
        while (true) {
            val candidate = "$base ($index)$suffix"
            if (!File(dir, candidate).exists()) return candidate
            index++
        }
    }
}

private val TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
