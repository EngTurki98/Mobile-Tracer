package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.SubnetMask

/**
 * Core Cisco IOS parser engine providing:
 * - Unambiguous shortest-unique-prefix matching
 * - Exact `% Ambiguous command: "..."`, `% Incomplete command.`, and `% Invalid input detected at '^' marker.`
 * - Inline (`sh?`) and spaced (`show ip ?`) context-sensitive help
 * - Authentic `Tab` completion with beep on ambiguity
 * - Transparent `no`, `do`, and `|` pipe modifier handling
 */
object CliParserEngine {

    private sealed interface WalkOutcome {
        data class Reached(
            val node: CommandNode,
            val args: Map<String, Any>,
            val isNegated: Boolean
        ) : WalkOutcome

        data class Ambiguous(val typedCommand: String) : WalkOutcome
        data class Invalid(val errorOffset: Int) : WalkOutcome
    }

    fun execute(
        session: IosCliSession,
        modeRoot: CommandNode,
        execRoot: CommandNode,
        rawLine: String,
        prompt: String,
        isConfigMode: Boolean
    ): CliExecutionResult {
        if (rawLine.isBlank()) {
            return CliExecutionResult(
                output = "",
                promptAfter = session.prompt,
                modeAfter = session.mode,
                status = CliExecutionStatus.EMPTY
            )
        }

        val pipeSplit = CliTokenizer.splitPipe(rawLine)
        val cmdTokens = CliTokenizer.tokenize(pipeSplit.commandPart)
        if (cmdTokens.isEmpty()) {
            val offset = pipeSplit.pipeIndex ?: 0
            return invalidInput(session, prompt, offset)
        }

        // Handle `do <exec-command>` from any configuration mode
        if (isConfigMode && "do".startsWith(cmdTokens[0].text.lowercase()) && cmdTokens[0].text.lowercase() == "do") {
            if (cmdTokens.size == 1) {
                return CliExecutionResult(
                    output = "% Incomplete command.",
                    promptAfter = session.prompt,
                    modeAfter = session.mode,
                    status = CliExecutionStatus.INCOMPLETE
                )
            }
            val subStart = cmdTokens[1].startIndex
            val subCmdPart = pipeSplit.commandPart.substring(subStart)
            return executeAgainstRoot(
                session = session,
                root = execRoot,
                rawFullLine = rawLine,
                commandSegment = subCmdPart,
                segmentBaseOffset = subStart,
                pipeSplit = pipeSplit,
                prompt = prompt,
                allowNegation = false,
                isDoExec = true
            )
        }

        return executeAgainstRoot(
            session = session,
            root = modeRoot,
            rawFullLine = rawLine,
            commandSegment = pipeSplit.commandPart,
            segmentBaseOffset = 0,
            pipeSplit = pipeSplit,
            prompt = prompt,
            allowNegation = isConfigMode,
            isDoExec = false
        )
    }

