package com.venera.compose.feature

import com.venera.compose.testsupport.RepoSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主 Tab 的纯图标底栏与无页面名紧凑顶栏契约。 */
class MainTabCompactChromeTest {

    @Test
    fun `三种底栏都不再组合可见标签文字`() {
        for (rel in listOf(
            "com/venera/compose/components/VeneraDockedNavBar.kt",
            "com/venera/compose/components/VeneraFloatingNavBar.kt",
            "com/venera/compose/components/backdrop/NavTabContent.kt",
        )) {
            val source = RepoSources.appMain.resolve(rel).readText()
            assertFalse("$rel 仍在绘制 tab.title", source.contains("text = tab.title"))
            assertTrue("$rel 丢了图标的无障碍名称", source.contains("AnimatedNavIcon("))
        }
    }

    @Test
    fun `共享顶栏识别无标题模式并钉成单行高度`() {
        val source = RepoSources.appMain.resolve("com/venera/compose/components/venera/VeneraTopAppBar.kt").readText()
        assertTrue(source.contains("val pinCollapsedHeight = scrollProgressOverride != null && largeTitle.isEmpty() ||"))
        assertTrue(source.contains("(title.isEmpty() && largeTitle.isEmpty())"))
    }

    @Test
    fun `底栏各主界面都不再传页面名`() {
        for (rel in listOf(
            "com/venera/compose/feature/HomeScreen.kt",
            "com/venera/compose/feature/SearchScreen.kt",
            "com/venera/compose/feature/FavoritesScreen.kt",
            "com/venera/compose/feature/explore/UnifiedExploreScreen.kt",
            "com/venera/compose/feature/DownloadsLocalScreen.kt",
            "com/venera/compose/feature/CloudSyncRecordsScreen.kt",
            "com/venera/compose/gallery/ui/GalleryScreen.kt",
        )) {
            val source = RepoSources.appMain.resolve(rel).readText()
            val compactTitle = if (rel.endsWith("/SearchScreen.kt")) {
                "title = if (showSegment) \"\" else \"搜索\""
            } else {
                "title = \"\""
            }
            assertTrue("$rel 未接入无标题顶栏", source.contains(compactTitle))
        }
    }
}
