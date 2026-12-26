package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.SubnetMask

/**
 * Typed argument matcher for a node in the Cisco IOS command trie.
 */
sealed interface CliMatcher {
    val displayToken: String
    val helpText: String

    data class Keyword(
        val name: String,
        override val helpText: String
    ) : CliMatcher {
        override val displayToken: String get() = name
    }

    data class Ipv4Arg(
        val key: String,
        override val displayToken: String = "A.B.C.D",
        override val helpText: String = "IP address"
    ) : CliMatcher

    data class SubnetMaskArg(
        val key: String,
        override val displayToken: String = "A.B.C.D",
        override val helpText: String = "Subnet mask"
    ) : CliMatcher

    data class MacArg(
        val key: String,
        override val displayToken: String = "H.H.H",
        override val helpText: String = "48 bit mac address"
    ) : CliMatcher

    data class IntRangeArg(
        val key: String,
        val min: Int,
        val max: Int,
        override val displayToken: String = "<$min-$max>",
        override val helpText: String
    ) : CliMatcher

    data class InterfaceArg(
        val key: String,
        val allowSubinterface: Boolean = false,
        override val displayToken: String = "INTERFACE",
        override val helpText: String = "Interface name (e.g. Fa0/1, Gi0/0)"
    ) : CliMatcher

    data class WordArg(
        val key: String,
        override val displayToken: String = "WORD",
        override val helpText: String
    ) : CliMatcher

    data class RestOfLineArg(
        val key: String,
        override val displayToken: String = "LINE",
        override val helpText: String
    ) : CliMatcher

    /**
     * Root sentinel matcher (never matched against user input).
     */
    data object Root : CliMatcher {
        override val displayToken: String = ""
        override val helpText: String = ""
    }
}

/**
 * Context passed to a matched command executor with parsed typed arguments.
 */
class CliCommandContext(
    val session: IosCliSession,
    val device: CiscoIosDevice,
    val isNegated: Boolean,
    val rawCommandLine: String,
    val args: Map<String, Any>
) {
    fun getString(key: String): String = args[key] as String
    fun getStringOrNull(key: String): String? = args[key] as? String
    fun getInt(key: String): Int = args[key] as Int
    fun getIntOrNull(key: String): Int? = args[key] as? Int
    fun getIpv4(key: String): Ipv4Address = args[key] as Ipv4Address
    fun getSubnetMask(key: String): SubnetMask = args[key] as SubnetMask
    fun getMac(key: String): MacAddress = args[key] as MacAddress
    fun getInterface(key: String): InterfaceName = args[key] as InterfaceName
    fun getInterfaceOrNull(key: String): InterfaceName? = args[key] as? InterfaceName
}

/**
 * Result returned by an individual command handler before pipe filtering / prompt rendering.
 */
data class CliActionResult(
    val output: String = "",
    val newMode: CliMode? = null,
    val isError: Boolean = false,
    val errorOffset: Int? = null,
    val allowPipe: Boolean = true
)

/**
 * Node in the declarative Cisco IOS command trie.
 */
class CommandNode(
    val matcher: CliMatcher,
    val negatable: Boolean = false,
    val allowPipeOutput: Boolean = false,
    var executor: ((CliCommandContext) -> CliActionResult)? = null,
    var negateExecutor: ((CliCommandContext) -> CliActionResult)? = null
) {
    val children: MutableList<CommandNode> = mutableListOf()

    fun keyword(
        name: String,
        help: String,
        negatable: Boolean = false,
        allowPipe: Boolean = false,
        executor: ((CliCommandContext) -> CliActionResult)? = null,
        negateExecutor: ((CliCommandContext) -> CliActionResult)? = null,
        block: CommandNode.() -> Unit = {}
    ): CommandNode {
        val existing = children.firstOrNull {
            val m = it.matcher
            m is CliMatcher.Keyword && m.name.equals(name, ignoreCase = true)
        }
        val node = existing ?: CommandNode(
            matcher = CliMatcher.Keyword(name, help),
            negatable = negatable || negateExecutor != null,
            allowPipeOutput = allowPipe,
            executor = executor,
            negateExecutor = negateExecutor
        ).also { children.add(it) }

        if (executor != null) node.executor = executor
        if (negateExecutor != null) node.negateExecutor = negateExecutor
        node.block()
        return node
    }

    fun arg(
        matcher: CliMatcher,
        negatable: Boolean = false,
        allowPipe: Boolean = false,
        executor: ((CliCommandContext) -> CliActionResult)? = null,
        negateExecutor: ((CliCommandContext) -> CliActionResult)? = null,
        block: CommandNode.() -> Unit = {}
    ): CommandNode {
        val existing = children.firstOrNull { it.matcher == matcher }
        val node = existing ?: CommandNode(
            matcher = matcher,
            negatable = negatable || negateExecutor != null,
            allowPipeOutput = allowPipe,
            executor = executor,
            negateExecutor = negateExecutor
        ).also { children.add(it) }

        if (executor != null) node.executor = executor
        if (negateExecutor != null) node.negateExecutor = negateExecutor
        node.block()
        return node
    }

    /**
     * Returns true if this node or any descendant supports the `no` prefix.
     */
    fun supportsNegationSubtree(): Boolean =
        negatable || negateExecutor != null || children.any { it.supportsNegationSubtree() }

    companion object {
        fun root(block: CommandNode.() -> Unit): CommandNode =
            CommandNode(CliMatcher.Root).apply(block)
    }
}

