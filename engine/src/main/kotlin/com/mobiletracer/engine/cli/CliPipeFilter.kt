package com.mobiletracer.engine.cli

enum class PipeFilterKind(val keyword: String, val help: String) {
    BEGIN("begin", "Begin with the line that matches"),
    EXCLUDE("exclude", "Exclude lines that match"),
    INCLUDE("include", "Include lines that match"),
    SECTION("section", "Filter a section of output")
}

sealed interface PipeParseResult {
    data class Valid(val kind: PipeFilterKind, val pattern: String) : PipeParseResult
    data class Invalid(val errorOffset: Int) : PipeParseResult
    data class Ambiguous(val typedCommand: String) : PipeParseResult
    data object Incomplete : PipeParseResult
}

/**
 * Authentic Cisco IOS output pipe modifier (`| include`, `| exclude`, `| begin`, `| section`).
 */
object CliPipeFilter {

    fun parse(rawLine: String, pipeIndex: Int, pipePart: String): PipeParseResult {
        val tokens = CliTokenizer.tokenize(pipePart, baseOffset = pipeIndex + 1)
        if (tokens.isEmpty()) {
            return PipeParseResult.Incomplete
        }
        val first = tokens[0]
        val matches = PipeFilterKind.entries.filter {
            it.keyword.startsWith(first.text.lowercase())
        }
        if (matches.isEmpty()) {
            return PipeParseResult.Invalid(first.startIndex)
        }
        if (matches.size > 1) {
            return PipeParseResult.Ambiguous(rawLine.trim())
        }
        if (tokens.size < 2) {
            return PipeParseResult.Incomplete
        }
        val patternStart = tokens[1].startIndex
        val pattern = rawLine.substring(patternStart).trimEnd()
        if (pattern.isEmpty()) {
            return PipeParseResult.Incomplete
        }
        return PipeParseResult.Valid(matches.single(), pattern)
    }

    fun apply(output: String, filter: PipeParseResult.Valid): String {
        if (output.isEmpty()) return output
        val lines = output.lines()
        val regex = runCatching { Regex(filter.pattern) }.getOrNull()
        val matcher: (String) -> Boolean = if (regex != null) {
            { line -> regex.containsMatchIn(line) }
        } else {
            { line -> line.contains(filter.pattern) }
        }

        return when (filter.kind) {
            PipeFilterKind.INCLUDE -> lines.filter(matcher).joinToString("\n")
            PipeFilterKind.EXCLUDE -> lines.filterNot(matcher).joinToString("\n")
            PipeFilterKind.BEGIN -> {
                val idx = lines.indexOfFirst(matcher)
                if (idx < 0) "" else lines.drop(idx).joinToString("\n")
            }
            PipeFilterKind.SECTION -> filterSections(lines, matcher)
        }
    }

    /**
     * Cisco IOS `| section <regex>` groups each non-indented header line with all immediately
     * following indented child lines and emits every block that matches [matcher].
     */
    private fun filterSections(lines: List<String>, matcher: (String) -> Boolean): String {
        val result = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val block = mutableListOf(line)
            var j = i + 1
            if (line.isNotEmpty() && !line[0].isWhitespace() && line != "!") {
                while (j < lines.size && lines[j].isNotEmpty() && lines[j][0].isWhitespace()) {
                    block.add(lines[j])
                    j++
                }
            }
            if (block.any(matcher)) {
                result.addAll(block)
            }
            i = j
        }
        return result.joinToString("\n")
    }

    fun help(pipePart: String, inline: Boolean): String {
        val tokens = CliTokenizer.tokenize(pipePart)
        return when {
            tokens.isEmpty() -> formatHelpEntries(PipeFilterKind.entries)
            tokens.size == 1 && inline -> {
                val prefix = tokens[0].text.lowercase()
                val matches = PipeFilterKind.entries.filter { it.keyword.startsWith(prefix) }
                if (matches.isEmpty()) {
                    "% Unrecognized command"
                } else {
                    matches.joinToString("  ") { it.keyword }
                }
            }
            tokens.size == 1 && !inline -> {
                val prefix = tokens[0].text.lowercase()
                val matches = PipeFilterKind.entries.filter { it.keyword.startsWith(prefix) }
                when {
                    matches.isEmpty() -> "% Unrecognized command"
                    matches.size > 1 -> "% Ambiguous command"
                    else -> "  LINE  Regular Expression"
                }
            }
            else -> "  LINE  Regular Expression\n  <cr>"
        }
    }

    fun completeTab(rawLine: String, pipeIndex: Int, pipePart: String): TabCompletionResult {
        val hasTrailingSpace = pipePart.endsWith(' ')
        val tokens = CliTokenizer.tokenize(pipePart, baseOffset = pipeIndex + 1)
        if (tokens.isEmpty() || tokens.size > 1 || hasTrailingSpace) {
            return TabCompletionResult(completedLine = rawLine, changed = false, beep = true)
        }
        val token = tokens[0]
        val matches = PipeFilterKind.entries.filter { it.keyword.startsWith(token.text.lowercase()) }
        return if (matches.size == 1) {
            val completed = rawLine.substring(0, token.startIndex) + matches.single().keyword + " "
            TabCompletionResult(completedLine = completed, changed = true, beep = false)
        } else {
            TabCompletionResult(completedLine = rawLine, changed = false, beep = true)
        }
    }

    private fun formatHelpEntries(entries: List<PipeFilterKind>): String =
        entries.joinToString("\n") { "  ${it.keyword.padEnd(12)} ${it.help}" }
}
