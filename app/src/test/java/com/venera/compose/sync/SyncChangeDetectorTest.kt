package com.venera.compose.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 周期同步的"有没有变动"判据：内容相同必须同指纹，任一栏变了必须不同指纹。 */
class SyncChangeDetectorTest {

    @Test
    fun `内容相同则指纹稳定且一致`() {
        val a = listOf(
            "history.json" to """[{"id":"1"}]""",
            "favorites.json" to """[]""",
        )
        val b = listOf(
            "history.json" to """[{"id":"1"}]""",
            "favorites.json" to """[]""",
        )
        assertEquals(SyncChangeDetector.fingerprint(a), SyncChangeDetector.fingerprint(b))
    }

    @Test
    fun `任一栏内容变化则指纹变化`() {
        val base = listOf("history.json" to "[]", "favorites.json" to "[]")
        val changed = listOf("history.json" to "[]", "favorites.json" to """[{"id":"1"}]""")
        assertNotEquals(SyncChangeDetector.fingerprint(base), SyncChangeDetector.fingerprint(changed))
    }

    @Test
    fun `恰好拼起来相同也不会撞指纹`() {
        // 名字与正文之间、正文与正文之间有分隔符，不能因为字符串拼接顺序不同就撞。
        val a = listOf("ab" to "c")
        val b = listOf("a" to "bc")
        assertNotEquals(SyncChangeDetector.fingerprint(a), SyncChangeDetector.fingerprint(b))
    }

    @Test
    fun `配置口径变化则 scope 变化`() {
        val extras = BackupExtraOptions()
        val base = SyncChangeDetector.scopeOf("https://a", "/Venera/", SourceAccountMode.NONE, extras)
        assertEquals(
            base,
            SyncChangeDetector.scopeOf(" https://a ", "/Venera/", SourceAccountMode.NONE, extras),
        )
        assertNotEquals(
            base,
            SyncChangeDetector.scopeOf("https://b", "/Venera/", SourceAccountMode.NONE, extras),
        )
        assertNotEquals(
            base,
            SyncChangeDetector.scopeOf("https://a", "/Other/", SourceAccountMode.NONE, extras),
        )
        assertNotEquals(
            base,
            SyncChangeDetector.scopeOf("https://a", "/Venera/", SourceAccountMode.ALL, extras),
        )
        assertNotEquals(
            base,
            SyncChangeDetector.scopeOf(
                "https://a",
                "/Venera/",
                SourceAccountMode.NONE,
                extras.copy(includeCookies = true),
            ),
        )
        assertTrue(base.contains("\u0000"))
    }
}
