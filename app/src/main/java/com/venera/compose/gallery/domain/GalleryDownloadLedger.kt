package com.venera.compose.gallery.domain

import com.venera.compose.data.platform.KeyValueStore
import com.venera.compose.gallery.data.GalleryPost

/**
 * 画廊「本机已经有这一张就不再下载」的落盘台账。
 *
 * ## 为什么不按生成的文件名查盘
 *
 * 画廊的命名规则是用户可改的（Booru 那颗模板里允许 `{timestamp}`、Pixiv 那颗还会拼标题），
 * 同一条帖子两次下载算出来的名字未必一样 —— 按名字查盘会漏，然后照样把原图下一遍。
 * 所以判据落在**帖子的身份**上：`站 + 帖 id + 多图页序`，与下载队列的去重键同形，
 * 值记的是那一次真正落盘的绝对路径与字节数。
 *
 * ## 命中之后还要验一次盘
 *
 * 用户会自己删文件、换目录、清缓存。台账里那条路径若已经不在盘上（或只剩 0 字节），
 * 必须当场作废、让它重新下一次 —— 否则就变成「台账说有、盘上没有，而按钮永远跳过」，
 * 比重复下载更难解释。验盘只吃一个 `(path) -> bytes` 回调，纯判据，单测里能真跑。
 *
 * ## 两端怎么用
 *
 * 判据本身不碰任何平台 API，只吃 [KeyValueStore]：
 * - 安卓端喂 `AndroidKeyValueStore`，接在 `GallerySaver.save` 的入口；
 * - 桌面端那份存图件的命名是**固定档**（不含时间戳），名字天然是身份，
 *   因此直接按名字查盘即可，不另建一份台账（详见 `desktopSaveImageRun`）。
 *
 * 失败的那次绝不写台账：[remember] 只在落盘成功后由调用方触发。
 */
class GalleryDownloadLedger(private val store: KeyValueStore) {

    /**
     * 查一条**还有效**的记录。
     *
     * 陈旧记录（文件已被删 / 0 字节 / 值损坏）在这里就地清掉，返回 null 让调用方正常下载；
     * 不清的话它会每次都命中、每次都被验盘否掉，永远占着那条键。
     */
    fun lookup(post: GalleryPost, sizeOf: (String) -> Long): Entry? {
        val raw = store.getString(key(post), null) ?: return null
        val entry = decode(raw)
        if (entry == null || !onDisk(entry, sizeOf)) {
            forget(post)
            return null
        }
        return entry
    }

    /** 只在真正落盘成功之后记一笔。 */
    fun remember(post: GalleryPost, path: String, bytes: Long) {
        store.put(key(post), encode(path, bytes))
    }

    /** 主动忘掉一条：用于「强制重下」或删除已下载文件。 */
    fun forget(post: GalleryPost) {
        store.remove(key(post))
    }

    data class Entry(val path: String, val bytes: Long)

    companion object {
        /** prefs 名。与队列那份 `venera_gallery_downloads` 分开：那份管任务记录，这份管盘上的字节。 */
        const val STORE_NAME = "venera_gallery_downloaded"

        /**
         * 身份键：`站 + 帖 id + 多图页序`（无页序归到 -1，与多图站单页同格）。
         *
         * 与 `GalleryDownloadManager.dedupKeyOf` 逐字同形 —— 那里管队列里的 COMPLETED，
         * 这里管盘上的文件，两处若分叉，就会出现「队列说没下过、盘上却有一张」。
         */
        fun key(post: GalleryPost): String =
            "${post.site.routeKey}-${post.id}-${post.pageOrdinal ?: -1}"

        /** 值用 `字节数|绝对路径` 一行存下：只认第一个竖线作分隔，其后的都归路径，切不错。 */
        fun encode(path: String, bytes: Long): String = "$bytes|$path"

        fun decode(raw: String): Entry? {
            val cut = raw.indexOf('|')
            if (cut <= 0) return null
            val bytes = raw.substring(0, cut).toLongOrNull() ?: return null
            val path = raw.substring(cut + 1)
            if (path.isBlank()) return null
            return Entry(path, bytes)
        }

        /** 命中的那一关：文件在、且不是 0 字节。 */
        fun onDisk(entry: Entry, sizeOf: (String) -> Long): Boolean = sizeOf(entry.path) > 0L
    }
}
