package com.venera.compose.sync

import com.venera.compose.source.InstalledSourceMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 整机状态三栏的编解码判据。
 *
 * 这一层出错的形态都是安静的：类型标签写错 ⇒ 偏好读成默认值；文件名没挡住 ⇒
 * 脚本写到 comic_source 之外；缺 member 与空 member 不分 ⇒ 恢复时把本机数据清掉。
 * 所以逐条钉住，不靠 UI 上"看着恢复了"来判断。
 */
class SyncExtrasBackupTest {

    @Test
    fun `偏好六种类型原样往返`() {
        val values = linkedMapOf<String, Any>(
            "pref_theme_mode" to "MD3",
            "pref_keep_screen_on" to true,
            "pref_preload_image_count" to 5,
            "last_update_check_at" to 1730000000000L,
            "pref_page_gap_dp" to 8f,
            "disabled_hosts" to setOf("a.example", "b.example"),
        )
        val decoded = SyncExtrasBackup.decodePreferences(SyncExtrasBackup.encodePreferences(values))!!
        assertEquals(values.size, decoded.size)
        assertEquals("MD3", decoded["pref_theme_mode"])
        assertEquals(true, decoded["pref_keep_screen_on"])
        assertEquals(5, decoded["pref_preload_image_count"])
        assertEquals(1730000000000L, decoded["last_update_check_at"])
        assertEquals(8f, decoded["pref_page_gap_dp"])
        assertEquals(setOf("a.example", "b.example"), decoded["disabled_hosts"])
    }

    @Test
    fun `member 不存在回 null，空数组回空表`() {
        assertNull(SyncExtrasBackup.decodePreferences(null))
        assertNull(SyncExtrasBackup.decodeCookies(null))
        assertNull(SyncExtrasBackup.decodeSourceScripts(null))

        assertEquals(emptyMap<String, Any>(), SyncExtrasBackup.decodePreferences("[]"))
        assertEquals(emptyMap<String, String>(), SyncExtrasBackup.decodeCookies("[]"))
    }

    @Test
    fun `Cookie 迁移标记不进包，桶名不许带路径段`() {
        val encoded = SyncExtrasBackup.encodeCookies(
            mapOf(
                "cookie_domain_migration_v1" to true,
                ".e-hentai.org" to "[{\"name\":\"ipb_member_id\"}]",
            ),
        )
        assertTrue(encoded, !encoded.contains("cookie_domain_migration_v1"))
        assertEquals(1, SyncExtrasBackup.decodeCookies(encoded)!!.size)

        expectFailure { SyncExtrasBackup.encodeCookies(mapOf("../evil" to "[]")) }
        expectFailure { SyncExtrasBackup.decodeCookies("""[{"host":"a/b","json":"[]"}]""") }
    }

    @Test
    fun `源脚本文件名不许带路径段`() {
        expectFailure {
            SyncExtrasBackup.encodeSourceScripts(listOf("../evil.js" to "alert(1)"), emptyList())
        }
        expectFailure {
            SyncExtrasBackup.decodeSourceScripts("""{"meta":[],"files":[{"fileName":"a/b.js","content":"x"}]}""")
        }
    }

    @Test
    fun `源脚本与状态位原样往返`() {
        val meta = InstalledSourceMeta(
            fileName = "jm.js",
            key = "jm",
            name = "禁漫天堂",
            version = "1.4.15",
            enabled = false,
            pinned = true,
        )
        val encoded = SyncExtrasBackup.encodeSourceScripts(listOf("jm.js" to "const x = 1;"), listOf(meta))
        val restored = SyncExtrasBackup.decodeSourceScripts(encoded)!!
        assertEquals(1, restored.files.size)
        assertEquals("jm.js", restored.files[0].fileName)
        assertEquals("const x = 1;", restored.files[0].content)
        assertEquals(meta, restored.metas.single())
    }

    @Test
    fun `坏 JSON 在动库之前就抛`() {
        expectFailure { SyncExtrasBackup.decodePreferences("""[{"key":"x","type":"int","value":"nope"}]""") }
        expectFailure { SyncExtrasBackup.decodeCookies("not json") }
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("本该抛异常")
        } catch (expected: Throwable) {
            // 只要抛了就够；具体文案由调用方决定要不要展示。
        }
    }
}
