package com.venera.compose.gallery

import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * pixiv 作品页 ↔ 大图播放器的 hero 接线测试，钉两处接线约束：
 * 1. [GalleryFlyIn] 是进程内单例，去程起点（矩形 + 那一帧像素）只在点击那一刻由打开方递，
 *    且只有大图播放器会 `consume()`，作品页不读它；
 * 2. 一个作品的四页共用同一个 `uid`，画面框与返回程落点按 `uid` 存会四页互相覆盖，
 *    必须按逐页键（viewerKey）。
 */
class GalleryViewerHeroWiringTest {

    private val appMain = RepoSources.appMain

    /** 只留代码行 —— 注释里出现同一个标识符不算接线（KDoc 也会替不存在的实现说话）。 */
    private fun codeLines(rel: String): List<String> {
        val file = File(appMain, rel)
        assertTrue("找不到 $rel，量具失效（根：${appMain.absolutePath}）", file.isFile)
        return file.readLines().filterNot {
            val t = it.trim()
            t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
        }
    }

    private fun workScreen() = codeLines("com/venera/compose/gallery/ui/PixivWorkScreen.kt")
    private fun postScreen() = codeLines("com/venera/compose/gallery/ui/GalleryPostScreen.kt")
    private fun toolbar() = codeLines("com/venera/compose/gallery/ui/GalleryViewerToolbar.kt")

    /**
     * 去程起点：`GalleryFlyIn.capture` 必须**夹在**「写页轴」与「换 Activity」之间。
     *
     * 只钉"这一颗文件里出现过 capture"会被骗过去 —— 写在 `onOpenViewer` 之后就是"新窗口已经开了、
     * 起点才递进去"，屏上症状与没写一模一样（照旧拿旧矩形飞）。
     */
    @Test
    fun `点图那一刻重新截起点，顺序钉死`() {
        val lines = workScreen()
        val open = lines.indexOfFirst { it.contains("GalleryPageAxis.open(") }
        val launch = lines.indexOfFirst { it.contains("onOpenViewer(target.post.id)") }
        val captures = lines.withIndex().filter { (_, l) -> l.contains("GalleryFlyIn.capture(") }
        assertTrue("量具失效：找不到 GalleryPageAxis.open(", open >= 0)
        assertTrue("量具失效：找不到 onOpenViewer(target.post.id)", launch >= 0)
        assertEquals("作品页里截起点必须恰好一处（多一处就是第二处真相）", 1, captures.size)
        val (at, _) = captures.first()
        assertTrue(
            "去程起点没有夹在「写页轴」与「换 Activity」之间（capture 在第 ${at + 1} 行，" +
                "open 在第 ${open + 1} 行，launch 在第 ${launch + 1} 行）—— 播放器会拿上一跳留下的旧矩形飞",
            at in (open + 1) until launch,
        )
    }

    /** 量不到矩形那一档必须**清掉**交接件，而不是留着：宁可不飞，也不能飞错地方。 */
    @Test
    fun `量不到矩形时退回抬页而不是留着旧起点`() {
        val hit = workScreen().count { it.contains("else GalleryFlyIn.consume()") }
        assertEquals("capture 的失败分支要显式 consume（缺了就是拿上一跳的矩形飞）", 1, hit)
    }

    /** 返回程落点：回写与注销成对，缺一条就是"卡片回收后还往那儿飞"。 */
    @Test
    fun `返回程落点成对回写与注销`() {
        val lines = workScreen()
        val note = lines.count { it.contains("GalleryFlyIn.noteCardBounds(viewerKey") }
        val forget = lines.count { it.contains("GalleryFlyIn.forgetCardBounds(viewerKey") }
        assertEquals("回写落点恰好一处", 1, note)
        assertEquals("注销与回写成对", 1, forget)
    }

    /** 播放器两半（画面框与落点）用同一把逐页键，负向扫描一次列全。 */
    @Test
    fun `画面框与落点两半都按逐页键`() {
        val lines = postScreen()
        val stale = lines.mapIndexed { i, l -> "第 ${i + 1} 行：${l.trim()}" }
            .filter { it.contains("frameBounds[") && it.contains(".uid]") }
        assertTrue(
            "这些画面框仍按 uid 取，页轴四页会互相盖：\n" + stale.joinToString("\n"),
            stale.isEmpty(),
        )
        assertTrue(
            "返回程落点仍按 uid 查（cardBoundsOf）",
            lines.none { it.contains("cardBoundsOf(post.uid)") },
        )
        assertTrue("去程落点等的是这一页的键", lines.any { it.contains("frameBounds[initialViewerKey]") })
        assertTrue("返回程起点查当前页的键", lines.any { it.contains("frameBounds[post.viewerKey]") })
        assertTrue("返回程落点查同一把键", lines.any { it.contains("cardBoundsOf(post.viewerKey)") })
    }

