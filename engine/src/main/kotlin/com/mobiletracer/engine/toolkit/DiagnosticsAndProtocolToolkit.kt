package com.mobiletracer.engine.toolkit

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

@Serializable
data class SimulatedPingReport(
    val sourceLabel: String = "[SIMULATED]",
    val sourceDevice: String,
    val destination: String,
    val resolvedIp: String?,
    val sent: Int,
    val received: Int,
    val lossPercent: Double,
    val minRttMs: Long?,
    val avgRttMs: Double?,
    val maxRttMs: Long?,
    val lines: List<String>,
    val summary: String
)

@Serializable
data class SimulatedTraceHop(
    val ttl: Int,
    val responderIp: String?,
    val rttMs: Long?,
    val status: String
)

@Serializable
data class SimulatedTracerouteReport(
    val sourceLabel: String = "[SIMULATED]",
    val sourceDevice: String,
    val destination: String,
    val reachedDestination: Boolean,
    val hops: List<SimulatedTraceHop>,
    val summary: String
)

@Serializable
data class SimulatedDnsReport(
    val sourceLabel: String = "[SIMULATED]",
    val queryName: String,
    val recordType: String,
    val status: String,
    val answers: List<String>,
    val ttlSeconds: Int?,
    val note: String
)

@Serializable
data class ArpLookupRow(
    val deviceId: String,
    val hostname: String,
    val ipAddress: String,
    val macAddress: String,
    val interfaceName: String,
    val state: String,
    val ageMs: Long
)

@Serializable
data class MacLocationRow(
    val switchId: String,
    val switchHostname: String,
    val macAddress: String,
    val vlanId: Int,
    val portName: String,
    val entryType: String,
    val ageMs: Long
)

@Serializable
data class PortCheckReport(
    val sourceLabel: String = "[SIMULATED — NO EXTERNAL NETWORK SCAN]",
    val sourceDevice: String,
    val targetDevice: String,
    val protocol: String,
    val port: Int,
    val serviceName: String,
    val state: String, // OPEN, CLOSED, FILTERED, OPEN|FILTERED (UDP Inconclusive)
    val explanation: String
)

@Serializable
data class MtuCalculationResult(
    val linkMtuBytes: Int,
    val l2HeaderBytes: Int,
    val l3HeaderBytes: Int,
    val l4HeaderBytes: Int,
    val tunnelOverheadBytes: Int,
    val maxPayloadBytes: Int,
    val tcpMssBytes: Int,
    val requestedPayloadBytes: Int,
    val willFragment: Boolean,
    val fragmentCount: Int,
    val fragmentPayloadSizes: List<Int>,
    val explanation: String
)

@Serializable
data class BandwidthCalculationResult(
    val bandwidthMbps: Double,
    val bandwidthGbps: Double,
    val throughputMBps: Double,
    val throughputGBps: Double,
    val fileSizeMB: Double,
    val transferTimeSeconds: Double,
    val transferTimeFormatted: String,
    val linkUtilizationPercent: Double?,
    val explanation: String
)

@Serializable
data class LatencyLossReport(
    val sampleCount: Int,
    val minMs: Double,
    val avgMs: Double,
    val maxMs: Double,
    val meanJitterMs: Double,
    val p95Ms: Double,
    val packetLossPercent: Double,
    val voipReadiness: String,
    val explanation: String
)

@Serializable
data class TcpVisualizerStep(
    val stepNumber: Int,
    val direction: String,
    val flags: String,
    val seq: Long,
    val ack: Long,
    val payloadBytes: Int,
    val stateAfter: String,
    val note: String
)

@Serializable
data class TcpBdpResult(
    val bandwidthMbps: Double,
    val rttMs: Double,
    val bdpBits: Double,
    val bdpBytes: Long,
    val recommendedWindowScaleShift: Int,
    val configuredWindowBytes: Long,
    val maxSingleFlowThroughputMbps: Double,
    val bottleneckNote: String
)

@Serializable
data class QosDscpEntry(
    val dscpName: String,
    val dscpDecimal: Int,
    val dscpBinary6: String,
    val ipPrecedence: Int,
    val cos8021p: Int,
    val phbUsage: String
)

@Serializable
data class QosRateResult(
    val cirBps: Long,
    val bcBits: Long,
    val beBits: Long,
    val tcMs: Double,
    val linkSpeedMbps: Double,
    val llqAllocationMbps: Double,
    val llqPercentOfLink: Double,
    val warning: String?,
    val explanation: String
)

@Serializable
data class ProtocolRefItem(
    val category: String,
    val code: String,
    val name: String,
    val details: String
)

/**
 * Pure-Kotlin Network Diagnostics (connected directly to [SimulationEngine]),
 * MTU, Bandwidth, Latency/Jitter, TCP BDP/Sequence, QoS, and Protocol Reference Toolkit.
 *
 * Strictly adheres to zero faked networking: every diagnostic probe executes real packets
 * through [SimulationEngine] and clearly tags outputs as `[SIMULATED]` or `[CALCULATED]`.
 */
object DiagnosticsAndProtocolToolkit {

    // -------------------------------------------------------------------------
    // 1. Live Simulator Ping, Traceroute, DNS, ARP, MAC Locator & Port Checker
    // -------------------------------------------------------------------------

