package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSession
import com.mobiletracer.engine.model.Ipv4Address

/**
 * Result of executing a command in a PC's desktop command prompt (`C:\>`).
 */
data class PcCommandResult(
    val immediateOutput: String = "",
    val clearScreen: Boolean = false,
    val isAsyncRunning: Boolean = false
)

/**
 * Authentic end-device Desktop Command Prompt (`C:\>`) bound to a live [PcDevice].
 *
 * Supported commands:
 * - `ipconfig` / `ipconfig /all`
 * - `arp -a` / `arp -d`
 * - `ping <ip>` / `ping -n <count> <ip>` / `ping -t <ip>`
 * - `tracert <ip>`
 * - `help` / `cls`
 *
 * Every network probe sends real Ethernet/ARP/IPv4/ICMP packets across the [com.mobiletracer.engine.sim.SimulationEngine].
 */
class PcCommandPrompt(
    val pc: PcDevice
) {
    private var activePing: PingSession? = null

    val isBusy: Boolean get() = activePing != null && activePing?.isFinished == false

    fun cancelActiveCommand(onOutputLine: (String) -> Unit = {}) {
        val current = activePing ?: return
        activePing = null
        val summary = current.cancel()
        onOutputLine("^C")
        onOutputLine("Ping statistics for ${summary.targetIp}:")
        onOutputLine("    Packets: Sent = ${summary.sent}, Received = ${summary.received}, Lost = ${summary.lost} (${summary.lossPercent}% loss),")
        if (summary.minRttMs != null && summary.maxRttMs != null && summary.avgRttMs != null) {
            onOutputLine("Approximate round trip times in milli-seconds:")
            onOutputLine("    Minimum = ${summary.minRttMs}ms, Maximum = ${summary.maxRttMs}ms, Average = ${summary.avgRttMs}ms")
        }
    }

    /**
     * Executes a PC desktop command. For asynchronous packet-driven commands (`ping`, `tracert`),
     * lines stream into [onAsyncLine] as real replies arrive from the simulation engine, and
     * [onAsyncComplete] fires when finished.
     */
    fun execute(
        rawCommand: String,
        onAsyncLine: (String) -> Unit = {},
        onAsyncComplete: () -> Unit = {}
    ): PcCommandResult {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return PcCommandResult()

        val tokens = trimmed.split(Regex("\\s+"))
        val cmd = tokens[0].lowercase()

        return when (cmd) {
            "help", "?" -> PcCommandResult(
                immediateOutput = buildString {
                    appendLine("Mobile Tracer PC Command Prompt:")
                    appendLine("  ipconfig [/all]           Display IPv4 interface configuration")
                    appendLine("  arp -a | arp -d           Display or clear the ARP cache")
                    appendLine("  ping [-n count] [-t] IP   Send real ICMP Echo Requests")
                    appendLine("  tracert IP                Trace route using incrementing-TTL ICMP probes")
                    appendLine("  cls                       Clear screen")
                    append("  help                      Show this help message")
                }
            )
            "cls", "clear" -> PcCommandResult(clearScreen = true)
            "ipconfig" -> handleIpConfig(tokens.drop(1))
            "arp" -> handleArp(tokens.drop(1))
            "ping" -> handlePing(tokens.drop(1), onAsyncLine, onAsyncComplete)
            "tracert", "traceroute" -> handleTracert(tokens.drop(1), onAsyncLine, onAsyncComplete)
            else -> PcCommandResult(
                immediateOutput = "'${tokens[0]}' is not recognized as an internal or external command."
            )
        }
    }

    private fun handleIpConfig(args: List<String>): PcCommandResult {
        if (args.isEmpty()) {
            return PcCommandResult(
                immediateOutput = buildString {
                    appendLine("FastEthernet0 Connection:")
                    appendLine("   IPv4 Address. . . . . . . . . . . : ${pc.ipv4Address?.address ?: "0.0.0.0"}")
                    appendLine("   Subnet Mask . . . . . . . . . . . : ${pc.ipv4Address?.mask ?: "0.0.0.0"}")
                    append("   Default Gateway . . . . . . . . . : ${pc.defaultGateway ?: "0.0.0.0"}")
                }
            )
        }
        if (args.size == 1 && args[0].equals("/all", ignoreCase = true)) {
            return PcCommandResult(immediateOutput = pc.formatIpConfig().trimEnd())
        }
        return PcCommandResult(immediateOutput = "Usage: ipconfig [/all]")
    }

    private fun handleArp(args: List<String>): PcCommandResult {
        val nowMs = pc.topology?.engine?.currentTimeMs ?: 0L
        return when {
            args.size == 1 && args[0].equals("-a", ignoreCase = true) -> {
                val entries = pc.arpProcess.allEntries(nowMs)
                val out = if (entries.isEmpty()) {
                    "No ARP Entries Found"
                } else {
                    "Interface: ${pc.ipv4Address?.address ?: "0.0.0.0"} --- 0x1\n" +
                        pc.arpProcess.formatArpTable(nowMs).trimEnd()
                }
                PcCommandResult(immediateOutput = out)
            }
            args.size == 1 && args[0].equals("-d", ignoreCase = true) -> {
                pc.arpProcess.clearDynamic()
                PcCommandResult(immediateOutput = "Dynamic ARP cache entries cleared.")
            }
            else -> PcCommandResult(immediateOutput = "Usage: arp -a | arp -d")
        }
    }

    private fun handlePing(
        args: List<String>,
        onAsyncLine: (String) -> Unit,
        onAsyncComplete: () -> Unit
    ): PcCommandResult {
        if (args.isEmpty()) {
            return PcCommandResult(immediateOutput = "Usage: ping [-t] [-n count] target_ip")
        }
        var count = 4
        var targetToken: String? = null
        var i = 0
        while (i < args.size) {
            when (args[i].lowercase()) {
                "-t" -> count = 1_000
                "-n" -> {
                    val next = args.getOrNull(i + 1)?.toIntOrNull()
                    if (next == null || next <= 0) {
                        return PcCommandResult(immediateOutput = "Bad value for option -n, valid range is from 1 to 4294967295.")
                    }
                    count = next
                    i++
                }
                else -> targetToken = args[i]
            }
            i++
        }
        val targetIp = targetToken?.let { Ipv4Address.parseOrNull(it) }
            ?: return PcCommandResult(immediateOutput = "Ping request could not find host '${targetToken ?: ""}'. Please check the IPv4 address.")

        if (pc.topology?.engine == null) {
            return PcCommandResult(immediateOutput = "PC is not connected to a simulation engine.")
        }

        val header = "Pinging ${targetIp.toDottedDecimal()} with 32 bytes of data:\n"
        activePing = pc.startPing(
            targetIp = targetIp,
            count = count,
            timeoutMs = 1_500L,
            intervalMs = 600L,
            onProbeComplete = { probe ->
                val line = when (probe.status) {
                    PingReplyStatus.SUCCESS -> {
                        val rtt = if ((probe.rttMs ?: 0L) < 1L) "<1ms" else "${probe.rttMs}ms"
                        "Reply from ${probe.responderIp}: bytes=${probe.bytes} time=$rtt TTL=${probe.ttl}"
                    }
                    PingReplyStatus.REQUEST_TIMED_OUT -> "Request timed out."
                    PingReplyStatus.DESTINATION_UNREACHABLE ->
                        "Reply from ${probe.responderIp ?: targetIp}: Destination host unreachable."
                    PingReplyStatus.TTL_EXCEEDED ->
                        "Reply from ${probe.responderIp ?: targetIp}: TTL expired in transit."
                }
                onAsyncLine(line)
            },
            onSessionComplete = { summary ->
                activePing = null
                onAsyncLine("")
                onAsyncLine("Ping statistics for ${summary.targetIp}:")
                onAsyncLine("    Packets: Sent = ${summary.sent}, Received = ${summary.received}, Lost = ${summary.lost} (${summary.lossPercent}% loss),")
                if (summary.minRttMs != null && summary.maxRttMs != null && summary.avgRttMs != null) {
                    onAsyncLine("Approximate round trip times in milli-seconds:")
                    onAsyncLine("    Minimum = ${summary.minRttMs}ms, Maximum = ${summary.maxRttMs}ms, Average = ${summary.avgRttMs}ms")
                }
                onAsyncComplete()
            }
        )
        return PcCommandResult(immediateOutput = header, isAsyncRunning = true)
    }

    private fun handleTracert(
        args: List<String>,
        onAsyncLine: (String) -> Unit,
        onAsyncComplete: () -> Unit
    ): PcCommandResult {
        if (args.size != 1) {
            return PcCommandResult(immediateOutput = "Usage: tracert target_ip")
        }
        val targetIp = Ipv4Address.parseOrNull(args[0])
            ?: return PcCommandResult(immediateOutput = "Unable to resolve target system name '${args[0]}'.")

        if (pc.topology?.engine == null) {
            return PcCommandResult(immediateOutput = "PC is not connected to a simulation engine.")
        }

        val header = "Tracing route to ${targetIp.toDottedDecimal()} over a maximum of 15 hops:\n"
        pc.startTracert(
            targetIp = targetIp,
            maxHops = 15,
            timeoutMs = 1_000L,
            onHopComplete = { hop -> onAsyncLine(hop.formatLine()) },
            onComplete = {
                onAsyncLine("")
                onAsyncLine("Trace complete.")
                onAsyncComplete()
            }
        )
        return PcCommandResult(immediateOutput = header, isAsyncRunning = true)
    }
}
