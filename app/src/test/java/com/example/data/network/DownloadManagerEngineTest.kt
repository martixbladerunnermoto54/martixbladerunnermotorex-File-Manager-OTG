package com.example.data.network

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class DownloadManagerEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun serve(status: Int, body: String, contentRange: String? = null): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/download") { exchange ->
            if (contentRange != null) exchange.responseHeaders.add("Content-Range", contentRange)
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server to "http://127.0.0.1:${server.address.port}/download"
    }

    private fun runDownload(url: String, target: java.io.File) =
        DownloadManagerEngine.downloadWithResume(
            url = url,
            targetFile = target,
            offlineOnlyMode = false,
            isCancelled = { false },
            onProgress = { _, _, _ -> }
        )

    @Test
    fun validPartialContentResumesAtExactOffset() {
        val target = java.io.File(temp.root, "movie.bin")
        java.io.File(target.parentFile, target.name + ".part").writeText("hello ")
        val (server, url) = serve(206, "world", "bytes 6-10/11")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isSuccess)
            assertEquals("hello world", target.readText())
            assertEquals(64, result.getOrThrow().length)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun unsolicitedPartialContentIsRejectedForFreshDownload() {
        val target = java.io.File(temp.root, "fresh.bin")
        val (server, url) = serve(206, "partial", "bytes 4-10/11")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isFailure)
            assertFalse(target.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun mismatchedContentRangeDoesNotAppendToPartialFile() {
        val target = java.io.File(temp.root, "resume.bin")
        val partial = java.io.File(target.parentFile, target.name + ".part")
        partial.writeText("abc")
        val (server, url) = serve(206, "def", "bytes 2-4/6")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isFailure)
            assertEquals("abc", partial.readText())
            assertFalse(target.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun serverIgnoringRangeRestartsFromZeroInsteadOfAppending() {
        val target = java.io.File(temp.root, "restart.bin")
        java.io.File(target.parentFile, target.name + ".part").writeText("stale")
        val (server, url) = serve(200, "fresh")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isSuccess)
            assertEquals("fresh", target.readText())
        } finally {
            server.stop(0)
        }
    }
    @Test
    fun resumedResponseWithUnknownTotalIsRejectedWithoutAppending() {
        val target = java.io.File(temp.root, "unknown-total.bin")
        val partial = java.io.File(target.parentFile, target.name + ".part")
        partial.writeText("abc")
        val (server, url) = serve(206, "def", "bytes 3-5/*")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isFailure)
            assertEquals("abc", partial.readText())
            assertFalse(target.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resumedResponseMustCoverTheEntireRemainingRange() {
        val target = java.io.File(temp.root, "short-range.bin")
        val partial = java.io.File(target.parentFile, target.name + ".part")
        partial.writeText("abc")
        val (server, url) = serve(206, "def", "bytes 3-5/10")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isFailure)
            assertEquals("abc", partial.readText())
            assertFalse(target.exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun existingDownloadDestinationIsNeverOverwritten() {
        val target = java.io.File(temp.root, "existing.bin").apply { writeText("keep-existing") }
        val (server, url) = serve(200, "replacement")
        try {
            val result = runDownload(url, target)
            assertTrue(result.isFailure)
            assertEquals("keep-existing", target.readText())
        } finally {
            server.stop(0)
        }
    }

}