    private fun executeAgainstRoot(
        session: IosCliSession,
        root: CommandNode,
        rawFullLine: String,
        commandSegment: String,
        segmentBaseOffset: Int,
        pipeSplit: PipeSplit,
        prompt: String,
        allowNegation: Boolean,
        isDoExec: Boolean
    ): CliExecutionResult {
        val tokens = CliTokenizer.tokenize(commandSegment, baseOffset = segmentBaseOffset)
        if (tokens.isEmpty()) {
            return CliExecutionResult(
                output = "% Incomplete command.",
                promptAfter = session.prompt,
                modeAfter = session.mode,
                status = CliExecutionStatus.INCOMPLETE
            )
        }

        val walk = walkTokens(
            root = root,
            tokens = tokens,
            rawLine = pipeSplit.commandPart,
            device = session.device,
            allowNegation = allowNegation
        )

        return when (walk) {
            is WalkOutcome.Ambiguous -> CliExecutionResult(
                output = "% Ambiguous command: \"${walk.typedCommand}\"",
                promptAfter = session.prompt,
                modeAfter = session.mode,
                status = CliExecutionStatus.AMBIGUOUS
            )
            is WalkOutcome.Invalid -> invalidInput(session, prompt, walk.errorOffset)
            is WalkOutcome.Reached -> {
                val handler = if (walk.isNegated) walk.node.negateExecutor else walk.node.executor
                if (handler == null) {
                    return CliExecutionResult(
                        output = "% Incomplete command.",
                        promptAfter = session.prompt,
                        modeAfter = session.mode,
                        status = CliExecutionStatus.INCOMPLETE
                    )
                }

                // Validate pipe filter before running command if present
                val parsedPipe: PipeParseResult.Valid? = if (pipeSplit.pipeIndex != null && pipeSplit.pipePart != null) {
                    if (!walk.node.allowPipeOutput) {
                        return invalidInput(session, prompt, pipeSplit.pipeIndex)
                    }
                    when (val p = CliPipeFilter.parse(rawFullLine, pipeSplit.pipeIndex, pipeSplit.pipePart)) {
                        is PipeParseResult.Valid -> p
                        is PipeParseResult.Incomplete -> return CliExecutionResult(
                            output = "% Incomplete command.",
                            promptAfter = session.prompt,
                            modeAfter = session.mode,
                            status = CliExecutionStatus.INCOMPLETE
                        )
                        is PipeParseResult.Ambiguous -> return CliExecutionResult(
                            output = "% Ambiguous command: \"${p.typedCommand}\"",
                            promptAfter = session.prompt,
                            modeAfter = session.mode,
                            status = CliExecutionStatus.AMBIGUOUS
                        )
                        is PipeParseResult.Invalid -> return invalidInput(session, prompt, p.errorOffset)
                    }
                } else {
                    null
                }

                val ctx = CliCommandContext(
                    session = session,
                    device = session.device,
                    isNegated = walk.isNegated,
                    rawCommandLine = rawFullLine,
                    args = walk.args
                )
                val actionResult = handler.invoke(ctx)

                if (actionResult.errorOffset != null) {
                    return invalidInput(session, prompt, actionResult.errorOffset)
                }

                if (!isDoExec && actionResult.newMode != null) {
                    session.transitionTo(actionResult.newMode)
                }

                val finalOutput = if (parsedPipe != null && actionResult.allowPipe) {
                    CliPipeFilter.apply(actionResult.output, parsedPipe)
                } else {
                    actionResult.output
                }

                CliExecutionResult(
                    output = finalOutput,
                    promptAfter = session.prompt,
                    modeAfter = session.mode,
                    status = if (actionResult.isError) CliExecutionStatus.ERROR else CliExecutionStatus.SUCCESS
                )
            }
        }
    }

    /**
     * Context-sensitive `?` help.
     * - Inline (`sh?`): no space immediately before `?`. Lists matching keywords at current node.
     * - Spaced (`show ip ?`, `?`): empty or trailing space before `?`. Lists valid next keywords/args + descriptions.
     */
    fun queryHelp(
        session: IosCliSession,
        modeRoot: CommandNode,
        execRoot: CommandNode,
        rawInputWithQuestion: String,
        isConfigMode: Boolean
    ): HelpResult {
        val withoutQuestion = rawInputWithQuestion.removeSuffix("?")
        val inline = withoutQuestion.isNotEmpty() && !withoutQuestion.last().isWhitespace()

        val pipeSplit = CliTokenizer.splitPipe(withoutQuestion)
        if (pipeSplit.pipeIndex != null && pipeSplit.pipePart != null) {
            return HelpResult(
                output = CliPipeFilter.help(pipeSplit.pipePart, inline = inline),
                restoredBuffer = withoutQuestion
            )
        }

        val allTokens = CliTokenizer.tokenize(withoutQuestion)
        // Handle `do ... ?` inside config modes
        if (isConfigMode && allTokens.isNotEmpty() && allTokens[0].text.equals("do", ignoreCase = true)) {
            if (allTokens.size == 1 && inline) {
                return HelpResult(output = "do", restoredBuffer = withoutQuestion)
            }
            val subStart = if (allTokens.size >= 2) allTokens[1].startIndex else withoutQuestion.length
            val subSegment = withoutQuestion.substring(subStart)
            return queryHelpAgainstRoot(
                device = session.device,
                root = execRoot,
                segment = subSegment,
                segmentBaseOffset = subStart,
                inline = inline,
                allowNegation = false,
                includeDoHint = false,
                restoredBuffer = withoutQuestion
            )
        }

        return queryHelpAgainstRoot(
            device = session.device,
            root = modeRoot,
            segment = withoutQuestion,
            segmentBaseOffset = 0,
            inline = inline,
            allowNegation = isConfigMode,
            includeDoHint = isConfigMode,
            restoredBuffer = withoutQuestion
        )
    }

