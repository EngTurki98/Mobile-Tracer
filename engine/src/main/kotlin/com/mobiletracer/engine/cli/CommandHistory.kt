package com.mobiletracer.engine.cli

/**
 * Cisco IOS command history buffer supporting Up/Down arrow navigation while preserving
 * the user's in-progress draft line.
 */
class CommandHistory(private val maxSize: Int = 200) {
    private val entries = ArrayDeque<String>()
    private var cursor: Int = 0
    private var draftLine: String = ""

    val size: Int get() = entries.size

    fun record(command: String) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        if (entries.lastOrNull() != trimmed) {
            if (entries.size >= maxSize) {
                entries.removeFirst()
            }
            entries.addLast(trimmed)
        }
        resetNavigation()
    }

    fun navigateUp(currentBuffer: String): String {
        if (entries.isEmpty()) return currentBuffer
        if (cursor == entries.size) {
            draftLine = currentBuffer
        }
        if (cursor > 0) {
            cursor--
        }
        return entries[cursor]
    }

    fun navigateDown(currentBuffer: String): String {
        if (entries.isEmpty()) return currentBuffer
        if (cursor < entries.size) {
            cursor++
        }
        return if (cursor == entries.size) draftLine else entries[cursor]
    }

    fun resetNavigation() {
        cursor = entries.size
        draftLine = ""
    }

    fun allEntries(): List<String> = entries.toList()

    fun formatShowHistory(): String =
        entries.joinToString("\n") { "  $it" }
}