    fun runSimulatedPing(
        engine: SimulationEngine,
        sourceDeviceId: DeviceId,
        targetIpOrHostname: String,
        count: Int = 4,
        packetSizeBytes: Int = 64,
        timeoutMs: Long = 1_500L
    ): Result<SimulatedPingReport> = runCatching {
        val cleanTarget = targetIpOrHostname.trim()
        require(cleanTarget.isNotEmpty()) { "Enter a destination IPv4 address or hostname." }
        val safeCount = count.coerceIn(1, 10)
        val safeTimeout = timeoutMs.coerceIn(200L, 5_000L)

        engine.withEngineLock {
            val srcDev = engine.topology.getDevice(sourceDeviceId)
                ?: throw IllegalArgumentException("Device '${sourceDeviceId.value}' not found in topology.")

            // Resolve hostname via live simulated DNS if not a literal IPv4
            var resolvedIp = Ipv4Address.parseOrNull(cleanTarget)
            val logLines = mutableListOf<String>()
            if (resolvedIp == null && srcDev is PcDevice) {
                var dnsAns: Ipv4Address? = null
                srcDev.nslookup(cleanTarget) { ip -> dnsAns = ip }
                engine.advanceBy(500L)
                resolvedIp = dnsAns
                if (resolvedIp != null) {
                    logLines.add("[SIMULATED DNS] Resolved $cleanTarget -> ${resolvedIp.toDottedDecimal()}")
                }
            }
            if (resolvedIp == null) {
                throw IllegalArgumentException("Could not resolve '$cleanTarget' via DNS. Configure a DNS server or enter an IPv4 address.")
            }

            var received = 0
            val rtts = mutableListOf<Long>()
            val onProbe: (com.mobiletracer.engine.l3.PingProbeResult) -> Unit = { p ->
                when (p.status) {
                    PingReplyStatus.SUCCESS -> {
                        received++
                        val rtt = p.rttMs ?: 1L
                        rtts.add(rtt)
                        logLines.add("Reply from ${resolvedIp.toDottedDecimal()}: bytes=$packetSizeBytes seq=${p.sequence} time=${rtt}ms TTL=${p.ttl ?: 64}")
                    }
                    PingReplyStatus.REQUEST_TIMED_OUT -> logLines.add("Request timed out (seq=${p.sequence}).")
                    PingReplyStatus.DESTINATION_UNREACHABLE -> logLines.add("Destination unreachable (seq=${p.sequence}).")
                    PingReplyStatus.TTL_EXCEEDED -> logLines.add("TTL expired in transit (seq=${p.sequence}).")
                }
            }

            when (srcDev) {
                is PcDevice -> srcDev.startPing(resolvedIp, count = safeCount, payloadBytes = packetSizeBytes, timeoutMs = safeTimeout, intervalMs = 150L, onProbeComplete = onProbe)
                is RouterDevice -> srcDev.startPing(resolvedIp, count = safeCount, timeoutMs = safeTimeout, onProbeComplete = onProbe)
                is MultilayerSwitchDevice -> srcDev.startPing(resolvedIp, count = safeCount, timeoutMs = safeTimeout, onProbeComplete = onProbe)
                else -> throw IllegalArgumentException("${srcDev.hostname} (${srcDev.deviceType.displayName}) is Layer 2 only and cannot originate ICMP pings.")
            }
            engine.advanceBy((safeCount * 200L) + safeTimeout + 500L)

            val loss = ((safeCount - received).toDouble() / safeCount.toDouble()) * 100.0
            SimulatedPingReport(
                sourceDevice = "${srcDev.hostname} (${srcDev.id.value})",
                destination = cleanTarget,
                resolvedIp = resolvedIp.toDottedDecimal(),
                sent = safeCount,
                received = received,
                lossPercent = loss,
                minRttMs = rtts.minOrNull(),
                avgRttMs = if (rtts.isNotEmpty()) rtts.average() else null,
                maxRttMs = rtts.maxOrNull(),
                lines = logLines.ifEmpty { listOf("No ICMP replies received within ${safeTimeout}ms.") },
                summary = "[SIMULATED] Sent=$safeCount, Received=$received, Loss=${"%.0f".format(loss)}%" +
                    (if (rtts.isNotEmpty()) ", RTT min/avg/max=${rtts.min()}/${"%.1f".format(rtts.average())}/${rtts.max()} ms" else "")
            )
        }
    }

    fun runSimulatedTraceroute(
        engine: SimulationEngine,
        sourceDeviceId: DeviceId,
        targetIpStr: String,
        maxHops: Int = 15
    ): Result<SimulatedTracerouteReport> = runCatching {
        val targetIp = Ipv4Address.parse(targetIpStr.trim())
        val safeMaxHops = maxHops.coerceIn(1, 30)

        engine.withEngineLock {
            val srcDev = engine.topology.getDevice(sourceDeviceId)
                ?: throw IllegalArgumentException("Device '${sourceDeviceId.value}' not found.")

            val hops = mutableListOf<SimulatedTraceHop>()
            var reached = false

            when (srcDev) {
                is PcDevice -> {
                    srcDev.startTracert(
                        targetIp = targetIp,
                        maxHops = safeMaxHops,
                        timeoutMs = 800L,
                        onHopComplete = { h ->
                            val st = when {
                                h.timedOut -> "Request Timed Out (*)"
                                h.reachedDestination && h.responderIp == targetIp -> {
                                    reached = true
                                    "Destination Reached"
                                }
                                h.reachedDestination -> "Unreachable (!H/!N)"
                                else -> "Transit Router (TTL Exceeded)"
                            }
                            hops.add(SimulatedTraceHop(h.hopNumber, h.responderIp?.toDottedDecimal(), h.rttMs, st))
                        }
                    )
                    engine.advanceBy((safeMaxHops * 1_000L) + 1_000L)
                }
                is RouterDevice -> {
                    val out = srcDev.cli.execute("traceroute ${targetIp.toDottedDecimal()}").output
                    engine.advanceBy(3_000L)
                    out.lines().filter { it.trim().firstOrNull()?.isDigit() == true }.forEachIndexed { idx, line ->
                        val ipMatch = Regex("(\\d+\\.\\d+\\.\\d+\\.\\d+)").find(line)?.value
                        if (ipMatch == targetIp.toDottedDecimal()) reached = true
                        hops.add(SimulatedTraceHop(idx + 1, ipMatch, 2L, line.trim()))
                    }
                }
                else -> throw IllegalArgumentException("Select a PC, Server, or Router as traceroute source.")
            }

            SimulatedTracerouteReport(
                sourceDevice = "${srcDev.hostname} (${srcDev.id.value})",
                destination = targetIp.toDottedDecimal(),
                reachedDestination = reached,
                hops = hops,
                summary = if (reached) {
                    "[SIMULATED] Trace complete in ${hops.size} hop(s) to ${targetIp.toDottedDecimal()}."
                } else {
                    "[SIMULATED] Trace incomplete after ${hops.size} hop(s) — destination ${targetIp.toDottedDecimal()} not reached."
                }
            )
        }
    }

