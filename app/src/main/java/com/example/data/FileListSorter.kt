package com.example.data

import java.util.Locale

interface SortableFileEntry {
    val name: String
    val mimeType: String
    val sizeBytes: Long
    val lastModifiedMs: Long
    val isDirectory: Boolean
    val category: FileCategory
}

/**
 * Pure-Kotlin, deterministic directory sorting engine.
 * Supports NAME, SIZE, DATE_MODIFIED, TYPE (category/MIME), and EXTENSION,
 * with ascending/descending direction and optional folder pinning.
 */
object FileListSorter {

    /**
     * Extracts the lowercase file extension without leading dot.
     * - Directories always return "".
     * - Leading dotfiles without a second dot (e.g., ".gitignore") return "".
     * - Multi-dot names (e.g., "backup.tar.gz") return the final extension ("gz").
     */
    fun extractExtension(name: String, isDirectory: Boolean): String {
        if (isDirectory) return ""
        val trimmed = name.trim()
        val lastDot = trimmed.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == trimmed.lastIndex) return ""
        return trimmed.substring(lastDot + 1).lowercase(Locale.US)
    }

    fun <T : SortableFileEntry> sort(
        items: List<T>,
        field: SortField,
        direction: SortDirection,
        foldersFirst: Boolean
    ): List<T> {
        if (items.size <= 1) return items

        val baseComparator: Comparator<T> = when (field) {
            SortField.NAME -> compareBy { it.name.lowercase(Locale.US) }
            SortField.SIZE -> compareBy<T> { it.sizeBytes }
                .thenBy { it.name.lowercase(Locale.US) }
            SortField.DATE_MODIFIED -> compareBy<T> { it.lastModifiedMs }
                .thenBy { it.name.lowercase(Locale.US) }
            SortField.TYPE -> compareBy<T> { it.category.ordinal }
                .thenBy { it.mimeType.lowercase(Locale.US) }
                .thenBy { it.name.lowercase(Locale.US) }
            SortField.EXTENSION -> compareBy<T> { extractExtension(it.name, it.isDirectory) }
                .thenBy { it.name.lowercase(Locale.US) }
        }

        val directedComparator = if (direction == SortDirection.DESC) {
            baseComparator.reversed()
        } else {
            baseComparator
        }

        val finalComparator = if (foldersFirst) {
            compareByDescending<T> { it.isDirectory }.then(directedComparator)
        } else {
            directedComparator
        }

        return items.sortedWith(finalComparator)
    }
}