    /**
     * 整屏档三面留白各自钉在同一枚判据上。
     * 钉"整格撤掉"而不是"高度变小"：把 padding 改成小一点的数照样编译，屏上仍是悬浮卡。
     */
    @Test
    fun `整屏档撤掉顶部留白且图片吃满宽度`() {
        val lines = postScreen()
        assertEquals(
            "顶部让开状态栏那一格必须整格不摆",
            1,
            lines.count { it.contains("if (!fullBleed) Spacer(modifier = Modifier.height(statusBarTop") },
        )
        assertTrue(
            "底部操作区已在布局流里，不该再留一块悬浮净空",
            lines.none { it.contains("Spacer(modifier = Modifier.height(maxOf(") },
        )
        assertTrue(
            "图片左右不再留白（展示面积最大化）",
            lines.none { it.contains("padding(horizontal = if (fullBleed)") },
        )
        assertTrue("整屏档的判据是页轴（不是入口姓什么）", lines.any { it.contains("val fullBleed = axis != null") })
    }

    /** 信息钮：页轴那一屏撤整格；形参必填，新调用点不许不说清。 */
    @Test
    fun `页轴那一屏不摆信息钮`() {
        assertEquals(
            "底栏调用点要交 showInfo = axis == null",
            1,
            postScreen().count { it.contains("showInfo = axis == null") },
        )
        assertTrue(
            "GalleryViewerToolbar 的 showInfo 必须是必填形参（带默认值 = 调用点可以不说清）",
            toolbar().any { it.trim() == "showInfo: Boolean," },
        )
        assertEquals("信息钮那一格只挂一处判据", 1, toolbar().count { it.contains("if (showInfo) {") })
    }

    /** 左下角常驻组合：返回/收藏并下载/下一页/上一页，与 dock 同一行，不跟 chrome 显隐。 */
    @Test
    fun `左下角常驻组合不跟 chrome 隐藏`() {
        val lines = postScreen()
        assertTrue("左下角常驻组合没接上", lines.any { it.contains("GalleryViewerEdgeControls(") })
        assertTrue("上一页没用圆角折线图标", lines.any { it.contains("imageVector = Icons.Rounded.ChevronLeft") })
        assertTrue("下一页没用圆角折线图标", lines.any { it.contains("imageVector = Icons.Rounded.ChevronRight") })
        assertTrue("上一页没有无障碍描述", lines.any { it.contains("contentDescription = \"上一页\"") })
        assertTrue("下一页没有无障碍描述", lines.any { it.contains("contentDescription = \"下一页\"") })
        // 用户要求调换位置：下一页排在上一页之前（都在左下角常驻组合里）。
        val nextAt = lines.indexOfFirst { it.contains("contentDescription = \"下一页\"") }
        val prevAt = lines.indexOfFirst { it.contains("contentDescription = \"上一页\"") }
        assertTrue("下一页没有排在上一页之前（位置没调换）", nextAt in 0 until prevAt)
        // ♥ 移到第二位：返回之后、两枚翻页钮之前。
        val backAt = lines.indexOfFirst { it.contains("GalleryViewerBackButton(") }
        val favAt = lines.indexOfFirst { it.contains("onClick = onFavoriteAndDownload") }
        assertTrue("收藏并下载没排在返回之后", backAt in 0 until favAt)
        assertTrue("收藏并下载没排在两枚翻页钮之前（应占第二位）", favAt in 0 until nextAt)
        // 只有左上角 AI 标记与底部 dock 两处跟 chrome 显隐；常驻组合不许再包一层。
        assertEquals("跟 chrome 显隐的浮层应当只剩两处（AI 标记 + 底部 dock）", 2, lines.count { it.contains("visible = showChrome && !zoomedIn") })
        assertTrue("页码已搬到左下角常驻行", lines.any { it.contains("GalleryViewerPageCounter(") })
        assertTrue(
            "底部 dock 不该再浮在图上（应住进底部操作区的布局流）",
            lines.none { it.contains("modifier = Modifier.align(Alignment.BottomEnd)") },
        )
        // dock 与左下常驻组合要同一行：两行各自的 Row 合并成一行，宽度不够时按档收紧按钮。
        assertTrue(
            "底栏没有按宽度挑档（两行结构会复辟）",
            lines.any { it.contains("val barButtonSize = when {") },
        )
        // 用户要求压低两条栏：宽屏按钮降到 28dp（pill 高 32dp），不再用 40/48 那一档。
        assertTrue(
            "两条栏没有压低（按钮应降到 28dp）",
            lines.any { it.contains("else -> 28.dp") },
        )
    }
}
