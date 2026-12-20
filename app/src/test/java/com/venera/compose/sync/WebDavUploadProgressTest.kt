package com.venera.compose.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * 上传进度包装必须把**全部**字节交出去。
 *
 * 复现点：包装层多包了一个 `buffer()` 却忘了 flush 它，文件尾部不足一个缓冲块的
 * 那些字节留在内存里发不出去，而 Content-Length 仍是完整长度 —— 表现就是
 * 「立即上传云端」必失败。
 */
class WebDavUploadProgressTest {

    @Test
    fun `带进度回调时写出的字节数与文件等长`() {
        val file = File.createTempFile("webdav-progress", ".bin").apply {
            // 故意不是 8 KB 的整数倍，逼出"尾巴留在缓冲里"那一档。
            writeBytes(Random(7).nextBytes(100_000 + 123))
            deleteOnExit()
        }
        var lastTransferred = 0L
        var lastTotal = 0L
        val body = WebDavClient.ProgressRequestBody(
            file.asRequestBody("application/zip".toMediaType()),
        ) { transferred, total ->
            lastTransferred = transferred
            lastTotal = total
        }

        val sink = Buffer()
        body.writeTo(sink)

        assertEquals("写出去的字节必须等于 Content-Length", file.length(), sink.size)
        assertEquals(file.length(), lastTransferred)
        assertEquals(file.length(), lastTotal)
    }

    @Test
    fun `小包也必须完整写出`() {
        val file = File.createTempFile("webdav-progress-small", ".bin").apply {
            writeBytes(Random(11).nextBytes(37))
            deleteOnExit()
        }
        val body = WebDavClient.ProgressRequestBody(
            file.asRequestBody("application/zip".toMediaType()),
        ) { _, _ -> }

        val sink = Buffer()
        body.writeTo(sink)

        assertEquals(file.length(), sink.size)
    }
}
