package com.venera.compose.gallery

import com.venera.compose.gallery.domain.GalleryForYouRefreshPolicy
import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「猜你喜欢那一屏要不要沿用上次取到的」的判据（批次 O）。
 *
 * ## 这一屏为什么会"每次进来都重新加载"
 *
 * 切 Tab 走 `popUpTo(startDestination){saveState=true}`，画廊那条条目是**被 pop 掉的** ——
 * `NavBackStackEntry` 的 KDoc 明写 pop 时 "ViewModels will be cleared"，而 `saveState`
 * 只救 `rememberSaveable`，救不了条目级 `viewModel()`。旧实现因此每次回来都换四颗新实例。
 * 现在四颗 VM 改挂 Activity（见本类末尾的接线尺），切 Tab 直接沿用同一份状态；
 * 这里的磁盘快照与日期判据继续负责**进程重建**后的恢复，两者不互相替代。
 *
 * ## 为什么判据要抽成纯对象
 *
 * VM 是 `AndroidViewModel`，本项目没有 Robolectric，测不到。而这里两条判据错了都**静默**：
 * - `canHydrate` 放宽到"有内容就行"→ 种子丢了也照铺，下一次「换一批」拿的是与屏上无关的新池子；
 * - `canHydrate` 收紧过头 / 空快照算数 → **一屏空的 + 门关着**，冷启动之后永远不再取，
 *   那是比"每次都刷新"更坏的一种假死。
 * 所以落在这里、配单测。
 */
class GalleryForYouRefreshPolicyTest {

    private val today = 20_726L

    // ── canHydrate：内容与推荐种子必须成对在场 ──

    @Test
    fun `有内容也有种子才算铺上了缓存`() {
        assertTrue(GalleryForYouRefreshPolicy.canHydrate(postCount = 40, seed = 1_700_000_000L))
    }

    @Test
    fun `空快照不许算铺上 —— 那会让门永远关着`() {
        // 这一条是"假死"的闸门：posts 为空却被认成已铺好，shouldAutoLoad 就恒 false，
        // 用户看到的是一屏空白而且怎么切都不再取。
        assertFalse("零内容不能算已铺好", GalleryForYouRefreshPolicy.canHydrate(postCount = 0, seed = 1L))
    }

    @Test
    fun `种子缺席时不许沿用`() {
        // 猜你喜欢的内容是按种子从两站原始池里重排出来的。种子丢了还沿用那一屏，
        // 下一次「换一批」换的就是一个与屏上那份无关的池子。
        assertFalse(GalleryForYouRefreshPolicy.canHydrate(postCount = 40, seed = null))
    }

    @Test
    fun `零与负的种子都不算有效值`() {
        // 种子是 System.currentTimeMillis()，0 只可能是"没存上"，不是"1970 年那一轮"。
        assertFalse(GalleryForYouRefreshPolicy.canHydrate(postCount = 40, seed = 0L))
        assertFalse(GalleryForYouRefreshPolicy.canHydrate(postCount = 40, seed = -1L))
    }

    // ── shouldAutoLoad：同日不取、跨天补拉、没铺上就取 ──

    @Test
    fun `铺上了缓存而且就是今天存的 不再联网`() {
        assertFalse(
            GalleryForYouRefreshPolicy.shouldAutoLoad(
                hydrated = true, cachedOnEpochDay = today, todayEpochDay = today,
            ),
        )
    }

    @Test
    fun `跨了天必须补拉`() {
        assertTrue(
            GalleryForYouRefreshPolicy.shouldAutoLoad(
                hydrated = true, cachedOnEpochDay = today - 1, todayEpochDay = today,
            ),
        )
    }

    @Test
    fun `没铺上缓存时一律要取 哪怕日期对得上`() {
        // 用户点了「换一批」会把两个标记一起清掉（与日榜 refresh() 同一对），
        // 这时候如果还看日期，就会把「换一批」变成假按钮。
        assertTrue(
            GalleryForYouRefreshPolicy.shouldAutoLoad(
                hydrated = false, cachedOnEpochDay = today, todayEpochDay = today,
            ),
        )
    }

