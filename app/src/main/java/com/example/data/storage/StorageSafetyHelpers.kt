package com.example.data.storage

import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.example.data.usb.normalizePath
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale

/**
 * Shared cancellation-safe and path/URI safety utilities across all three storage tiers
 * (`file://`, SAF `content://`, and Tier-3 `usb://`).
 */
object StorageSafetyHelpers {

    /**
     * Executes [block] returning [Result], while ALWAYS rethrowing [CancellationException]
     * so structured Kotlin coroutine cancellation is never swallowed.
     */
    inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Resolves a MIME type from [fileName]'s extension without crashing on unknown extensions.
     */
    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return runCatching {
            MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext)
        }.getOrNull() ?: "application/octet-stream"
    }

    /**
     * Returns true when [destDir] is the exact same directory as [sourceDir] or a nested
     * descendant of [sourceDir] (canonical path aware, safe against prefix collisions like
     * `/dir` vs `/dir2`).
     */
    fun isSameOrDescendantLocalDir(sourceDir: File, destDir: File): Boolean {
        return runCatching {
            val srcCanon = sourceDir.canonicalPath.trimEnd(File.separatorChar)
            val dstCanon = destDir.canonicalPath.trimEnd(File.separatorChar)
            if (srcCanon.isEmpty() || dstCanon.isEmpty()) return@runCatching false
            dstCanon == srcCanon || dstCanon.startsWith("$srcCanon${File.separator}")
        }.getOrDefault(false)
    }

    /**
     * Returns true when the USB destination path is the same directory as or a descendant of
     * the USB source directory on the exact same physical device and partition.
     */
    fun isSameOrDescendantUsbPath(
        srcDeviceId: Int,
        srcPartition: Int,
        srcPath: String,
        dstDeviceId: Int,
        dstPartition: Int,
        dstPath: String
    ): Boolean {
        if (srcDeviceId != dstDeviceId || srcPartition != dstPartition) return false
        val normSrc = normalizePath(srcPath)
        val normDst = normalizePath(dstPath)
        if (normSrc == normDst) return true
        if (normSrc == "/") return true
        return normDst.startsWith("$normSrc/")
    }

    /**
     * Resolves a non-colliding sibling file inside local directory [parent].
     */
    fun resolveUniqueLocalFile(parent: File, desiredName: String): File {
        val initial = File(parent, desiredName)
        if (!initial.exists()) return initial
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var i = 1
        while (i < 999) {
            val candidate = File(parent, "$base ($i)$ext")
            if (!candidate.exists()) return candidate
            i++
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    /**
     * Resolves a non-colliding sibling name inside SAF directory [parent].
     */
    fun resolveUniqueSafName(parent: DocumentFile, desiredName: String): String {
        if (parent.findFile(desiredName) == null) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var counter = 1
        while (counter < 999) {
            val candidate = "$base ($counter)$ext"
            if (parent.findFile(candidate) == null) return candidate
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }
}
