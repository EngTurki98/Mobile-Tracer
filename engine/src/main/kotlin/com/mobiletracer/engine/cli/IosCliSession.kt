package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.CiscoIosDevice

/**
 * Interactive Cisco IOS / IOS-XE CLI session bound to a live [CiscoIosDevice].
 *
 * Supports:
 * - Full 17-mode prompt hierarchy and navigation (`exit`, `end`, `Ctrl+Z`, `Ctrl+C`)
 * - Enable password / secret verification
 * - Unambiguous abbreviations, inline (`sh?`) and spaced (`show ip ?`) help, `Tab` completion
 * - `no`, `do`, and `|` pipe modifiers (`include`, `exclude`, `begin`, `section`)
 * - Command history (Up/Down arrow preserving draft line)
 * - Authentic `reload` replaying saved `startup-config` through the real CLI parser
 */
class IosCliSession(
    val device: CiscoIosDevice
) {
    var mode: CliMode = CliMode.UserExec
        private set

    val history: CommandHistory = CommandHistory()

    private var awaitingEnablePassword: Boolean = false
    private var enablePasswordAttempts: Int = 0

    val prompt: String
        get() = if (awaitingEnablePassword) "Password: " else mode.formatPrompt(device.hostname)

    internal fun transitionTo(newMode: CliMode) {
        mode = newMode
    }

    internal fun requestEnableMode(): CliActionResult {
        val secret = device.enableSecret
        val password = device.enablePassword
        if (secret == null && password == null) {
            return CliActionResult(newMode = CliMode.PrivilegedExec)
        }
        awaitingEnablePassword = true
        enablePasswordAttempts = 0
        return CliActionResult()
    }

    /**
     * Executes a single command line as submitted by pressing Enter.
     */
    fun execute(rawInput: String): CliExecutionResult {
        if (awaitingEnablePassword) {
            return handleEnablePasswordInput(rawInput)
        }

        val currentPrompt = prompt
        val trimmed = rawInput.trim()

        // Ignore comment lines (`!`) just like real Cisco IOS config paste / replay
        if (trimmed.startsWith("!")) {
            return CliExecutionResult(
                output = "",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.EMPTY
            )
        }

        if (trimmed.isNotEmpty()) {
            history.record(rawInput)
        }

        val root = IosCommandRegistry.rootForMode(mode)
        val result = CliParserEngine.execute(
            session = this,
            modeRoot = root,
            execRoot = IosCommandRegistry.privilegedExecRoot,
            rawLine = rawInput,
            prompt = currentPrompt,
            isConfigMode = mode.isConfigMode
        )

        if (awaitingEnablePassword) {
            return CliExecutionResult(
                output = "",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.AUTH_PROMPT
            )
        }
        return result
    }

    private fun handleEnablePasswordInput(rawPassword: String): CliExecutionResult {
        val secret = device.enableSecret
        val password = device.enablePassword
        val matched = when {
            secret != null -> CiscoIosDevice.verifySecret(rawPassword, secret)
            password != null -> rawPassword == password
            else -> true
        }
        if (matched) {
            awaitingEnablePassword = false
            enablePasswordAttempts = 0
            mode = CliMode.PrivilegedExec
            return CliExecutionResult(
                output = "",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.SUCCESS
            )
        }
        enablePasswordAttempts++
        if (enablePasswordAttempts >= 3) {
            awaitingEnablePassword = false
            enablePasswordAttempts = 0
            return CliExecutionResult(
                output = "% Bad secrets",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.AUTH_FAILED
            )
        }
        return CliExecutionResult(
            output = "",
            promptAfter = prompt,
            modeAfter = mode,
            status = CliExecutionStatus.AUTH_PROMPT
        )
    }

    /**
     * Context-sensitive `?` help. Accepts either a buffer ending in `?` (e.g. `"sh?"`, `"show ip ?"`)
     * or the buffer right before `?` is pressed.
     */
    fun help(inputBuffer: String): HelpResult {
        if (awaitingEnablePassword) {
            return HelpResult(output = "", restoredBuffer = "")
        }
        val normalized = if (inputBuffer.endsWith("?")) inputBuffer else "$inputBuffer?"
        val root = IosCommandRegistry.rootForMode(mode)
        return CliParserEngine.queryHelp(
            session = this,
            modeRoot = root,
            execRoot = IosCommandRegistry.privilegedExecRoot,
            rawInputWithQuestion = normalized,
            isConfigMode = mode.isConfigMode
        )
    }

    /**
     * Authentic Cisco IOS `Tab` auto-completion.
     */
    fun tabComplete(inputBuffer: String): TabCompletionResult {
        if (awaitingEnablePassword) {
            return TabCompletionResult(completedLine = inputBuffer, changed = false, beep = true)
        }
        val root = IosCommandRegistry.rootForMode(mode)
        return CliParserEngine.completeTab(
            session = this,
            modeRoot = root,
            execRoot = IosCommandRegistry.privilegedExecRoot,
            buffer = inputBuffer,
            isConfigMode = mode.isConfigMode
        )
    }

    /**
     * `Ctrl+Z`: returns immediately from any configuration mode to Privileged EXEC (`#`).
     */
    fun handleCtrlZ(): CliExecutionResult {
        awaitingEnablePassword = false
        history.resetNavigation()
        return if (mode.isConfigMode) {
            mode = CliMode.PrivilegedExec
            CliExecutionResult(
                output = "%SYS-5-CONFIG_I: Configured from console by console",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.SUCCESS
            )
        } else {
            CliExecutionResult(
                output = "",
                promptAfter = prompt,
                modeAfter = mode,
                status = CliExecutionStatus.EMPTY
            )
        }
    }

    /**
     * `Ctrl+C`: aborts current input line (or password prompt) without leaving current mode.
     */
    fun handleCtrlC(currentLine: String = ""): CliExecutionResult {
        awaitingEnablePassword = false
        history.resetNavigation()
        return CliExecutionResult(
            output = "$currentLine^C",
            promptAfter = prompt,
            modeAfter = mode,
            status = CliExecutionStatus.EMPTY
        )
    }

    fun historyUp(currentBuffer: String): String = history.navigateUp(currentBuffer)

    fun historyDown(currentBuffer: String): String = history.navigateDown(currentBuffer)

    /**
     * Cold-reloads the device: resets all live running state to factory defaults and replays
     * the saved NVRAM `startup-config` through this real CLI parser.
     */
    internal fun performReload(): CliActionResult {
        val savedStartup = device.startupConfig
        device.resetRunningStateToDefaults()

        if (savedStartup != null) {
            replayConfigScript(savedStartup)
        }
        mode = CliMode.UserExec
        awaitingEnablePassword = false

        val bannerPrefix = device.bannerMotd?.let { "$it\n\n" } ?: ""
        return CliActionResult(
            output = buildString {
                appendLine("Proceed with reload? [confirm]")
                appendLine()
                appendLine("System Bootstrap, Version 15.0(1r)M, RELEASE SOFTWARE")
                appendLine("Loading Cisco IOS Software for ${device.deviceType.modelNumber}...")
                if (bannerPrefix.isNotEmpty()) append(bannerPrefix)
                append("Press RETURN to get started.")
            },
            newMode = CliMode.UserExec
        )
    }

    /**
     * Replays a multi-line Cisco configuration script (used by `reload` and `.mtr` lab loading)
     * cleanly through the real parser without polluting interactive command history.
     */
    fun replayConfigScript(configText: String) {
        val previousMode = mode
        mode = CliMode.GlobalConfig
        val skippedPrefixes = listOf(
            "Building configuration",
            "Current configuration",
            "version ",
            "end"
        )
        for (rawLine in configText.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("!")) continue
            if (skippedPrefixes.any { trimmed.startsWith(it, ignoreCase = true) }) continue

            // If a line is not indented and we're in a sub-config mode, step back to GlobalConfig
            if (!rawLine.first().isWhitespace() && mode != CliMode.GlobalConfig) {
                mode = CliMode.GlobalConfig
            }
            val root = IosCommandRegistry.rootForMode(mode)
            CliParserEngine.execute(
                session = this,
                modeRoot = root,
                execRoot = IosCommandRegistry.privilegedExecRoot,
                rawLine = trimmed,
                prompt = prompt,
                isConfigMode = mode.isConfigMode
            )
        }
        mode = previousMode
    }
}