    private fun queryHelpAgainstRoot(
        device: CiscoIosDevice,
        root: CommandNode,
        segment: String,
        segmentBaseOffset: Int,
        inline: Boolean,
        allowNegation: Boolean,
        includeDoHint: Boolean,
        restoredBuffer: String
    ): HelpResult {
        val tokens = CliTokenizer.tokenize(segment, baseOffset = segmentBaseOffset)
        if (inline) {
            val prefixToken = tokens.last()
            val preceding = tokens.dropLast(1)
            val prefixLower = prefixToken.text.lowercase()

            // Inline help at the very first word in config mode can match `no` / `do`
            if (preceding.isEmpty()) {
                val candidates = mutableListOf<String>()
                if (allowNegation && "no".startsWith(prefixLower)) candidates.add("no")
                if (includeDoHint && "do".startsWith(prefixLower)) candidates.add("do")
                root.children
                    .mapNotNull { (it.matcher as? CliMatcher.Keyword)?.name }
                    .filter { it.lowercase().startsWith(prefixLower) }
                    .forEach { candidates.add(it) }
                val distinctSorted = candidates.distinct().sorted()
                val text = if (distinctSorted.isEmpty()) "% Unrecognized command" else distinctSorted.joinToString("  ")
                return HelpResult(output = text, restoredBuffer = restoredBuffer)
            }

            val walk = walkTokens(root, preceding, segment, device, allowNegation)
            return when (walk) {
                is WalkOutcome.Invalid -> HelpResult("% Unrecognized command", restoredBuffer)
                is WalkOutcome.Ambiguous -> HelpResult("% Ambiguous command: \"${walk.typedCommand}\"", restoredBuffer)
                is WalkOutcome.Reached -> {
                    val eligible = eligibleChildren(walk.node, walk.isNegated)
                    val keywordMatches = eligible
                        .mapNotNull { (it.matcher as? CliMatcher.Keyword)?.name }
                        .filter { it.lowercase().startsWith(prefixLower) }
                    val ifaceMatches = eligible
                        .filter { it.matcher is CliMatcher.InterfaceArg }
                        .flatMap { InterfaceArgMatcher.isPartialInterfacePrefix(prefixToken.text, device) }
                    val all = (keywordMatches + ifaceMatches).distinct().sorted()
                    val text = if (all.isEmpty()) "% Unrecognized command" else all.joinToString("  ")
                    HelpResult(output = text, restoredBuffer = restoredBuffer)
                }
            }
        }

        // Spaced help (`?` or `show ip ?`)
        if (tokens.isEmpty()) {
            val lines = mutableListOf<Pair<String, String>>()
            if (includeDoHint) lines.add("do" to "To run exec commands in config mode")
            if (allowNegation) lines.add("no" to "Negate a command or set its defaults")
            for (child in root.children) {
                lines.add(child.matcher.displayToken to child.matcher.helpText)
            }
            return HelpResult(formatHelpColumns(lines), restoredBuffer)
        }

        val walk = walkTokens(root, tokens, segment, device, allowNegation)
        return when (walk) {
            is WalkOutcome.Invalid -> HelpResult("% Unrecognized command", restoredBuffer)
            is WalkOutcome.Ambiguous -> HelpResult("% Ambiguous command: \"${walk.typedCommand}\"", restoredBuffer)
            is WalkOutcome.Reached -> {
                val lines = mutableListOf<Pair<String, String>>()
                for (child in eligibleChildren(walk.node, walk.isNegated)) {
                    lines.add(child.matcher.displayToken to child.matcher.helpText)
                }
                val canExecute = if (walk.isNegated) walk.node.negateExecutor != null else walk.node.executor != null
                if (canExecute && walk.node.allowPipeOutput) {
                    lines.add("|" to "Output modifiers")
                }
                if (canExecute) {
                    lines.add("<cr>" to "")
                }
                val text = if (lines.isEmpty()) "% Unrecognized command" else formatHelpColumns(lines)
                HelpResult(output = text, restoredBuffer = restoredBuffer)
            }
        }
    }