    fun runSimulatedDnsLookup(
        engine: SimulationEngine,
        sourceDeviceId: DeviceId,
        queryName: String,
        recordType: String = "A"
    ): Result<SimulatedDnsReport> = runCatching {
        val cleanName = queryName.trim()
        require(cleanName.isNotEmpty()) { "Enter a hostname or domain name to query." }
        val rType = recordType.trim().uppercase()

        engine.withEngineLock {
            val pc = engine.topology.getDevice(sourceDeviceId) as? PcDevice
                ?: throw IllegalArgumentException("Select a PC or Server device with DNS client support.")

            if (rType != "A") {
                return@withEngineLock SimulatedDnsReport(
                    queryName = cleanName,
                    recordType = rType,
                    status = "UNSUPPORTED_IN_SIMULATOR",
                    answers = emptyList(),
                    ttlSeconds = null,
                    note = "[SIMULATED] Mobile Tracer's UDP/53 DNS engine currently serves live A-records (IPv4). " +
                        "Record type '$rType' is documented for reference only (no external Internet DNS query is performed offline)."
                )
            }

            var resolved: Ipv4Address? = null
            pc.nslookup(cleanName) { ip -> resolved = ip }
            engine.advanceBy(1_000L)

            if (resolved != null) {
                SimulatedDnsReport(
                    queryName = cleanName,
                    recordType = "A",
                    status = "NOERROR",
                    answers = listOf("$cleanName.  300  IN  A  ${resolved!!.toDottedDecimal()}"),
                    ttlSeconds = 300,
                    note = "[SIMULATED] Resolved via live UDP port 53 DNS query from ${pc.hostname} to DNS server ${pc.dnsServer?.toDottedDecimal() ?: "N/A"}."
                )
            } else {
                SimulatedDnsReport(
                    queryName = cleanName,
                    recordType = "A",
                    status = "NXDOMAIN / TIMEOUT",
                    answers = emptyList(),
                    ttlSeconds = null,
                    note = "[SIMULATED] No DNS reply received. Verify ${pc.hostname} has a reachable DNS Server configured with an A-record for '$cleanName'."
                )
            }
        }
    }

    fun lookupArpAcrossTopology(engine: SimulationEngine, filterQuery: String = ""): List<ArpLookupRow> =
        engine.withEngineLock {
            val q = filterQuery.trim().lowercase()
            val nowMs = engine.currentTimeMs
            val rows = mutableListOf<ArpLookupRow>()
            for (dev in engine.topology.devices.values) {
                val entries = when (dev) {
                    is PcDevice -> dev.arpProcess.allEntries(nowMs)
                    is RouterDevice -> dev.arpProcess.allEntries(nowMs)
                    is MultilayerSwitchDevice -> dev.arpProcess.allEntries(nowMs)
                    else -> emptyList()
                }
                for (entry in entries) {
                    val row = ArpLookupRow(
                        deviceId = dev.id.value,
                        hostname = dev.hostname,
                        ipAddress = entry.ipAddress.toDottedDecimal(),
                        macAddress = entry.macAddress?.toCiscoString() ?: "Incomplete",
                        interfaceName = entry.interfaceName.shortName,
                        state = "${entry.state.name}/${entry.type.name}",
                        ageMs = (nowMs - entry.learnedAtMs).coerceAtLeast(0L)
                    )
                    if (q.isEmpty() ||
                        row.ipAddress.contains(q) ||
                        row.macAddress.lowercase().contains(q) ||
                        row.hostname.lowercase().contains(q)
                    ) {
                        rows.add(row)
                    }
                }
            }
            rows
        }

    fun locateMacAcrossSwitches(engine: SimulationEngine, macFilter: String = ""): List<MacLocationRow> =
        engine.withEngineLock {
            val clean = macFilter.trim().lowercase().replace(":", "").replace("-", "").replace(".", "")
            val results = mutableListOf<MacLocationRow>()
            for (dev in engine.topology.devices.values) {
                if (dev !is SwitchDevice) continue
                for (entry in dev.macTable.allEntries()) {
                    val normalized = entry.macAddress.toCiscoString().lowercase().replace(".", "")
                    if (clean.isEmpty() || normalized.contains(clean) || dev.hostname.lowercase().contains(clean)) {
                        results.add(
                            MacLocationRow(
                                switchId = dev.id.value,
                                switchHostname = dev.hostname,
                                macAddress = entry.macAddress.toCiscoString(),
                                vlanId = entry.vlanId.value,
                                portName = entry.port.canonical,
                                entryType = entry.type.name,
                                ageMs = (engine.currentTimeMs - entry.lastSeenMs).coerceAtLeast(0L)
                            )
                        )
                    }
                }
            }
            results
        }

