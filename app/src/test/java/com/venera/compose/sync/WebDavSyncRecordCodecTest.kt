package com.venera.compose.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云同步记录这一层的纯逻辑：编解码、进度、排序、体积文案。
 *
 * Store 本身贴着 Android SharedPreferences，由界面手动验；这里钉住的是
 * "解析没报错但读出 0 条/读出 null" 那一类最隐蔽的坏法。
 */
class WebDavSyncRecordCodecTest {

    private fun record(
        direction: SyncDirection = SyncDirection.UPLOAD,
        status: SyncStatus = SyncStatus.SUCCESS,
        total: Long = 1000L,
        transferred: Long = 1000L,
        start: Long = 100L,
        end: Long? = 200L,
    ) = SyncRecord(
        id = "id-$start",
        direction = direction,
        status = status,
        fileName = "2026_1766120000000.venera",
        totalBytes = total,
        transferredBytes = transferred,
        startTime = start,
        endTime = end,
    )

    @Test
    fun `编码后能原样读回五要素与状态`() {
        val original = record(transferred = 640L, status = SyncStatus.RUNNING, end = null)
        val decoded = SyncRecordCodec.decode(SyncRecordCodec.encode(listOf(original)))

        assertEquals(1, decoded.size)
        assertEquals(SyncDirection.UPLOAD, decoded[0].direction)
        assertEquals(SyncStatus.RUNNING, decoded[0].status)
        assertEquals(original.fileName, decoded[0].fileName)
        assertEquals(1000L, decoded[0].totalBytes)
        assertEquals(640L, decoded[0].transferredBytes)
        assertEquals(100L, decoded[0].startTime)
    }

    @Test
    fun `坏表与空表都读成空列表而不是抛错`() {
        assertTrue(SyncRecordCodec.decode("").isEmpty())
        assertTrue(SyncRecordCodec.decode("{broken").isEmpty())
        assertTrue(SyncRecordCodec.decode("null").isEmpty())
    }

    @Test
    fun `缺方向或缺时间的坏行被丢掉`() {
        val text = """
            [
              {"id":"ok","direction":"DOWNLOAD","status":"SUCCESS","fileName":"a.venera","totalBytes":10,"transferredBytes":10,"startTime":123},
              {"id":"bad","status":"SUCCESS","fileName":"b.venera","startTime":124},
              {"id":"old","direction":"UPLOAD","status":"FAILED","fileName":"c.venera","startTime":0}
            ]
        """.trimIndent()
        val decoded = SyncRecordCodec.decode(text)

        assertEquals(1, decoded.size)
        assertEquals("ok", decoded[0].id)
    }

    @Test
    fun `进度按字节算并且夹在零到一百`() {
        assertEquals(64, record(status = SyncStatus.RUNNING, transferred = 640L).progressPercent)
        assertEquals(0, record(status = SyncStatus.RUNNING, transferred = 0L).progressPercent)
        assertEquals(100, record(status = SyncStatus.RUNNING, transferred = 5000L).progressPercent)
        assertEquals(100, record(status = SyncStatus.SUCCESS, transferred = 1L).progressPercent)
        assertEquals(0, record(status = SyncStatus.RUNNING, total = 0L, transferred = 999L).progressPercent)
    }

    @Test
    fun `记录按结束时间倒序`() {
        val rows = listOf(
            record(start = 100L, end = 300L),
            record(start = 200L, end = 400L),
            record(start = 150L, end = null),
        )
        assertEquals(listOf(400L, 300L, 150L), rows.newestFirst().map { it.endTime ?: it.startTime })
    }

    @Test
    fun `体积文案不出现零KB`() {
        assertEquals("512 B", formatSyncBytes(512L))
        assertEquals("1.5 KB", formatSyncBytes(1536L))
        assertEquals("2.00 MB", formatSyncBytes(2L * 1024L * 1024L))
        assertEquals("0 B", formatSyncBytes(0L))
    }
}