    /**
     * Authentic Cisco IOS `Tab` auto-completion.
     * Completes the token at the end of [buffer] if unambiguous; otherwise returns `beep = true`.
     */
    fun completeTab(
        session: IosCliSession,
        modeRoot: CommandNode,
        execRoot: CommandNode,
        buffer: String,
        isConfigMode: Boolean
    ): TabCompletionResult {
        if (buffer.isBlank() || buffer.last().isWhitespace()) {
            return TabCompletionResult(completedLine = buffer, changed = false, beep = true)
        }

        val pipeSplit = CliTokenizer.splitPipe(buffer)
        if (pipeSplit.pipeIndex != null && pipeSplit.pipePart != null) {
            return CliPipeFilter.completeTab(buffer, pipeSplit.pipeIndex, pipeSplit.pipePart)
        }

        val tokens = CliTokenizer.tokenize(buffer)
        if (tokens.isEmpty()) {
            return TabCompletionResult(completedLine = buffer, changed = false, beep = true)
        }

        // Delegate `do <partial>` completion to Privileged EXEC root
        if (isConfigMode && tokens.size >= 2 && tokens[0].text.equals("do", ignoreCase = true)) {
            return completeTabAgainstRoot(
                device = session.device,
                root = execRoot,
                fullBuffer = buffer,
                tokens = tokens.drop(1),
                allowNegation = false,
                includeDo = false
            )
        }

        return completeTabAgainstRoot(
            device = session.device,
            root = modeRoot,
            fullBuffer = buffer,
            tokens = tokens,
            allowNegation = isConfigMode,
            includeDo = isConfigMode
        )
    }

    private fun completeTabAgainstRoot(
        device: CiscoIosDevice,
        root: CommandNode,
        fullBuffer: String,
        tokens: List<CliToken>,
        allowNegation: Boolean,
        includeDo: Boolean
    ): TabCompletionResult {
        val lastToken = tokens.last()
        val preceding = tokens.dropLast(1)
        val prefixLower = lastToken.text.lowercase()

        if (preceding.isEmpty()) {
            val candidates = mutableListOf<String>()
            if (allowNegation && "no".startsWith(prefixLower)) candidates.add("no")
            if (includeDo && "do".startsWith(prefixLower)) candidates.add("do")
            root.children
                .mapNotNull { (it.matcher as? CliMatcher.Keyword)?.name }
                .filter { it.lowercase().startsWith(prefixLower) }
                .forEach { candidates.add(it) }
            val distinct = candidates.distinct()
            val exact = distinct.firstOrNull { it.equals(prefixLower, ignoreCase = true) }
            val chosen = exact ?: distinct.singleOrNull()
            return if (chosen != null) {
                val updated = fullBuffer.substring(0, lastToken.startIndex) + chosen + " "
                TabCompletionResult(completedLine = updated, changed = true, beep = false)
            } else {
                TabCompletionResult(completedLine = fullBuffer, changed = false, beep = true)
            }
        }

        val walk = walkTokens(root, preceding, fullBuffer, device, allowNegation)
        if (walk !is WalkOutcome.Reached) {
            return TabCompletionResult(completedLine = fullBuffer, changed = false, beep = true)
        }

        val eligible = eligibleChildren(walk.node, walk.isNegated)
        val keywordMatches = eligible
            .mapNotNull { (it.matcher as? CliMatcher.Keyword)?.name }
            .filter { it.lowercase().startsWith(prefixLower) }

        val exactKw = keywordMatches.firstOrNull { it.equals(prefixLower, ignoreCase = true) }
        val chosenKw = exactKw ?: keywordMatches.singleOrNull()
        if (chosenKw != null) {
            val updated = fullBuffer.substring(0, lastToken.startIndex) + chosenKw + " "
            return TabCompletionResult(completedLine = updated, changed = true, beep = false)
        }

        if (keywordMatches.size > 1) {
            return TabCompletionResult(completedLine = fullBuffer, changed = false, beep = true)
        }

        // Try completing an interface name (e.g. `fa0/1` -> `FastEthernet0/1`)
        val hasIfaceChild = eligible.any { it.matcher is CliMatcher.InterfaceArg }
        if (hasIfaceChild) {
            val ifaceCandidates = InterfaceArgMatcher.isPartialInterfacePrefix(lastToken.text, device).distinct()
            if (ifaceCandidates.size == 1) {
                val updated = fullBuffer.substring(0, lastToken.startIndex) + ifaceCandidates.single() + " "
                return TabCompletionResult(completedLine = updated, changed = true, beep = false)
            }
        }

        return TabCompletionResult(completedLine = fullBuffer, changed = false, beep = true)
    }

