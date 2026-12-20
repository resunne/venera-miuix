package com.venera.compose.gallery

import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「重新下载」的判据只能在源码层钉住：两道"本机已有就不下"的闸分处两个文件，
 * 哪天有人只让开一道，按钮照样叫"重新下载"，实际上原图根本没重新取 ——
 * 这种静默回退编译器和运行时都管不到。
 */
class GalleryForceRedownloadWiringTest {

    private fun src(rel: String): String {
        val f = RepoSources.appMain.resolve(rel)
        assertTrue("找不到源文件：${f.absolutePath}", f.isFile)
        return f.readText()
    }

    /** ① force 必须同时越过队列的 COMPLETED 复用与存图台账的命中。 */
    @Test
    fun `强制重下让开队列与台账两道闸`() {
        val ports = src("com/venera/compose/gallery/data/GalleryPorts.kt")
        assertTrue(
            "队列契约没有 force 口，画廊收藏的多选条没法要求强制重下",
            ports.contains("force: Boolean = false"),
        )

        val manager = src("com/venera/compose/gallery/data/GalleryDownloadManager.kt")
        assertTrue(
            "队列仍在 force 时复用 COMPLETED 记录 —— 这一道没让开",
            manager.contains("val stillOnDisk = !force &&"),
        )
        assertTrue(
            "队列没把 force 交给存图件，下面那道台账还会把重下挡回去",
            manager.contains("force = force"),
        )

        val saver = src("com/venera/compose/gallery/data/GallerySaver.kt")
        assertTrue(
            "存图件仍在 force 时查台账 —— 「重新下载」会退化成交回旧落点",
            saver.contains("if (!force) {"),
        )
    }

    /** ② 多选条上点按 = 普通下载、长按 = 强制重下，且这枚按钮有可见的长按标识。 */
    @Test
    fun `画廊收藏多选条的点按与长按分别走普通与强制下载`() {
        val body = src("com/venera/compose/gallery/ui/GalleryFavoritesBody.kt")
        assertTrue(
            "「下载」点按没走普通下载",
            body.contains("onClick = { downloadSelected(force = false) }"),
        )
        assertTrue(
            "长按没走强制重下",
            body.contains("onLongClick = { downloadSelected(force = true) }"),
        )

        val bar = src("com/venera/compose/components/selection/VeneraMultiSelectBar.kt")
        assertTrue(
            "多选条动作没接长按手势",
            bar.contains("Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)"),
        )
        assertTrue(
            "给了长按却没有按钮上的可见符号标识 —— 用户只能靠猜",
            bar.contains("val hintIcon = if (onLongClick != null) longPressIcon else null"),
        )
        assertTrue(
            "「下载」没用循环箭头当长按标识",
            body.contains("longPressIcon = Icons.Outlined.Refresh"),
        )
    }

    /** ③ 大图页底栏那枚「下载」也接到同一条 force 路：点普通、长按重下，且 force 真传到队列。 */
    @Test
    fun `大图页下载钮的点按与长按分别走普通与强制下载`() {
        val toolbar = src("com/venera/compose/gallery/ui/GalleryViewerToolbar.kt")
        assertTrue(
            "底栏下载钮没接长按",
            toolbar.contains("onClick = onDownload") && toolbar.contains("onLongClick = onRedownload"),
        )
        assertTrue(
            "长按重下要在无障碍描述里说得出来",
            toolbar.contains("原样存进相册（长按重新下载）"),
        )

        val screen = src("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue(
            "长按回调没走 force = true",
            screen.contains("onRedownload = { download(target, force = true) }"),
        )
        assertTrue(
            "download() 没把 force 交给队列 —— 重下会退化成复用旧落点",
            screen.contains("force = force,"),
        )
    }

    /** ④ 可长按的钮都要有角标；记号必须是符号组件，不能在钮上写"长按"两个字。 */
    @Test
    fun `可长按的按钮都有符号记号`() {
        val toolbar = src("com/venera/compose/gallery/ui/GalleryViewerToolbar.kt")
        val hints = toolbar.lineSequence().count { it.contains("VeneraLongPressHint(") }
        assertEquals(
            "底栏里 下载 / 复制链接 / 连播 各要一枚记号（现在是 $hints 枚）",
            3,
            hints,
        )
        assertTrue(
            "底栏直接写了文字标识 —— 要的是不占地方的符号",
            toolbar.lineSequence().none { it.contains("Text(\"长按\")") },
        )
        val screen = src("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
        assertTrue(
            "左下角组合里的收藏钮也要有长按记号（书签加号 = 仅收藏）",
            screen.contains("VeneraLongPressHint(Icons.Outlined.BookmarkAdd)"),
        )
        assertTrue(
            "下载钮的长按记号没换成循环箭头（重下）",
            toolbar.contains("VeneraLongPressHint(Icons.Outlined.Refresh)"),
        )
        assertTrue(
            "复制钮的长按记号没换成分享图标",
            toolbar.contains("VeneraLongPressHint(Icons.Outlined.Share)"),
        )
        assertTrue(
            "连播钮的长按记号没换成速度表（调速度）",
            toolbar.contains("VeneraLongPressHint(Icons.Outlined.Speed)"),
        )

        val hint = src("com/venera/compose/components/venera/VeneraLongPressHint.kt")
        assertTrue(
            "记号组件必须由调用点传入代表功能的图标",
            hint.contains("imageVector: ImageVector"),
        )
        assertTrue(
            "记号组件不该再写死一根通用手指",
            !hint.contains("TouchApp"),
        )
    }
}