/**
 * Result of pressing `?` for inline or spaced context-sensitive help.
 */
data class HelpResult(
    val output: String,
    val restoredBuffer: String
)

/**
 * Result of pressing `Tab` for unambiguous Cisco auto-completion.
 */
data class TabCompletionResult(
    val completedLine: String,
    val changed: Boolean,
    val beep: Boolean
)

/**
 * Result of executing a full command line via [IosCliSession.execute].
 */
data class CliExecutionResult(
    val output: String,
    val promptAfter: String,
    val modeAfter: CliMode,
    val status: CliExecutionStatus,
    val errorOffset: Int? = null
)

enum class CliExecutionStatus {
    SUCCESS,
    EMPTY,
    INCOMPLETE,
    AMBIGUOUS,
    INVALID_INPUT,
    AUTH_PROMPT,
    AUTH_FAILED,
    ERROR
}

internal object InterfaceArgMatcher {
    /**
     * Attempts to match an interface specification starting at [tokenIndex].
     * Supports both single-token (`fa0/1`, `Gi0/0.10`) and two-token (`fa 0/1`, `GigabitEthernet 0/0`).
     * Returns `(resolvedInterfaceName, tokensConsumed)` or `null` if invalid/not found on [device].
     */
    fun tryMatch(
        tokens: List<CliToken>,
        tokenIndex: Int,
        device: CiscoIosDevice,
        allowSubinterface: Boolean
    ): Pair<InterfaceName, Int>? {
        val first = tokens[tokenIndex].text
        // Try single-token first (e.g. fa0/1, Gi0/0.10)
        InterfaceName.parseOrNull(first)?.let { parsed ->
            if (isValidForDevice(parsed, device, allowSubinterface)) {
                return parsed to 1
            }
        }
        // Try two-token form (e.g. fa 0/1, gigabitethernet 0/0.10)
        if (tokenIndex + 1 < tokens.size) {
            val type = InterfaceType.matchPrefix(first)
            val second = tokens[tokenIndex + 1].text
            if (type != null && second.matches(Regex("^[0-9]+(?:/[0-9]+)*(?:\\.[0-9]+)?$"))) {
                val parsed = InterfaceName(type, second)
                if (isValidForDevice(parsed, device, allowSubinterface)) {
                    return parsed to 2
                }
            }
        }
        return null
    }

    private fun isValidForDevice(
        candidate: InterfaceName,
        device: CiscoIosDevice,
        allowSubinterface: Boolean
    ): Boolean {
        if (device.getInterface(candidate) != null) return true
        if (allowSubinterface && (candidate.type == InterfaceType.LOOPBACK || candidate.type == InterfaceType.TUNNEL)) {
            val num = candidate.slotPort.toIntOrNull()
            return num != null && num >= 0
        }
        if (allowSubinterface && candidate.type == InterfaceType.VLAN && device is com.mobiletracer.engine.device.MultilayerSwitchDevice) {
            val vid = candidate.slotPort.toIntOrNull()
            return vid != null && vid in 1..4094
        }
        if (allowSubinterface && candidate.slotPort.contains('.')) {
            val parentSlot = candidate.slotPort.substringBefore('.')
            val parentName = InterfaceName(candidate.type, parentSlot)
            return device.getInterface(parentName) != null
        }
        return false
    }

    fun isPartialInterfacePrefix(text: String, device: CiscoIosDevice): List<String> {
        val lower = text.lowercase()
        val matchingTypes = (device.interfaces.keys.map { it.type.canonicalPrefix } + listOf("Loopback", "Tunnel"))
            .distinct()
            .filter { it.lowercase().startsWith(lower) }
        if (matchingTypes.isNotEmpty()) return matchingTypes

        val parsed = InterfaceName.parseOrNull(text)
        if (parsed != null && device.getInterface(parsed) != null) {
            return listOf(parsed.canonical)
        }
        return emptyList()
    }
}