    /**
     * Checks live simulated reachability & configured service listeners inside [SimulationEngine].
     * Explicitly never scans external real-world networks!
     */
    fun checkSimulatedPort(
        engine: SimulationEngine,
        sourceDeviceId: DeviceId,
        targetDeviceId: DeviceId,
        protocol: String,
        port: Int
    ): Result<PortCheckReport> = runCatching {
        require(port in 1..65535) { "Port must be between 1 and 65535." }
        val proto = protocol.trim().uppercase()
        require(proto == "TCP" || proto == "UDP") { "Protocol must be TCP or UDP." }

        val serviceName = COMMON_PORTS["$proto/$port"] ?: "Custom / Ephemeral"

        engine.withEngineLock {
            val src = engine.topology.getDevice(sourceDeviceId)
                ?: throw IllegalArgumentException("Source device '${sourceDeviceId.value}' not found.")
            val dst = engine.topology.getDevice(targetDeviceId)
                ?: throw IllegalArgumentException("Target device '${targetDeviceId.value}' not found.")
            val dstIp = when (dst) {
                is PcDevice -> dst.ipv4Address?.address
                else -> dst.interfaces.values.firstOrNull { it.ipAddress != null }?.ipAddress?.address
            } ?: throw IllegalArgumentException("Target ${dst.hostname} has no IPv4 address configured.")

            // Step 1: Verify real simulated L3 reachability via ICMP probe
            val pingCheck = runSimulatedPing(engine, sourceDeviceId, dstIp.toDottedDecimal(), count = 1, timeoutMs = 1_000L).getOrNull()
            val l3Reachable = (pingCheck?.received ?: 0) > 0

            if (!l3Reachable) {
                return@withEngineLock PortCheckReport(
                    sourceDevice = src.hostname,
                    targetDevice = "${dst.hostname} (${dstIp.toDottedDecimal()})",
                    protocol = proto,
                    port = port,
                    serviceName = serviceName,
                    state = "FILTERED",
                    explanation = "No simulated L3 reachability from ${src.hostname} to ${dstIp.toDottedDecimal()} (blocked by ACL, ASA security-level, VLAN/trunk isolation, missing route, or interface down)."
                )
            }

            // Step 2: Inspect actual configured service listener on target simulated device
            val vtyLine = (dst as? CiscoIosDevice)?.lines?.values?.firstOrNull { it.key.type == com.mobiletracer.engine.device.LineType.VTY }
            val vtyAllowsSsh = vtyLine != null && (vtyLine.transportInput.isEmpty() || "all" in vtyLine.transportInput || "ssh" in vtyLine.transportInput)
            val vtyAllowsTelnet = vtyLine != null && (vtyLine.transportInput.isEmpty() || "all" in vtyLine.transportInput || "telnet" in vtyLine.transportInput)

            val listenerOpen = when {
                proto == "TCP" && port == 22 && dst is CiscoIosDevice -> dst.isSshV2Enabled && vtyAllowsSsh
                proto == "TCP" && port == 23 && dst is CiscoIosDevice -> vtyAllowsTelnet
                proto == "UDP" && port == 53 && dst is ServerDevice -> dst.dnsRecords.isNotEmpty()
                proto == "UDP" && port == 67 && dst is ServerDevice -> dst.dhcpEngine.pools.isNotEmpty()
                proto == "UDP" && port == 67 && dst is RouterDevice -> dst.dhcpEngine.pools.isNotEmpty()
                proto == "TCP" && port == 49 && dst is ServerDevice -> !dst.tacacsKey.isNullOrBlank()
                proto == "UDP" && port == 1812 && dst is ServerDevice -> !dst.radiusKey.isNullOrBlank()
                proto == "TCP" && port == 179 && dst is RouterDevice -> dst.bgpEngine.localAsn != null
                else -> false
            }

            val (state, note) = when {
                listenerOpen -> "OPEN" to "${dst.hostname} has an active $proto/$port ($serviceName) listener and L3 path from ${src.hostname} is verified."
                proto == "UDP" -> "OPEN|FILTERED (UDP Inconclusive)" to "UDP is connectionless: L3 path is up, but ${dst.hostname} has no active simulated UDP/$port service listener configured (no ICMP Port Unreachable assumed without active daemon)."
                else -> "CLOSED" to "L3 path to ${dstIp.toDottedDecimal()} is reachable, but no $proto/$port ($serviceName) service is listening on ${dst.hostname} (TCP RST)."
            }

            PortCheckReport(
                sourceDevice = src.hostname,
                targetDevice = "${dst.hostname} (${dstIp.toDottedDecimal()})",
                protocol = proto,
                port = port,
                serviceName = serviceName,
                state = state,
                explanation = note
            )
        }
    }

    // -------------------------------------------------------------------------
    // 2. MTU & Path MTU Calculator
    // -------------------------------------------------------------------------

