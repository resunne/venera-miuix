package com.venera.compose.gallery

import com.venera.compose.gallery.domain.GalleryFavoriteSwipe
import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 大图页「上滑 = 收藏并下载」的判据与接线。
 *
 * 这一划与竖向下滑关闭共用一条轴，又与放大后的横向贴边翻页共处一层手势仲裁；
 * 纯判据管"什么才算上滑"，接线尺管"手势真的接到了与按钮同一份动作上"。
 */
class GalleryViewerSwipeUpTest {

    private fun codeLines(rel: String): List<String> {
        val file = File(RepoSources.appMain, rel)
        assertTrue("找不到 $rel，量具失效（根：${RepoSources.appMain.absolutePath}）", file.isFile)
        return file.readLines()
            .map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
    }

    // ── 纯判据 ──

    @Test
    fun `划够距离的竖向上滑才触发`() {
        assertTrue(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = -80f, minDistancePx = 72f,
                zoomed = false, canPanUp = false,
            ),
        )
        // 刚好到线也算；少一像素都不算（点图 / 手抖不该触发下载）。
        assertTrue(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = -72f, minDistancePx = 72f,
                zoomed = false, canPanUp = false,
            ),
        )
        assertFalse(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = -71f, minDistancePx = 72f,
                zoomed = false, canPanUp = false,
            ),
        )
    }

    @Test
    fun `下滑与横向滑动都不算上滑`() {
        assertFalse(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = 80f, minDistancePx = 72f,
                zoomed = false, canPanUp = false,
            ),
        )
        assertFalse(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 90f, dy = -80f, minDistancePx = 72f,
                zoomed = false, canPanUp = false,
            ),
        )
    }

    @Test
    fun `放大时先让图片往上平移贴顶才认手势`() {
        assertFalse(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = -120f, minDistancePx = 72f,
                zoomed = true, canPanUp = true,
            ),
        )
        assertTrue(
            GalleryFavoriteSwipe.shouldTrigger(
                dx = 0f, dy = -120f, minDistancePx = 72f,
                zoomed = true, canPanUp = false,
            ),
        )
    }

    // ── 接线尺 ──

    @Test
    fun `上滑接的是左下按钮同一份收藏并下载`() {
        val viewer = codeLines("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue("页面没有一份可共用的收藏并下载动作", viewer.any {
            it.contains("fun favoriteAndDownload(target: GalleryPost)")
        })
        assertTrue("左下按钮没走共用动作", viewer.any {
            it.contains("onFavoriteAndDownload = { favoriteAndDownload(target) }")
        })
        assertTrue("画面上滑没有接到共用动作", viewer.any {
            it.contains("if (!infoOpen && !dismissing) favoriteAndDownload(target)")
        })
        assertTrue("共用动作没在读存档后决定要不要下载", viewer.any {
            it.contains("if (!wasFavorite) download(target)")
        })
    }

    @Test
    fun `手势仲裁同时管住贴边翻页与上滑且下滑照旧放行`() {
        val viewer = codeLines("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue("缩放层没挂统一的手势仲裁", viewer.any {
            it.contains("detectViewerSwipes(zoomState, onPageSwipe, onSwipeUp)")
        })
        assertFalse("旧的只看横向的手势仲裁还留着", viewer.any {
            it.contains("detectZoomedPageSwipe(")
        })
        assertTrue("上滑判据没接进手势仲裁", viewer.any { it.contains("GalleryFavoriteSwipe.shouldTrigger(") })
        assertTrue("放大态平移余量没有单独判据", viewer.any { it.contains("private fun canPanUp(state: ZoomableState)") })
        assertTrue("下滑仍应交给关闭 / 平移", viewer.any { it.contains("if (totalY > 0f) break") })
        assertTrue("上滑没有在 Initial 段消费掉", viewer.any { it.contains("change.consume()") })
        assertTrue(
            "两种手势没有分开回调",
            viewer.any { it.contains("if (mode == 1) onPageSwipe(direction) else onSwipeUp()") },
        )
        assertEqualsOnSwipeUpParamCount(viewer)
    }

    private fun assertEqualsOnSwipeUpParamCount(viewer: List<String>) {
        // 三处：页 → 画面 → 手势仲裁；少一处就说明中途某一层把回调丢了。
        val count = viewer.count { it.contains("onSwipeUp: () -> Unit,") }
        assertTrue("上滑回调应逐页传到画面层（找到 $count 处，期望 3）", count == 3)
    }
}
