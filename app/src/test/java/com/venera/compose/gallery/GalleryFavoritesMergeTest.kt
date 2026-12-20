package com.venera.compose.gallery

import com.venera.compose.data.platform.PathProvider
import com.venera.compose.gallery.data.GalleryFavorite
import com.venera.compose.gallery.data.GalleryFavoritesStore
import com.venera.compose.sync.GalleryBackupRows
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 画廊收藏「单独导入」的合并判据：与本机合并、按 uid 去重、不覆盖已有条目。
 *
 * 走的是导出/导入那条真实链：文件字节 → [GalleryBackupRows.decodeFavorites] →
 * [GalleryFavoritesStore.restore]。这里钉三件错了不会有人发现的事：
 * ① 同 uid 的旧条目连收藏时刻都不能被文件里的新时刻盖掉；
 * ② 同一个数字 id 在不同站是两张图，不能互相顶掉；
 * ③ 文件内部同 uid 的重复行只落一条。
 */
class GalleryFavoritesMergeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class TempPaths(root: File) : PathProvider {
        override val dataRoot: File = root
        override val cacheRoot: File = root
    }

    private fun favorite(
        siteKey: String = "yandere",
        id: Long = 1L,
        savedAt: Long = 1_000L,
        tags: String = "",
    ) = GalleryFavorite(siteKey = siteKey, id = id, savedAt = savedAt, tags = tags)

    /** 先落一份本机存档，再构造 store（构造期同步读一次，与线上冷启动一致）。 */
    private fun storeWithLocal(local: List<GalleryFavorite>): GalleryFavoritesStore {
        File(tmp.root, "gallery_favorites.json").writeText(GalleryBackupRows.encodeFavorites(local))
        return GalleryFavoritesStore(TempPaths(tmp.root))
    }

    @Test
    fun `合并时同 uid 保留本机原样，文件内的重复只算一条`() {
        val store = storeWithLocal(listOf(favorite(id = 10L, savedAt = 1_000L, tags = "local")))
        val incoming = listOf(
            favorite(id = 10L, savedAt = 9_999L, tags = "from-file"), // 本机已有，整条跳过
            favorite(id = 11L, savedAt = 2_000L, tags = "fresh"),     // 真正新增
            favorite(id = 11L, savedAt = 3_000L, tags = "fresh-dup"), // 文件内重复
        )

        val added = runBlocking { store.restore(incoming) }

        assertEquals(1, added)
        assertEquals(2, store.favorites.value.size)
        val kept = store.favorites.value.first { it.uid == "yandere:10" }
        assertEquals(1_000L, kept.savedAt)
        assertEquals("local", kept.tags)
        assertEquals("fresh", store.favorites.value.first { it.uid == "yandere:11" }.tags)
    }

    @Test
    fun `同号不同站不互相顶掉`() {
        val store = storeWithLocal(listOf(favorite(siteKey = "yandere", id = 77L)))
        val incoming = listOf(favorite(siteKey = "gelbooru", id = 77L, savedAt = 2_000L))

        val added = runBlocking { store.restore(incoming) }

        assertEquals(1, added)
        assertEquals(2, store.favorites.value.size)
        assertEquals(
            setOf("yandere:77", "gelbooru:77"),
            store.favorites.value.map { it.uid }.toSet(),
        )
    }

    @Test
    fun `解码摘掉坏行后同 uid 的重复行只落一条`() {
        val store = storeWithLocal(emptyList())
        val raw = GalleryBackupRows.encodeFavorites(
            listOf(
                favorite(id = 5L),
                favorite(id = 5L, savedAt = 2_000L),
                favorite(siteKey = "danbooru", id = 6L), // 站点键认不出，解码时摘掉
            ),
        )
        val incoming = GalleryBackupRows.decodeFavorites(raw)
        assertEquals(2, incoming.size)

        val added = runBlocking { store.restore(incoming) }

        assertEquals(1, added)
        assertEquals(1, store.favorites.value.size)
    }
}