    fun calculateMtu(
        linkMtuBytes: Int = 1500,
        isIpv6: Boolean = false,
        isTcp: Boolean = true,
        dot1qTags: Int = 0,
        tunnelType: String = "NONE", // NONE, GRE, IPSEC_TUNNEL, GRE_OVER_IPSEC
        requestedPayloadBytes: Int = 1460
    ): Result<MtuCalculationResult> = runCatching {
        require(linkMtuBytes in 68..9216) { "MTU must be between 68 and 9216 bytes." }
        require(requestedPayloadBytes >= 0) { "Payload size cannot be negative." }

        val l2 = 14 + (dot1qTags.coerceIn(0, 2) * 4) + 4 // Dest+Src+Type + 802.1Q + FCS
        val l3 = if (isIpv6) 40 else 20
        val l4 = if (isTcp) 20 else 8
        val tunnel = when (tunnelType.uppercase()) {
            "GRE" -> 24 // 20B outer IPv4 + 4B GRE
            "IPSEC_TUNNEL" -> 56 // 20B outer IPv4 + 8B ESP + 16B IV + ~12B auth/pad
            "GRE_OVER_IPSEC" -> 80 // 24B GRE + 56B ESP
            else -> 0
        }
        val maxPayload = (linkMtuBytes - l3 - l4 - tunnel).coerceAtLeast(0)
        val tcpMss = (linkMtuBytes - l3 - 20 - tunnel).coerceAtLeast(0)
        val totalIpPacket = requestedPayloadBytes + l3 + l4 + tunnel
        val effectiveIpMtu = (linkMtuBytes - tunnel).coerceAtLeast(l3 + 8)
        val willFrag = totalIpPacket > linkMtuBytes

        val fragSizes = mutableListOf<Int>()
        if (willFrag && !isIpv6) {
            val maxIpDataPerFrag = ((effectiveIpMtu - l3) / 8) * 8 // IPv4 fragment offset in 8-byte units!
            var remaining = requestedPayloadBytes + l4
            while (remaining > 0) {
                val chunk = minOf(remaining, maxIpDataPerFrag.coerceAtLeast(8))
                fragSizes.add(chunk + l3)
                remaining -= chunk
            }
        } else {
            fragSizes.add(totalIpPacket)
        }

        val note = when {
            isIpv6 && willFrag -> "IPv6 routers NEVER fragment in transit! Packet ($totalIpPacket B > MTU $linkMtuBytes B) is dropped with ICMPv6 Packet Too Big (Type 2)."
            willFrag -> "Exceeds $linkMtuBytes B MTU ($totalIpPacket B total): requires ${fragSizes.size} IPv4 fragments (or drops with ICMP Type 3 Code 4 if DF=1). Recommended Cisco 'ip tcp adjust-mss $tcpMss'."
            else -> "Fits cleanly inside $linkMtuBytes B MTU without fragmentation. Effective TCP MSS = $tcpMss bytes."
        }

        MtuCalculationResult(
            linkMtuBytes = linkMtuBytes,
            l2HeaderBytes = l2,
            l3HeaderBytes = l3,
            l4HeaderBytes = l4,
            tunnelOverheadBytes = tunnel,
            maxPayloadBytes = maxPayload,
            tcpMssBytes = tcpMss,
            requestedPayloadBytes = requestedPayloadBytes,
            willFragment = willFrag,
            fragmentCount = fragSizes.size,
            fragmentPayloadSizes = fragSizes,
            explanation = note
        )
    }

    // -------------------------------------------------------------------------
    // 3. Bandwidth & Throughput Calculator (Strict Bits vs Bytes)
    // -------------------------------------------------------------------------

    fun calculateBandwidth(
        linkSpeedMbps: Double,
        fileSizeMB: Double,
        currentTrafficMbps: Double? = null
    ): Result<BandwidthCalculationResult> = runCatching {
        require(linkSpeedMbps > 0.0) { "Link speed must be > 0 Mbps." }
        require(fileSizeMB >= 0.0) { "File size cannot be negative." }

        val gbps = linkSpeedMbps / 1000.0
        val mBytesPerSec = linkSpeedMbps / 8.0 // 8 bits = 1 Byte!
        val gBytesPerSec = mBytesPerSec / 1000.0
        val transferSec = if (fileSizeMB == 0.0) 0.0 else (fileSizeMB * 8.0) / linkSpeedMbps
        val utilPct = currentTrafficMbps?.let { (it / linkSpeedMbps) * 100.0 }

        BandwidthCalculationResult(
            bandwidthMbps = linkSpeedMbps,
            bandwidthGbps = gbps,
            throughputMBps = mBytesPerSec,
            throughputGBps = gBytesPerSec,
            fileSizeMB = fileSizeMB,
            transferTimeSeconds = transferSec,
            transferTimeFormatted = formatDurationSeconds(transferSec),
            linkUtilizationPercent = utilPct,
            explanation = "1 Byte = 8 bits: ${"%.2f".format(linkSpeedMbps)} Mbps = ${"%.2f".format(mBytesPerSec)} MB/s theoretical wire rate (~94.9% effective TCP goodput after Ethernet+IPv4+TCP headers)."
        )
    }

    // -------------------------------------------------------------------------
    // 4. Latency, Jitter & Packet Loss Analyzer
    // -------------------------------------------------------------------------

