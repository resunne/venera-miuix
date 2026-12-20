package com.venera.compose.gallery.domain

import com.venera.compose.data.platform.KeyValueStore
import com.venera.compose.gallery.data.GalleryPost
import com.venera.compose.gallery.data.GallerySite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「本机已有这一张就不再下载」台账的尺子。
 *
 * 钉的是三条会让这个功能悄悄失效的漂：
 * ① 身份键必须与下载队列那颗逐字同形（否则队列说没下过、盘上却有一张）；
 * ② 命中之后必须验盘（用户删了文件还跳过，比重复下载更难解释）；
 * ③ 验不过要就地清掉陈旧键，不能让它每次都占着位置。
 */
class GalleryDownloadLedgerTest {

    private fun store() = object : KeyValueStore {
        private val map = linkedMapOf<String, Any?>()
        override fun getString(k: String, d: String?) = map[k] as? String ?: d
        override fun getBoolean(k: String, d: Boolean) = map[k] as? Boolean ?: d
        override fun getInt(k: String, d: Int) = map[k] as? Int ?: d
        override fun getLong(k: String, d: Long) = map[k] as? Long ?: d
        override fun getFloat(k: String, d: Float) = map[k] as? Float ?: d
        override fun getStringSet(k: String) = @Suppress("UNCHECKED_CAST") (map[k] as? Set<String> ?: emptySet())
        override fun put(k: String, v: Any?) { if (v == null) map.remove(k) else map[k] = v }
        override fun remove(k: String) { map.remove(k) }
        override fun clear() { map.clear() }
        override fun keys() = map.keys.toSet()
        val raw get() = map.toMap()
    }

    private fun post(
        id: Long = 123L,
        page: Int? = null,
        site: GallerySite = GallerySite.YANDERE,
    ) = GalleryPost(site = site, id = id, pageOrdinal = page)

    @Test
    fun `身份键逐字沿用队列那颗的站点 帖号 页序`() {
        assertEquals("yandere-123--1", GalleryDownloadLedger.key(post()))
        assertEquals("pixiv-999-2", GalleryDownloadLedger.key(post(id = 999L, page = 2, site = GallerySite.PIXIV)))
    }

    @Test
    fun `没记过就是没下过`() {
        val ledger = GalleryDownloadLedger(store())
        assertNull("空台账不该拦下任何下载", ledger.lookup(post()) { 4096L })
    }

    @Test
    fun `记过且文件还在就直接命中`() {
        val s = store()
        val ledger = GalleryDownloadLedger(s)
        ledger.remember(post(), "/图库/yandere-123.jpg", 4096L)

        val hit = checkNotNull(ledger.lookup(post()) { path ->
            assertEquals("验的正是记下的那条路径", "/图库/yandere-123.jpg", path)
            4096L
        }) { "盘上有文件就该命中" }
        assertEquals("/图库/yandere-123.jpg", hit.path)
        assertEquals(4096L, hit.bytes)
    }

    @Test
    fun `文件被删掉就作废重下且清掉那条陈旧键`() {
        val s = store()
        val ledger = GalleryDownloadLedger(s)
        ledger.remember(post(), "/图库/yandere-123.jpg", 4096L)

        assertNull("盘上没了就不能再拦", ledger.lookup(post()) { 0L })
        assertNull("陈旧键要就地清掉，不许每次都占着", s.raw[GalleryDownloadLedger.key(post())])

        // 清掉之后再下一次、记上，又能正常命中 —— 这条链断了用户就永远下不回来。
        ledger.remember(post(), "/图库/yandere-123.jpg", 4096L)
        assertNotNull(ledger.lookup(post()) { 4096L })
    }

    @Test
    fun `值坏掉也当没下过而不是命中一份读不出的记录`() {
        val s = store()
        val ledger = GalleryDownloadLedger(s)
        s.put(GalleryDownloadLedger.key(post()), "这不是台账值")
        assertNull(ledger.lookup(post()) { 4096L })
        assertNull(s.raw[GalleryDownloadLedger.key(post())])
    }

    @Test
    fun `多图页各算一张不能互相顶掉`() {
        val ledger = GalleryDownloadLedger(store())
        val p2 = post(page = 2)
        val p5 = post(page = 5)
        ledger.remember(p2, "/图库/x-p2.jpg", 10L)

        assertNull("第 5 页不该被第 2 页的台账顶住", ledger.lookup(p5) { 10L })
        assertNotNull(ledger.lookup(p2) { 10L })
    }

    @Test
    fun `编码解码是往返的且路径里有竖线也认得出`() {
        val entry = GalleryDownloadLedger.Entry("C:\\图库|yandere-123.jpg", 999L)
        val decoded = checkNotNull(GalleryDownloadLedger.decode(GalleryDownloadLedger.encode(entry.path, entry.bytes)))
        assertEquals(entry.path, decoded.path)
        assertEquals(entry.bytes, decoded.bytes)
    }
}
