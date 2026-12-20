package com.venera.compose.gallery

import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.gallery.data.GallerySite
import com.venera.compose.gallery.ui.GalleryViewerLoadMore
import com.venera.compose.gallery.ui.GalleryViewerQueue
import com.venera.compose.gallery.ui.appendViewerPages
import com.venera.compose.gallery.ui.shouldRequestViewerLoadMore
import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 大图页翻到墙尾续页的判据与接线。
 *
 * 用户口径：大图页不断向左滑到最后一页时要自动触发画廊瀑布流取下一页，
 * 取回来以后能继续左滑看到新的一页，而不是停在旧墙尾上滑不动。
 */
class GalleryViewerLoadMoreTest {

    private fun post(site: GallerySite, id: Long) = GalleryPost(site = site, id = id)

    private fun codeLines(rel: String): List<String> {
        val file = File(RepoSources.appMain, rel)
        assertTrue("找不到 $rel，量具失效（根：${RepoSources.appMain.absolutePath}）", file.isFile)
        return file.readLines()
            .map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
    }

    // ── 纯判据 ──

    @Test
    fun `离墙尾还差一张时就该去续页`() {
        // 10 张的墙（下标 0..9）：提前一页，滑到第 9 张（index 8）就发续页，到 index 9 时已经接上。
        assertFalse(shouldRequestViewerLoadMore(currentPage = 0, pageCount = 10))
        assertFalse(shouldRequestViewerLoadMore(currentPage = 7, pageCount = 10))
        assertTrue(shouldRequestViewerLoadMore(currentPage = 8, pageCount = 10))
        assertTrue(shouldRequestViewerLoadMore(currentPage = 9, pageCount = 10))
    }

    @Test
    fun `单张墙与空墙不会误触发`() {
        assertTrue(shouldRequestViewerLoadMore(currentPage = 0, pageCount = 1))
        assertFalse(shouldRequestViewerLoadMore(currentPage = 0, pageCount = 0))
        assertFalse(shouldRequestViewerLoadMore(currentPage = -1, pageCount = 0))
    }

    @Test
    fun `新页只追加没见过的且顺序不变`() {
        val current = listOf(post(GallerySite.YANDERE, 1), post(GallerySite.YANDERE, 2))
        val latest = listOf(
            post(GallerySite.YANDERE, 1),
            post(GallerySite.YANDERE, 2),
            post(GallerySite.YANDERE, 3),
            post(GallerySite.YANDERE, 4),
            post(GallerySite.YANDERE, 3),
        )
        val merged = appendViewerPages(current, latest)
        assertEquals(listOf(1L, 2L, 3L, 4L), merged.map { it.id })
    }

    @Test
    fun `没有新页时返回同一个列表实例`() {
        val current = listOf(post(GallerySite.YANDERE, 1))
        val same = appendViewerPages(current, listOf(post(GallerySite.YANDERE, 1)))
        assertSame(current, same)
        assertSame(current, appendViewerPages(current, emptyList()))
    }

    @Test
    fun `同一条作品的不同页按逐页键去重`() {
        val p0 = post(GallerySite.PIXIV, 9).copy(pageOrdinal = 0)
        val p1 = post(GallerySite.PIXIV, 9).copy(pageOrdinal = 1)
        val merged = appendViewerPages(listOf(p0), listOf(p0, p1))
        assertEquals(listOf(p0.viewerKey, p1.viewerKey), merged.map { it.viewerKey })
    }

    // ── 交接槽：新墙会清掉上一面墙的续页把手 ──

    @Test
    fun `续页把手只在当前这面墙有效`() {
        val source = GalleryViewerLoadMore(
            currentPosts = { emptyList() },
            canLoadMore = { true },
            requestMore = {},
        )
        GalleryViewerQueue.set(listOf(post(GallerySite.YANDERE, 1)))
        assertNull("只调 set 的墙不该继承上一面墙的续页把手", GalleryViewerQueue.loadMoreSource())

        GalleryViewerQueue.attachLoadMore(source)
        assertSame(source, GalleryViewerQueue.loadMoreSource())

        GalleryViewerQueue.set(listOf(post(GallerySite.GELBOORU, 2)))
        assertNull("换了一面墙之后旧把手必须作废", GalleryViewerQueue.loadMoreSource())
    }

