package com.mobiletracer.engine.cli

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType

/**
 * Single whitespace-delimited token with its exact 0-based column offsets in the original command line.
 */
data class CliToken(
    val text: String,
    val startIndex: Int,
    val endIndex: Int
)

/**
 * Result of splitting a command line at an unquoted pipe (`|`) output modifier.
 */
data class PipeSplit(
    val commandPart: String,
    val pipeIndex: Int?,
    val pipePart: String?
)

/**
 * Exact-offset Cisco IOS command line lexer and interface-range expander.
 */
object CliTokenizer {

    /**
     * Splits [rawLine] into the main command and optional output pipe modifier (`| ...`),
     * ignoring any `|` appearing inside `banner motd` delimiter payloads.
     */
    fun splitPipe(rawLine: String): PipeSplit {
        val trimmedStart = rawLine.trimStart().lowercase()
        if (trimmedStart.startsWith("banner ") || trimmedStart.startsWith("description ")) {
            return PipeSplit(commandPart = rawLine, pipeIndex = null, pipePart = null)
        }
        val pipeIdx = rawLine.indexOf('|')
        if (pipeIdx < 0) {
            return PipeSplit(commandPart = rawLine, pipeIndex = null, pipePart = null)
        }
        return PipeSplit(
            commandPart = rawLine.substring(0, pipeIdx),
            pipeIndex = pipeIdx,
            pipePart = rawLine.substring(pipeIdx + 1)
        )
    }

    /**
     * Tokenizes [segment] into [CliToken]s preserving exact character positions relative to [baseOffset].
     */
    fun tokenize(segment: String, baseOffset: Int = 0): List<CliToken> {
        val tokens = mutableListOf<CliToken>()
        var i = 0
        val n = segment.length
        while (i < n) {
            while (i < n && segment[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !segment[i].isWhitespace()) i++
            tokens.add(
                CliToken(
                    text = segment.substring(start, i),
                    startIndex = baseOffset + start,
                    endIndex = baseOffset + i
                )
            )
        }
        return tokens
    }

    /**
     * Parses a Cisco `interface range` specification such as:
     * - `fa0/1 - 4`
     * - `fa0/1-4`
     * - `fa0/1 - 2, fa0/5, gi0/1 - 2`
     * Returns either the resolved list of existing [InterfaceName]s or the exact offending offset.
     */
    fun parseInterfaceRange(
        rawRangeText: String,
        rangeStartOffset: Int,
        availableInterfaces: Set<InterfaceName>
    ): InterfaceRangeResult {
        if (rawRangeText.isBlank()) {
            return InterfaceRangeResult.Incomplete
        }
        val resolved = linkedSetOf<InterfaceName>()
        var cursor = 0
        val segments = rawRangeText.split(',')

        for (segment in segments) {
            val segOffset = rangeStartOffset + cursor
            cursor += segment.length + 1
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) {
                return InterfaceRangeResult.Invalid(segOffset)
            }
            val leadSpaces = segment.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            val contentOffset = segOffset + leadSpaces

            val dashIdx = trimmed.indexOf('-')
            if (dashIdx < 0) {
                val parsed = parseFlexibleInterface(trimmed)
                    ?: return InterfaceRangeResult.Invalid(contentOffset)
                if (parsed !in availableInterfaces) {
                    return InterfaceRangeResult.Invalid(contentOffset)
                }
                resolved.add(parsed)
            } else {
                val leftStr = trimmed.substring(0, dashIdx).trim()
                val rightStr = trimmed.substring(dashIdx + 1).trim()
                val startIf = parseFlexibleInterface(leftStr)
                    ?: return InterfaceRangeResult.Invalid(contentOffset)

                val rightOffset = contentOffset + dashIdx + 1 +
                    trimmed.substring(dashIdx + 1).indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)

                val slashIdx = startIf.slotPort.lastIndexOf('/')
                val prefixSlot = if (slashIdx >= 0) startIf.slotPort.substring(0, slashIdx + 1) else ""
                val startPort = (if (slashIdx >= 0) startIf.slotPort.substring(slashIdx + 1) else startIf.slotPort)
                    .toIntOrNull() ?: return InterfaceRangeResult.Invalid(contentOffset)

                val endPort = rightStr.toIntOrNull() ?: run {
                    val endIf = parseFlexibleInterface(rightStr)
                        ?: return InterfaceRangeResult.Invalid(rightOffset)
                    if (endIf.type != startIf.type) return InterfaceRangeResult.Invalid(rightOffset)
                    val endSlash = endIf.slotPort.lastIndexOf('/')
                    val endPrefix = if (endSlash >= 0) endIf.slotPort.substring(0, endSlash + 1) else ""
                    if (endPrefix != prefixSlot) return InterfaceRangeResult.Invalid(rightOffset)
                    (if (endSlash >= 0) endIf.slotPort.substring(endSlash + 1) else endIf.slotPort)
                        .toIntOrNull() ?: return InterfaceRangeResult.Invalid(rightOffset)
                }

                if (endPort < startPort) {
                    return InterfaceRangeResult.Invalid(rightOffset)
                }
                for (p in startPort..endPort) {
                    val candidate = InterfaceName(startIf.type, "$prefixSlot$p")
                    if (candidate !in availableInterfaces) {
                        return InterfaceRangeResult.Invalid(rightOffset)
                    }
                    resolved.add(candidate)
                }
            }
        }
        return InterfaceRangeResult.Success(resolved.toList())
    }

    /**
     * Parses both glued (`fa0/1`, `Gi0/0.10`) and spaced (`fa 0/1`, `GigabitEthernet 0/0`) interface specs.
     */
    fun parseFlexibleInterface(raw: String): InterfaceName? {
        val compact = raw.trim()
        InterfaceName.parseOrNull(compact)?.let { return it }
        val parts = compact.split(Regex("\\s+"))
        if (parts.size == 2) {
            val type = InterfaceType.matchPrefix(parts[0]) ?: return null
            if (parts[1].matches(Regex("^[0-9]+(?:/[0-9]+)*(?:\\.[0-9]+)?$"))) {
                return InterfaceName(type, parts[1])
            }
        }
        return null
    }
}

sealed interface InterfaceRangeResult {
    data class Success(val interfaces: List<InterfaceName>) : InterfaceRangeResult
    data class Invalid(val errorOffset: Int) : InterfaceRangeResult
    data object Incomplete : InterfaceRangeResult
}