    private fun walkTokens(
        root: CommandNode,
        tokens: List<CliToken>,
        rawLine: String,
        device: CiscoIosDevice,
        allowNegation: Boolean
    ): WalkOutcome {
        var current = root
        var index = 0
        var isNegated = false
        val args = LinkedHashMap<String, Any>()

        if (allowNegation && tokens.isNotEmpty() && tokens[0].text.equals("no", ignoreCase = true)) {
            isNegated = true
            index = 1
        }

        while (index < tokens.size) {
            val token = tokens[index]
            val candidates = eligibleChildren(current, isNegated)

            // 1. Check keyword children first with Cisco shortest-unique-prefix rules
            val keywordNodes = candidates.filter { it.matcher is CliMatcher.Keyword }
            val matchingKeywords = keywordNodes.filter {
                (it.matcher as CliMatcher.Keyword).name.lowercase().startsWith(token.text.lowercase())
            }
            if (matchingKeywords.size == 1) {
                current = matchingKeywords.single()
                index++
                continue
            }
            if (matchingKeywords.size > 1) {
                val exact = matchingKeywords.firstOrNull {
                    (it.matcher as CliMatcher.Keyword).name.equals(token.text, ignoreCase = true)
                }
                if (exact != null) {
                    current = exact
                    index++
                    continue
                }
                return WalkOutcome.Ambiguous(rawLine.trim())
            }

            // 2. Try typed argument matchers in deterministic specificity order
            val argNodes = candidates.filter { it.matcher !is CliMatcher.Keyword }
            var matchedNode: CommandNode? = null
            var consumed = 1

            for (candidate in argNodes) {
                when (val m = candidate.matcher) {
                    is CliMatcher.Ipv4Arg -> {
                        val parsed = Ipv4Address.parseOrNull(token.text)
                        if (parsed != null) {
                            args[m.key] = parsed
                            matchedNode = candidate
                            break
                        }
                    }
                    is CliMatcher.SubnetMaskArg -> {
                        val parsed = SubnetMask.parseOrNull(token.text)
                        if (parsed != null) {
                            args[m.key] = parsed
                            matchedNode = candidate
                            break
                        }
                    }
                    is CliMatcher.MacArg -> {
                        val parsed = MacAddress.parseOrNull(token.text)
                        if (parsed != null) {
                            args[m.key] = parsed
                            matchedNode = candidate
                            break
                        }
                    }
                    is CliMatcher.IntRangeArg -> {
                        val parsed = token.text.toIntOrNull()
                        if (parsed != null && parsed in m.min..m.max) {
                            args[m.key] = parsed
                            matchedNode = candidate
                            break
                        }
                    }
                    is CliMatcher.InterfaceArg -> {
                        val match = InterfaceArgMatcher.tryMatch(tokens, index, device, m.allowSubinterface)
                        if (match != null) {
                            args[m.key] = match.first
                            consumed = match.second
                            matchedNode = candidate
                            break
                        }
                    }
                    is CliMatcher.WordArg -> {
                        args[m.key] = token.text
                        matchedNode = candidate
                        break
                    }
                    is CliMatcher.RestOfLineArg -> {
                        val rest = rawLine.substring(token.startIndex).trimEnd()
                        args[m.key] = rest
                        args["${m.key}__offset"] = token.startIndex
                        matchedNode = candidate
                        consumed = tokens.size - index
                        break
                    }
                    is CliMatcher.Keyword, CliMatcher.Root -> Unit
                }
            }

            if (matchedNode == null) {
                return WalkOutcome.Invalid(token.startIndex)
            }
            current = matchedNode
            index += consumed
        }

        return WalkOutcome.Reached(node = current, args = args, isNegated = isNegated)
    }

    private fun eligibleChildren(node: CommandNode, isNegated: Boolean): List<CommandNode> =
        if (isNegated) node.children.filter { it.supportsNegationSubtree() } else node.children

    private fun formatHelpColumns(entries: List<Pair<String, String>>): String {
        val sorted = entries.sortedWith(
            compareBy<Pair<String, String>> { (tok, _) ->
                when {
                    tok == "<cr>" -> 3
                    tok == "|" -> 2
                    tok.startsWith("<") || tok.all { it.isUpperCase() || it == '.' } -> 1
                    else -> 0
                }
            }.thenBy { it.first }
        )
        val width = (sorted.maxOfOrNull { it.first.length } ?: 8).coerceAtLeast(10) + 2
        return sorted.joinToString("\n") { (token, desc) ->
            if (desc.isEmpty()) "  $token" else "  ${token.padEnd(width)}$desc"
        }
    }

    private fun invalidInput(
        session: IosCliSession,
        prompt: String,
        errorOffset: Int
    ): CliExecutionResult {
        val caretSpaces = " ".repeat((prompt.length + errorOffset).coerceAtLeast(0))
        val msg = "$caretSpaces^\n% Invalid input detected at '^' marker."
        return CliExecutionResult(
            output = msg,
            promptAfter = session.prompt,
            modeAfter = session.mode,
            status = CliExecutionStatus.INVALID_INPUT,
            errorOffset = errorOffset
        )
    }
}