    // ── 接线尺：大图页订阅宿主墙、翻到墙尾触发续页 ──

    @Test
    fun `大图页翻到墙尾会叫宿主墙续页并跟着长页数`() {
        val viewer = codeLines("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue("大图页没有取续页通道", viewer.any { it.contains("GalleryViewerQueue.loadMoreSource()") })
        assertTrue("没有按页尾位置触发续页", viewer.any {
            it.contains("shouldRequestViewerLoadMore(pagerState.currentPage, pages.size)")
        })
        assertTrue("触发时没调宿主的续页把手", viewer.any { it.contains("source.requestMore()") })
        assertTrue("没有订阅宿主墙的新列表", viewer.any { it.contains("snapshotFlow { source.currentPosts() }") })
        assertTrue("新页没有并进 pager 的 pages", viewer.any { it.contains("appendViewerPages(pages, latest)") })
        assertTrue("页数不是动态读 pages.size", viewer.any {
            it.contains("rememberPagerState(initialPage = initialIndex) { pages.size }")
        })
        assertTrue("放大后贴边继续左滑没有接翻页仲裁", viewer.any {
            it.contains("detectViewerSwipes(zoomState, onPageSwipe, onSwipeUp)")
        })
        assertTrue("贴边翻页没有按 pager 当前页换算目标页", viewer.any {
            it.contains("val target = pagerState.currentPage + delta")
        })
        assertTrue("贴边翻页没有用 animateScrollToPage 走同一套翻页", viewer.any {
            it.contains("scope.launch { pagerState.animateScrollToPage(target) }")
        })
    }

    @Test
    fun `大图翻页回传当前作品并在返回画廊后定位`() {
        val viewer = codeLines("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue("大图没有回传当前作品", viewer.any {
            it.contains("GalleryViewerQueue.reportViewedUid(uid)")
        })
        assertTrue("位置回传没有限制在已约定的来源墙", viewer.any {
            it.contains("if (wallLoadMore != null) GalleryViewerQueue.reportViewedUid(uid)")
        })

        val screen = codeLines("com/venera/compose/gallery/ui/GalleryScreen.kt")
        assertTrue("恢复前台时没有取回大图位置", screen.any {
            it.contains("viewerReturnUid = GalleryViewerQueue.consumeViewedUid()")
        })
        assertTrue("没有把作品 uid 换算成网格序号", screen.any { it.contains("viewerReturnItemIndex(") })
        assertTrue("搜索墙没有接返回定位", screen.any { it.contains("gridState.scrollToItem(target)") })
        assertTrue("首页主墙没有接返回定位", screen.any { it.contains("forYouGridState.scrollToItem(target)") })
        assertTrue("首页定位没有计入 header 与节头", screen.any {
            it.contains("leadingItemCount = if (searchGridActive) 0 else 1 + homeSections.size")
        })
    }

    @Test
    fun `画廊首页与搜索结果都把续页通道交给大图页`() {
        val screen = codeLines("com/venera/compose/gallery/ui/GalleryScreen.kt")
        assertEquals(
            "首页主墙与搜索结果两处都要挂续页通道",
            2,
            screen.count { it.contains("GalleryViewerQueue.attachLoadMore(") },
        )
        assertTrue("猜你喜欢续页没接 ViewModel", screen.any { it.contains("requestMore = { fvm.loadMore() }") })
        assertTrue("猜你喜欢新页没从原始状态过滤后取", screen.any { it.contains("currentPosts = { viewerWallPosts(fvm.posts) }") })
        assertTrue("搜索续页没接搜索 ViewModel", screen.any { it.contains("requestMore = { svm.runSearch(svm.page + 1) }") })
        assertTrue("搜索新页没从原始结果过滤后取", screen.any { it.contains("currentPosts = { viewerWallPosts(svm.results) }") })
        assertTrue("pixiv 推荐续页没接同一条取数路径", screen.any {
            it.contains("requestMore = { scope.launch { fetchPixivRecommendMore() } }")
        })
        assertTrue("pixiv 推荐新页没从原始状态取", screen.any {
            it.contains("currentPosts = { viewerWallPosts(pixivRecommend.map { it.post }) }")
        })
    }
}