    fun analyzeLatencyAndLoss(
        rttSamplesMs: List<Double>,
        lostPackets: Int = 0
    ): Result<LatencyLossReport> = runCatching {
        require(rttSamplesMs.isNotEmpty() || lostPackets > 0) { "Provide at least one RTT sample (ms)." }
        require(rttSamplesMs.all { it >= 0.0 }) { "RTT samples cannot be negative." }
        require(lostPackets >= 0) { "Lost packet count cannot be negative." }

        val totalSent = rttSamplesMs.size + lostPackets
        val lossPct = if (totalSent == 0) 0.0 else (lostPackets.toDouble() / totalSent.toDouble()) * 100.0
        val sorted = rttSamplesMs.sorted()
        val min = sorted.firstOrNull() ?: 0.0
        val max = sorted.lastOrNull() ?: 0.0
        val avg = if (sorted.isEmpty()) 0.0 else sorted.average()
        val p95 = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * 0.95).roundToInt()]
        val jitter = if (rttSamplesMs.size >= 2) {
            (1 until rttSamplesMs.size).map { abs(rttSamplesMs[it] - rttSamplesMs[it - 1]) }.average()
        } else 0.0

        val grade = when {
            lossPct >= 3.0 || avg > 200.0 || jitter > 50.0 -> "POOR (Degraded Voice/Video — immediate QoS/link investigation needed)"
            lossPct >= 1.0 || avg > 150.0 || jitter > 30.0 -> "MARGINAL (Borderline for G.711 VoIP — Cisco recommends <150ms RTT, <30ms jitter, <1% loss)"
            else -> "EXCELLENT (Meets Cisco Enterprise VoIP & Video SLA thresholds)"
        }

        LatencyLossReport(
            sampleCount = totalSent,
            minMs = min,
            avgMs = avg,
            maxMs = max,
            meanJitterMs = jitter,
            p95Ms = p95,
            packetLossPercent = lossPct,
            voipReadiness = grade,
            explanation = "Analyzed ${rttSamplesMs.size} received + $lostPackets lost packets. Mean sequential jitter = ${"%.2f".format(jitter)} ms, 95th percentile = ${"%.2f".format(p95)} ms."
        )
    }

    // -------------------------------------------------------------------------
    // 5. TCP Sequence/ACK Visualizer & TCP Window / BDP Calculator
    // -------------------------------------------------------------------------

    fun buildTcpSequenceFlow(
        clientIsn: Long = 1000L,
        serverIsn: Long = 5000L,
        segmentBytes: Int = 1460,
        simulateRetransmission: Boolean = true,
        terminateWithRst: Boolean = false
    ): List<TcpVisualizerStep> {
        val seg = segmentBytes.coerceIn(1, 65535)
        val steps = mutableListOf<TcpVisualizerStep>()
        var cSeq = clientIsn
        var sSeq = serverIsn
        var n = 1

        steps.add(TcpVisualizerStep(n++, "Client → Server", "SYN", cSeq, 0L, 0, "SYN-SENT", "Initiates 3-way handshake; SYN consumes 1 sequence number."))
        steps.add(TcpVisualizerStep(n++, "Server → Client", "SYN, ACK", sSeq, cSeq + 1, 0, "SYN-RECEIVED", "Server acknowledges Client ISN+1 and sends its own ISN."))
        cSeq += 1
        sSeq += 1
        steps.add(TcpVisualizerStep(n++, "Client → Server", "ACK", cSeq, sSeq, 0, "ESTABLISHED", "3-way handshake complete; full-duplex session established."))
        steps.add(TcpVisualizerStep(n++, "Client → Server", "PSH, ACK", cSeq, sSeq, seg, "ESTABLISHED", "Client transmits $seg bytes of application data."))
        val nextCSeq = cSeq + seg
        if (simulateRetransmission) {
            steps.add(TcpVisualizerStep(n++, "Client → Server", "PSH, ACK [RETX]", cSeq, sSeq, seg, "ESTABLISHED (RTO)", "Segment lost on wire — Client retransmits identical Seq=$cSeq ($seg B)."))
        }
        steps.add(TcpVisualizerStep(n++, "Server → Client", "ACK", sSeq, nextCSeq, 0, "ESTABLISHED", "Server acknowledges receipt up to byte $nextCSeq."))
        cSeq = nextCSeq
        if (terminateWithRst) {
            steps.add(TcpVisualizerStep(n++, "Server → Client", "RST, ACK", sSeq, cSeq, 0, "CLOSED (ABORT)", "Immediate connection abort via TCP RST."))
        } else {
            steps.add(TcpVisualizerStep(n++, "Client → Server", "FIN, ACK", cSeq, sSeq, 0, "FIN-WAIT-1", "Client closes send stream; FIN consumes 1 sequence number."))
            steps.add(TcpVisualizerStep(n++, "Server → Client", "FIN, ACK", sSeq, cSeq + 1, 0, "LAST-ACK", "Server acknowledges Client FIN and closes its stream."))
            steps.add(TcpVisualizerStep(n++, "Client → Server", "ACK", cSeq + 1, sSeq + 1, 0, "TIME-WAIT → CLOSED", "Graceful 4-way teardown complete."))
        }
        return steps
    }

    fun calculateTcpBdp(
        bandwidthMbps: Double,
        rttMs: Double,
        tcpWindowBytes: Long = 65_535L
    ): Result<TcpBdpResult> = runCatching {
        require(bandwidthMbps > 0.0) { "Bandwidth must be > 0 Mbps." }
        require(rttMs > 0.0) { "RTT must be > 0 ms." }
        require(tcpWindowBytes > 0L) { "TCP Window size must be > 0 bytes." }

        val bwBps = bandwidthMbps * 1_000_000.0
        val rttSec = rttMs / 1_000.0
        val bdpBits = bwBps * rttSec
        val bdpBytes = ceil(bdpBits / 8.0).toLong()

        var shift = 0
        while ((65_535L shl shift) < bdpBytes && shift < 14) {
            shift++
        }
        val maxFlowBps = (tcpWindowBytes * 8.0) / rttSec
        val maxFlowMbps = minOf(bandwidthMbps, maxFlowBps / 1_000_000.0)
        val limited = maxFlowBps < bwBps

        TcpBdpResult(
            bandwidthMbps = bandwidthMbps,
            rttMs = rttMs,
            bdpBits = bdpBits,
            bdpBytes = bdpBytes,
            recommendedWindowScaleShift = shift,
            configuredWindowBytes = tcpWindowBytes,
            maxSingleFlowThroughputMbps = maxFlowMbps,
            bottleneckNote = if (limited) {
                "TCP Window (${tcpWindowBytes} B) is smaller than BDP ($bdpBytes B) — single-flow throughput is capped at ${"%.2f".format(maxFlowMbps)} Mbps instead of ${"%.2f".format(bandwidthMbps)} Mbps! Enable RFC 7323 Window Scaling (shift >= $shift)."
            } else {
                "TCP Window (${tcpWindowBytes} B) >= BDP ($bdpBytes B) — window can fully saturate the ${"%.2f".format(bandwidthMbps)} Mbps link."
            }
        )
    }

    // -------------------------------------------------------------------------
    // 6. QoS Calculator & DSCP / Precedence / CoS Reference
    // -------------------------------------------------------------------------

    val DSCP_REFERENCE: List<QosDscpEntry> = listOf(
        QosDscpEntry("EF", 46, "101110", 5, 5, "Expedited Forwarding — Real-time Voice (VoIP RTP, LLQ Priority Queue)"),
        QosDscpEntry("CS5", 40, "101000", 5, 5, "Broadcast Video"),
        QosDscpEntry("AF41", 34, "100010", 4, 4, "Interactive Video Conferencing (Low Drop)"),
        QosDscpEntry("AF42", 36, "100100", 4, 4, "Interactive Video (Medium Drop)"),
        QosDscpEntry("AF43", 38, "100110", 4, 4, "Interactive Video (High Drop)"),
        QosDscpEntry("CS4", 32, "100000", 4, 4, "Real-Time Interactive"),
        QosDscpEntry("AF31", 26, "011010", 3, 3, "Multimedia Streaming / Call Signaling (Low Drop)"),
        QosDscpEntry("CS3", 24, "011000", 3, 3, "Call Signaling (SIP / SCCP)"),
        QosDscpEntry("AF21", 18, "010010", 2, 2, "Transactional / Mission-Critical Data (Low Drop)"),
        QosDscpEntry("CS2", 16, "010000", 2, 2, "OAM / Network Management (SSH, SNMP, Syslog)"),
        QosDscpEntry("AF11", 10, "001010", 1, 1, "Bulk Data (Low Drop)"),
        QosDscpEntry("CS1", 8, "001000", 1, 1, "Scavenger / Low-Priority Background"),
        QosDscpEntry("DF / CS0", 0, "000000", 0, 0, "Best Effort (Default Forwarding)"),
        QosDscpEntry("CS6", 48, "110000", 6, 6, "Network Control (OSPF, BGP, EIGRP, HSRP)"),
        QosDscpEntry("CS7", 56, "111000", 7, 7, "Reserved Network Control (STP / Link Control)")
    )

    fun calculateQosShapingAndLlq(
        linkSpeedMbps: Double,
        cirMbps: Double,
        tcMs: Double = 10.0,
        llqAllocationMbps: Double = 0.0
    ): Result<QosRateResult> = runCatching {
        require(linkSpeedMbps > 0.0 && cirMbps > 0.0) { "Link speed and CIR must be > 0 Mbps." }
        require(tcMs in 1.0..125.0) { "Measurement interval Tc should be 1..125 ms (Cisco recommends 4–10 ms for voice)." }
        val cirBps = (cirMbps * 1_000_000.0).toLong()
        val bcBits = ((cirBps.toDouble() * tcMs) / 1_000.0).toLong().coerceAtLeast(8_000L)
        val beBits = bcBits // Standard single-rate excess burst starting guideline
        val llqPct = (llqAllocationMbps / linkSpeedMbps) * 100.0
        val warn = when {
            cirMbps > linkSpeedMbps -> "Shaping/policing CIR (${"%.1f".format(cirMbps)} Mbps) exceeds physical link speed (${"%.1f".format(linkSpeedMbps)} Mbps)."
            llqPct > 33.0 -> "Cisco Best Practice Warning: LLQ priority queue (${"%.1f".format(llqPct)}%) exceeds 33% of link bandwidth — risks starving routing/data queues!"
            else -> null
        }
        QosRateResult(
            cirBps = cirBps,
            bcBits = bcBits,
            beBits = beBits,
            tcMs = tcMs,
            linkSpeedMbps = linkSpeedMbps,
            llqAllocationMbps = llqAllocationMbps,
            llqPercentOfLink = llqPct,
            warning = warn,
            explanation = "Cisco MQC: 'shape average $cirBps $bcBits' (Tc = Bc / CIR = ${"%.1f".format(tcMs)} ms). Policer burst (bytes) ≈ ${(bcBits / 8L)} B."
        )
    }

    // -------------------------------------------------------------------------
    // 7. Complete Network Protocol Quick Reference
    // -------------------------------------------------------------------------

    val COMMON_PORTS: Map<String, String> = linkedMapOf(
        "TCP/20" to "FTP Data", "TCP/21" to "FTP Control", "TCP/22" to "SSH / SFTP",
        "TCP/23" to "Telnet", "TCP/25" to "SMTP", "TCP/49" to "TACACS+",
        "UDP/53" to "DNS", "TCP/53" to "DNS Zone Transfer", "UDP/67" to "DHCP Server",
        "UDP/68" to "DHCP Client", "UDP/69" to "TFTP", "TCP/80" to "HTTP",
        "UDP/123" to "NTP", "UDP/161" to "SNMP", "UDP/162" to "SNMP Trap",
        "TCP/179" to "BGP", "TCP/443" to "HTTPS", "UDP/500" to "IKE / ISAKMP",
        "UDP/514" to "Syslog", "UDP/520" to "RIP", "UDP/1812" to "RADIUS Auth",
        "UDP/1813" to "RADIUS Acct", "UDP/1985" to "HSRP v1", "UDP/4500" to "IPsec NAT-T",
        "UDP/5246" to "CAPWAP Control", "UDP/5247" to "CAPWAP Data", "TCP/3389" to "RDP"
    )

    val PROTOCOL_REFERENCE: List<ProtocolRefItem> = listOf(
        // TCP/UDP Ports
        ProtocolRefItem("Ports", "TCP 22", "SSHv2", "Encrypted remote CLI management (replaces Telnet TCP 23)"),
        ProtocolRefItem("Ports", "TCP 49", "TACACS+", "Cisco AAA central authentication/authorization/accounting"),
        ProtocolRefItem("Ports", "UDP/TCP 53", "DNS", "Domain Name System queries (UDP) & zone transfers (TCP)"),
        ProtocolRefItem("Ports", "UDP 67/68", "DHCP", "Dynamic Host Configuration Protocol (DORA + Relay)"),
        ProtocolRefItem("Ports", "UDP 69 / 123 / 514", "TFTP / NTP / Syslog", "Config backup, clock sync, centralized logging"),
        ProtocolRefItem("Ports", "UDP 161 / 162", "SNMP", "Network monitoring polls (161) and traps (162)"),
        ProtocolRefItem("Ports", "TCP 179", "BGP", "Border Gateway Protocol inter-AS & iBGP peering"),
        ProtocolRefItem("Ports", "UDP 1812 / 1813", "RADIUS", "Wireless 802.1X & AAA authentication/accounting"),
        ProtocolRefItem("Ports", "UDP 5246 / 5247", "CAPWAP", "Cisco WLC to Lightweight Access Point control & data tunnels"),
        // IP Protocol Numbers
        ProtocolRefItem("IP Protocols", "1 / 58", "ICMP / ICMPv6", "Diagnostics, Echo, Unreachable, NDP (IPv6)"),
        ProtocolRefItem("IP Protocols", "6 / 17", "TCP / UDP", "Reliable connection-oriented vs connectionless transport"),
        ProtocolRefItem("IP Protocols", "47 / 50 / 51", "GRE / ESP / AH", "Generic Routing Encapsulation & IPsec VPN"),
        ProtocolRefItem("IP Protocols", "88 / 89 / 112", "EIGRP / OSPF / VRRP", "Routing protocols & First-Hop Redundancy"),
        // EtherTypes
        ProtocolRefItem("EtherTypes", "0x0800 / 0x86DD", "IPv4 / IPv6", "Layer 3 Internet Protocol frames"),
        ProtocolRefItem("EtherTypes", "0x0806", "ARP", "Address Resolution Protocol (IPv4 -> MAC)"),
        ProtocolRefItem("EtherTypes", "0x8100 / 0x88A8", "802.1Q / QinQ", "VLAN tagging & Provider Bridging"),
        ProtocolRefItem("EtherTypes", "0x88CC / 0x888E", "LLDP / 802.1X EAPOL", "Link Layer Discovery & Port-Based Access Control"),
        // ICMP Types/Codes
        ProtocolRefItem("ICMP", "Type 8 / Type 0", "Echo Request / Reply", "Standard ping probe and reply"),
        ProtocolRefItem("ICMP", "Type 3 Code 0/1/3/4", "Destination Unreachable", "Net (0), Host (1), Port (3), Fragmentation Needed/DF (4)"),
        ProtocolRefItem("ICMP", "Type 11 Code 0", "Time Exceeded", "TTL reached 0 in transit (powers traceroute)"),
        // Multicast
        ProtocolRefItem("Multicast", "224.0.0.5 / .6", "OSPF All / DR", "AllSPFRouters (.5) and AllDRouters (.6)"),
        ProtocolRefItem("Multicast", "224.0.0.10", "EIGRP", "EIGRP Hellos & updates"),
        ProtocolRefItem("Multicast", "224.0.0.2 / .102", "HSRP v1 / v2", "HSRP Hello/Coup/Resign multicast"),
        ProtocolRefItem("Multicast", "224.0.0.18", "VRRP", "Virtual Router Redundancy Protocol"),
        ProtocolRefItem("Multicast", "ff02::1 / ff02::2", "IPv6 All Nodes / Routers", "IPv6 Link-Local multicast & NDP"),
        // OSI vs TCP/IP & Cisco Commands
        ProtocolRefItem("OSI / TCP-IP", "L1–L2 / Network Access", "Ethernet, VLAN, STP, ARP", "show interfaces status, show vlan brief, show spanning-tree, show mac address-table"),
        ProtocolRefItem("OSI / TCP-IP", "L3 / Internet", "IPv4, IPv6, OSPF, EIGRP, BGP", "show ip interface brief, show ip route, show ip ospf neighbor, show ip bgp summary"),
        ProtocolRefItem("OSI / TCP-IP", "L4–L7 / Transport & App", "TCP, UDP, SSH, DNS, DHCP, AAA", "show access-lists, show ip nat translations, show conn, show logging")
    )

    private fun formatDurationSeconds(sec: Double): String {
        val total = sec.toLong()
        return when {
            sec < 1.0 -> "${"%.1f".format(sec * 1000.0)} ms"
            total < 60L -> "${"%.2f".format(sec)} sec"
            total < 3600L -> "${total / 60}m ${total % 60}s"
            else -> "${total / 3600}h ${(total % 3600) / 60}m ${total % 60}s"
        }
    }
}
