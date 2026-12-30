package com.example.ui.settings

object GithubReleaseLinkHelper {
    const val DEFAULT_RELEASES_HOME = "https://github.com/octocat/bladerunner-otg/releases"

    fun normalizeReleasesUrl(rawInput: String): String {
        val trimmed = rawInput.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_RELEASES_HOME
        if (trimmed.startsWith("https://github.com/", ignoreCase = true)) {
            return if (trimmed.contains("/releases", ignoreCase = true)) trimmed else "$trimmed/releases"
        }
        if (Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(trimmed)) {
            return "https://github.com/$trimmed/releases"
        }
        return DEFAULT_RELEASES_HOME
    }
}