    @Test
    fun `铺上了但日期缺席也要取`() {
        assertTrue(
            GalleryForYouRefreshPolicy.shouldAutoLoad(
                hydrated = true, cachedOnEpochDay = null, todayEpochDay = today,
            ),
        )
    }

    // ── 切主 Tab：保留同一个状态持有者，不依赖新实例再铺一遍缓存 ──

    private fun codeLines(rel: String): List<String> {
        val file = File(RepoSources.appMain, rel)
        assertTrue("找不到 $rel，量具失效", file.isFile)
        return file.readLines().map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
    }

    @Test
    fun `画廊四颗状态都挂Activity作用域且日榜二级页共享`() {
        val screen = codeLines("com/venera/compose/gallery/ui/GalleryScreen.kt")
        assertTrue("没有从宿主 Activity 取跨 Tab 的 ViewModelStoreOwner", screen.any {
            it.contains("context.findActivity() as? ComponentActivity")
        })
        assertEquals(
            "日榜、搜索、反搜、猜你喜欢四颗 VM 都必须跨 Tab 存活",
            4,
            screen.count { it.contains("viewModel(viewModelStoreOwner = galleryStateOwner)") },
        )

        val navigation = codeLines("com/venera/compose/feature/Navigation.kt")
        assertTrue("日榜二级页也必须共享 Activity 级 VM，不能另起一份重取", navigation.any {
            it.contains("val dailyOwner = remember(context) { context.findActivity() as? ComponentActivity }")
        })
        assertTrue(navigation.any { it.contains("viewModel(viewModelStoreOwner = dailyOwner)") })
    }

    @Test
    fun `首页与搜索都先恢复滚动位置再记录首帧`() {
        val screen = codeLines("com/venera/compose/gallery/ui/GalleryScreen.kt")
        assertTrue("首页缺少重建后的滚动恢复", screen.any {
            it.contains("if (target != null) forYouGridState.scrollToItem(target)")
        })
        assertTrue("首页恢复前仍会写入首帧 0", screen.any {
            it.contains("if (!restored || anchor == null) return@collect")
        })
        assertTrue("搜索没有从保留下来的 VM 恢复滚动位置", screen.any {
            it.contains("gridState.scrollToItem(svm.recordedScrollIndex())")
        })
        assertTrue("搜索恢复前仍会写入首帧 0", screen.any {
            it.contains("if (!wallActive || !restored) return@collect")
        })
    }

    @Test
    fun `切Tab不允许借切域名义回顶且首页深度由VM保存`() {
        val screen = codeLines("com/venera/compose/gallery/ui/GalleryScreen.kt")
        assertFalse("域没变也会在重组首帧回顶，刚恢复的进度会被再次清掉", screen.any {
            it.contains("LaunchedEffect(domain) { forYouGridState.scrollToItem(0) }")
        })
        assertTrue("真实切域入口缺少回顶", screen.any {
            it.contains("if (domain != picked) {")
        })
        assertTrue("首页恢复没有使用 Activity 级 VM 的内容锚", screen.any {
            it.contains("SavedWallDepth(fvm.wallDepthAnchor, fvm.wallDepthIndex)")
        })
        assertTrue("首页滚动记录没有写回 Activity 级 VM", screen.any {
            it.contains("fvm.wallDepthIndex = index")
        })

        val viewModel = codeLines("com/venera/compose/gallery/ui/GalleryForYouViewModel.kt")
        assertTrue(viewModel.any { it.contains("var wallDepthAnchor by mutableLongStateOf(-1L)") })
        assertTrue(viewModel.any { it.contains("var wallDepthIndex by mutableIntStateOf(0)") })
    }
}
