package com.example.data

import java.util.Locale
import java.util.regex.PatternSyntaxException

data class BatchRenameRule(
    val prefix: String = "",
    val suffix: String = "",
    val findText: String = "",
    val replaceText: String = "",
    val useRegex: Boolean = false,
    val ignoreCase: Boolean = false,
    val appendCounter: Boolean = false,
    val startNumber: Int = 1
) {
    val isNoOp: Boolean
        get() = prefix.isEmpty() && suffix.isEmpty() && findText.isEmpty() && !appendCounter
}

data class BatchRenameEntryInput(
    val id: String,
    val originalName: String,
    val isDirectory: Boolean
)

data class BatchRenamePreviewItem(
    val id: String,
    val originalName: String,
    val targetName: String,
    val hasCollision: Boolean
) {
    val changed: Boolean get() = originalName != targetName
}

data class BatchRenamePlan(
    val items: List<BatchRenamePreviewItem>,
    val regexError: String? = null,
    val collisionNames: Set<String> = emptySet()
) {
    val canApply: Boolean
        get() = regexError == null && collisionNames.isEmpty() && items.any { it.changed }
}

/**
 * Pure-Kotlin batch rename planner supporting prefix, suffix, literal find/replace, safe Regex mode
 * (catching [PatternSyntaxException]), sequential numbering, and case-insensitive collision detection.
 */
object BatchRenamePlanner {

    fun buildPlan(
        inputs: List<BatchRenameEntryInput>,
        rule: BatchRenameRule,
        existingSiblingNames: Set<String> = emptySet()
    ): BatchRenamePlan {
        if (inputs.isEmpty()) return BatchRenamePlan(emptyList())

        val compiledRegex: Regex? = if (rule.useRegex && rule.findText.isNotEmpty()) {
            try {
                val opts = if (rule.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                Regex(rule.findText, opts)
            } catch (e: PatternSyntaxException) {
                return BatchRenamePlan(
                    items = inputs.map {
                        BatchRenamePreviewItem(it.id, it.originalName, it.originalName, hasCollision = false)
                    },
                    regexError = "Invalid regex: ${e.description ?: e.message ?: "syntax error"}"
                )
            }
        } else null

        val sourceNamesLower = inputs.map { it.originalName.lowercase(Locale.ROOT) }.toSet()
        val outsideSiblingsLower = existingSiblingNames
            .map { it.lowercase(Locale.ROOT) }
            .filter { it !in sourceNamesLower }
            .toSet()

        val rawTargets = inputs.mapIndexed { idx, input ->
            val dotIndex = if (!input.isDirectory) input.originalName.lastIndexOf('.') else -1
            val base = if (dotIndex > 0) input.originalName.substring(0, dotIndex) else input.originalName
            val ext = if (dotIndex > 0) input.originalName.substring(dotIndex) else ""

            val replacedBase = when {
                rule.findText.isEmpty() -> base
                compiledRegex != null -> runCatching {
                    compiledRegex.replace(base, rule.replaceText)
                }.getOrElse { base }
                else -> base.replace(rule.findText, rule.replaceText, ignoreCase = rule.ignoreCase)
            }

            val counterPart = if (rule.appendCounter) {
                String.format(Locale.US, "_%03d", rule.startNumber + idx)
            } else ""

            val assembled = "${rule.prefix}$replacedBase${rule.suffix}$counterPart$ext"
            val sanitized = FileFormatting.sanitizeName(assembled, fallback = input.originalName)
            input to sanitized
        }

        // Detect duplicates among target names (case-insensitive for FAT32/exFAT/NTFS safety) or with outside siblings
        val counts = HashMap<String, Int>()
        for ((_, target) in rawTargets) {
            val key = target.lowercase(Locale.ROOT)
            counts[key] = (counts[key] ?: 0) + 1
        }

        val collidingNames = LinkedHashSet<String>()
        val previewItems = rawTargets.map { (input, target) ->
            val key = target.lowercase(Locale.ROOT)
            val collides = (counts[key] ?: 0) > 1 || key in outsideSiblingsLower
            if (collides) collidingNames.add(target)
            BatchRenamePreviewItem(
                id = input.id,
                originalName = input.originalName,
                targetName = target,
                hasCollision = collides
            )
        }

        return BatchRenamePlan(
            items = previewItems,
            regexError = null,
            collisionNames = collidingNames
        )
    }
}
