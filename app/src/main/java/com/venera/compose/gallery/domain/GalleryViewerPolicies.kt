package com.venera.compose.gallery.domain

import kotlin.math.abs

/**
 *
 * 三条放一个文件是因为它们是**同一屏上的三个行为**（音量键、连播、预加载），而不是一堆无关的小工具：
 * 读这一个文件就能答"这一屏会不会自己动、动之前问谁"。设置页只负责摆档位，一律不自己算。
 */

/** 音量键翻页的目标页；`null` = 这一笔按键我们不吃（交回系统 = 还是音量条）。 */
object GalleryVolumeKeys {
    fun targetPage(
        enabled: Boolean,
        isVolumeDown: Boolean,
        currentPage: Int,
        pageCount: Int,
    ): Int? {
        if (!enabled || pageCount <= 0) return null
        val next = if (isVolumeDown) currentPage + 1 else currentPage - 1
        // 端点不循环、不弹回：阅读器到章末可以跨章，画廊没有"下一章"，到底就是到底
        // （与 GalleryAutoPlay 同一条"到底停"口径，两处不一致就会被读成其中一处坏了）。
        return if (next in 0 until pageCount) next else null
    }
}

/**
 * 大图页**上滑 = 收藏并下载**的手势判据。
 *
 * 与竖向下滑关闭共用一条轴，所以判据必须把两者分开：只认向上、且竖向占主导的一划。
 * 放大态还要再看一眼 telephoto 的平移余量 —— 图还能往上挪时，那一划属于"看细节"，
 * 只有贴到上边界才认成手势（与横向贴边翻页同一条道理）。
 */
object GalleryFavoriteSwipe {
    fun shouldTrigger(
        dx: Float,
        dy: Float,
        /** 触发所需的向上位移（px）；比 touchSlop 大，避免点图时误触发下载。 */
        minDistancePx: Float,
        zoomed: Boolean,
        /** 放大态内容还能不能继续往上平移。未量出尺寸时传 true（先让给平移）。 */
        canPanUp: Boolean,
    ): Boolean {
        if (dy > -minDistancePx) return false
        if (abs(dy) <= abs(dx)) return false
        if (zoomed && canPanUp) return false
        return true
    }
}

/** 大图页自动连播：该不该走下一张。 */
object GalleryAutoPlay {
    fun shouldAdvance(
        seconds: Int,
        infoOpen: Boolean,
        isVideo: Boolean,
        zoomed: Boolean,
        currentPage: Int,
        pageCount: Int,
    ): Boolean {
        if (seconds <= 0) return false
        // 弹层开着 / 正在缩放 = 人正在操作这一张，自动翻走就是抢操作。
        if (infoOpen || zoomed) return false
        if (isVideo) return false
        return currentPage < pageCount - 1
    }
}

/**
 * 智能预加载的三档。
 *
 * `OFF` 的真实含义要说清：它关的是**我们主动预取的那批 + 邻居预组合**，
 * 不等于"没有网络流量" —— 当前页自己的 fast/large/file 三档照旧按现状发。
 */
enum class GalleryPreloadMode { OFF, NEXT, BOTH_TWO }

object GalleryPreload {

    /** `HorizontalPager.beyondViewportPageCount` 该给几。这个参数是**对称**的（没有"只向前"那一说）。 */
    fun beyondPages(mode: GalleryPreloadMode): Int = when (mode) {
        GalleryPreloadMode.OFF -> 0
        GalleryPreloadMode.NEXT -> 1
        GalleryPreloadMode.BOTH_TWO -> 2
    }

    /** 主动预取哪几页：不含当前页、夹在列表范围内、近的先来（同距离时向前，因为人多半往后翻）。 */
    fun plan(mode: GalleryPreloadMode, currentPage: Int, pageCount: Int): List<Int> {
        val span = when (mode) {
            GalleryPreloadMode.OFF -> return emptyList()
            GalleryPreloadMode.NEXT -> 1
            GalleryPreloadMode.BOTH_TWO -> 2
        }
        val from = if (mode == GalleryPreloadMode.NEXT) currentPage + 1 else currentPage - span
        val to = currentPage + span
        return (from..to)
            .filter { it != currentPage && it in 0 until pageCount }
            .sortedWith(compareBy({ abs(it - currentPage) }, { if (it > currentPage) 0 else 1 }))
    }
}
