package id.narutama.webkit.terminal

import java.net.URI

/**
 * A file:line[:column] reference parsed from terminal output, compiler diagnostics,
 * or stacktraces (prd.md MUX-06).
 */
data class TerminalFileReference(
    val rawPath: String,
    val line: Int,
    val column: Int,
    val startIndex: Int,
    val endIndex: Int
) {
    val displayLabel: String
        get() {
            val base = rawPath.substringAfterLast('/')
            return if (column > 1) "$base:$line:$column" else "$base:$line"
        }
}

object TerminalFileReferenceMatcher {
    private val fileRefRegex = Regex(
        """(?:file:///)?([A-Za-z0-9_./-]+\.(?:kt|kts|java|xml|gradle|toml|json|md|sh|c|cpp|h|hpp|py|ya?ml|properties|pro)):(\d+)(?::(\d+))?(?![A-Za-z0-9_])"""
    )

    fun findAll(text: String): List<TerminalFileReference> {
        if (text.isEmpty() || !text.contains(':')) return emptyList()
        val matches = mutableListOf<TerminalFileReference>()
        for (match in fileRefRegex.findAll(text)) {
            val rawMatch = match.value
            // Skip HTTP/HTTPS URLs like https://example.com/foo.kt:12
            val start = match.range.first
            val tokenStart = text.lastIndexOfAny(charArrayOf(' ', '\t', '\n', '\r', '(', '[', '"', '\'', '<'), startIndex = start)
                .let { if (it < 0) 0 else it + 1 }
            val prefix = text.substring(tokenStart, minOf(text.length, start + 2))
            if (prefix.contains("http://", ignoreCase = true) || prefix.contains("https://", ignoreCase = true)) {
                continue
            }
            val rawPath = normalizeRawPath(match.groupValues[1], rawMatch.startsWith("file:///")) ?: continue
            val line = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: continue
            val col = match.groupValues.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 } ?: 1
            matches += TerminalFileReference(
                rawPath = rawPath,
                line = line,
                column = col,
                startIndex = match.range.first,
                endIndex = match.range.last + 1
            )
        }
        return matches
    }

    fun findAtOffset(text: String, offset: Int): TerminalFileReference? =
        findAll(text).firstOrNull { offset in it.startIndex until it.endIndex }

    /**
     * Resolves a raw path (full path, workspace-relative path, or bare filename like `MainActivity.kt`)
     * against the active project's known relative file paths.
     */
    fun resolveWorkspacePath(rawPath: String, projectFiles: Set<String>): String? {
        if (projectFiles.isEmpty()) return null
        val cleaned = rawPath
            .trim()
            .removePrefix("./")
            .removePrefix("/")
        if (cleaned.isEmpty() || cleaned.split('/').any { it == ".." }) return null

        // 1. Exact workspace-relative match
        if (cleaned in projectFiles) return cleaned

        // 2. Suffix match for absolute or partial paths (e.g. /data/.../app/src/main/kotlin/MainActivity.kt)
        val slashSuffix = "/$cleaned"
        val exactSuffixMatches = projectFiles.filter { path ->
            path.endsWith(slashSuffix) || cleaned.endsWith("/$path")
        }
        if (exactSuffixMatches.isNotEmpty()) {
            return exactSuffixMatches.minByOrNull { it.length }
        }

        // 3. Bare filename match (e.g. MainActivity.kt -> app/src/main/kotlin/.../MainActivity.kt)
        val fileName = cleaned.substringAfterLast('/')
        val byName = projectFiles.filter { it == fileName || it.endsWith("/$fileName") }
        return byName.minByOrNull { it.length }
    }

    private fun normalizeRawPath(pathGroup: String, isFileUri: Boolean): String? {
        val raw = if (isFileUri) {
            runCatching { URI("file:///$pathGroup".replace(" ", "%20")).path }.getOrNull() ?: pathGroup
        } else {
            pathGroup
        }
        val trimmed = raw.trim().removePrefix("./")
        if (trimmed.isEmpty() || trimmed.split('/').any { it == ".." }) return null
        return trimmed
    }
}
