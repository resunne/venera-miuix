package com.venera.compose.gallery.ui

import com.venera.compose.gallery.data.GalleryPost

/**
 * 大图页翻到墙尾时的**续页通道** —— 把「下面那面瀑布流还能再取一页」这件事交给大图页。
 *
 * 为什么不让大图页自己重造一套取数：大图页只拿到打开那一刻的一份静态快照
 * （[GalleryViewerQueue] 交过来的 `List<GalleryPost>`），而"第几页、哪些站到底了、
 * 上一笔续页是不是刚失败"这些账全在画廊那一屏的 ViewModel / 状态里。让大图页去复制一份，
 * 就是两处各记一本账，迟早出现"网格已经到底、大图还在转"或反过来的假读数。
 *
 * 所以这里只递三枚只读/触发的把手，状态与判据仍归原来那一面墙：
 * - [currentPosts]：这面墙**此刻**摆出来的那批（已过屏蔽 / 分级过滤，顺序即屏上顺序）。
 *   读的是宿主 ViewModel 的 Compose 状态，大图页用 `snapshotFlow` 订阅它即可——
 *   宿主 Activity 停在大图页后面时不会重组，但快照状态的写入是全局的，订阅照样收得到。
 * - [canLoadMore]：现在还能不能再要一页（没到底、没在取、上一笔没失败）。
 * - [requestMore]：真发一笔续页。
 */
class GalleryViewerLoadMore(
    val currentPosts: () -> List<GalleryPost>,
    val canLoadMore: () -> Boolean,
    val requestMore: () -> Unit,
)

/**
 * 离墙尾还剩几张时就去要下一页。
 *
 * 提前一页而不是等真的翻到最后一张：续页要走一趟网络，等停在最后一张再发，
 * 用户左滑那一下只会撞到空白 —— 这正是"无法再查看下一页"的观感来源。
 */
internal const val VIEWER_LOAD_MORE_AHEAD = 1

/**
 * 大图页当前这一格是不是该触发续页了。
 *
 * 判据只吃位置与页数（纯函数，单测钉住）；"能不能要"由 [GalleryViewerLoadMore.canLoadMore] 另判 ——
 * 两件事分开，才不会把"到底了"写成"位置没到"。
 */
internal fun shouldRequestViewerLoadMore(
    currentPage: Int,
    pageCount: Int,
    ahead: Int = VIEWER_LOAD_MORE_AHEAD,
): Boolean = pageCount > 0 && currentPage >= pageCount - 1 - ahead

/**
 * 把宿主那面墙的最新列表并进大图页的 `pages`。
 *
 * 只**追加**没见过的页（按 [GalleryPost.viewerKey] 去重），不重排、不替换已经翻过的部分：
 * 大图页手里的顺序就是用户点开那一刻看到的顺序，宿主那边即使因为过滤 / 刷新改了列表，
 * 也不该让屏上正看着的这一张忽然换了位置。没有新页时原样返回同一个列表实例，
 * 调用方据此跳过状态写入（避免无意义的重组）。
 */
internal fun appendViewerPages(
    current: List<GalleryPost>,
    latest: List<GalleryPost>,
): List<GalleryPost> {
    if (latest.isEmpty()) return current
    val seen = current.mapTo(HashSet(current.size)) { it.viewerKey }
    val fresh = ArrayList<GalleryPost>()
    latest.forEach { post ->
        // 同一批最新列表里也可能有重复（站方翻页窗口会重叠）；这里一并挡掉。
        if (seen.add(post.viewerKey)) fresh += post
    }
    return if (fresh.isEmpty()) current else current + fresh
}
