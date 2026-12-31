package com.example.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.PatternSyntaxException

enum class RenameCaseMode(val label: String) {
    KEEP("Keep Case"),
    LOWER("lowercase"),
    UPPER("UPPERCASE"),
    TITLE("Title Case")
}

data class BatchRenameRule(
    val prefix: String = "",
    val suffix: String = "",
    val findText: String = "",
    val replaceText: String = "",
    val useRegex: Boolean = false,
    val ignoreCase: Boolean = false,
    val appendCounter: Boolean = false,
    val startNumber: Int = 1,
    val templatePattern: String = "",
    val caseMode: RenameCaseMode = RenameCaseMode.KEEP
) {
    val isNoOp: Boolean
        get() = prefix.isEmpty() &&
            suffix.isEmpty() &&
            findText.isEmpty() &&
            !appendCounter &&
            templatePattern.isBlank() &&
            caseMode == RenameCaseMode.KEEP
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
 * Pure-Kotlin batch rename planner supporting:
 * - Prefix & suffix, literal or Regex find/replace (catching PatternSyntaxException)
 * - Template tokens: {name}, {counter}, {counter:03}, {date}
 * - Case conversion (Keep / lowercase / UPPERCASE / Title Case)
 * - Case-insensitive collision detection (safe for FAT32/exFAT/NTFS)
 */
object BatchRenamePlanner {

    private val COUNTER_TOKEN_REGEX = Regex("""\{counter(?::(\d+))?\}""", RegexOption.IGNORE_CASE)

    fun buildPlan(
        inputs: List<BatchRenameEntryInput>,
        rule: BatchRenameRule,
        existingSiblingNames: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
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

        val dateStamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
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

            val seqNum = rule.startNumber + idx
            val workingBase = if (rule.templatePattern.isNotBlank()) {
                applyTemplate(
                    pattern = rule.templatePattern,
                    baseName = replacedBase,
                    seqNumber = seqNum,
                    dateStamp = dateStamp
                )
            } else {
                val counterPart = if (rule.appendCounter) {
                    String.format(Locale.US, "_%03d", seqNum)
                } else ""
                "${rule.prefix}$replacedBase${rule.suffix}$counterPart"
            }

            val casedBase = applyCaseConversion(workingBase, rule.caseMode)
            val assembled = "$casedBase$ext"
            val sanitized = FileFormatting.sanitizeName(assembled, fallback = input.originalName)
            input to sanitized
        }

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

    private fun applyTemplate(
        pattern: String,
        baseName: String,
        seqNumber: Int,
        dateStamp: String
    ): String {
        var out = pattern
            .replace("{name}", baseName, ignoreCase = true)
            .replace("{date}", dateStamp, ignoreCase = true)
        out = COUNTER_TOKEN_REGEX.replace(out) { match ->
            val widthSpec = match.groupValues.getOrNull(1).orEmpty()
            val width = widthSpec.toIntOrNull()?.coerceIn(1, 6) ?: 3
            String.format(Locale.US, "%0${width}d", seqNumber)
        }
        return out
    }

    private fun applyCaseConversion(text: String, mode: RenameCaseMode): String = when (mode) {
        RenameCaseMode.KEEP -> text
        RenameCaseMode.LOWER -> text.lowercase(Locale.ROOT)
        RenameCaseMode.UPPER -> text.uppercase(Locale.ROOT)
        RenameCaseMode.TITLE -> text.split(' ', '_', '-').joinToString("_") { token ->
            token.lowercase(Locale.ROOT).replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
            }
        }
    }
}
