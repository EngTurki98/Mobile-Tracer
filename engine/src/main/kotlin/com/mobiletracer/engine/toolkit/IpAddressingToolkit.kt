package com.mobiletracer.engine.toolkit

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Result of an exact IPv4 subnet calculation, handling `/0`, `/30`, `/31` (RFC 3021), and `/32` accurately.
 */
@Serializable
data class Ipv4SubnetResult(
    val inputSummary: String,
    val ipAddress: String,
    val prefixLength: Int,
    val subnetMask: String,
    val wildcardMask: String,
    val networkAddress: String,
    val broadcastAddress: String,
    val firstUsableHost: String,
    val lastUsableHost: String,
    val usableRange: String,
    val totalAddresses: Long,
    val usableHosts: Long,
    val ipClass: String,
    val addressScope: String,
    val networkPortionBits: String,
    val hostPortionBits: String,
    val ipBinary: String,
    val maskBinary: String,
    val networkBinary: String,
    val explanation: String
)

@Serializable
data class Ipv6SubnetResult(
    val inputAddress: String,
    val prefixLength: Int,
    val expandedAddress: String,
    val compressedAddress: String,
    val networkPrefix: String,
    val expandedPrefix: String,
    val firstAddress: String,
    val lastAddress: String,
    val hostPortionHex: String,
    val classification: String,
    val subnet64Count: String,
    val sampleSubnets: List<String>,
    val explanation: String
)

@Serializable
data class VlsmRequirement(
    val name: String,
    val requiredHosts: Int
)

@Serializable
data class VlsmAllocationRow(
    val name: String,
    val requiredHosts: Int,
    val allocatedNetwork: String,
    val prefixLength: Int,
    val subnetMask: String,
    val usableRange: String,
    val broadcastAddress: String,
    val usableCapacity: Long,
    val remainingAddresses: Long
)

@Serializable
data class VlsmPlanResult(
    val baseNetwork: String,
    val allocations: List<VlsmAllocationRow>,
    val totalAllocatedAddresses: Long,
    val totalBaseAddresses: Long,
    val utilizationPercent: Double,
    val remainingSpaceSummary: String,
    val warnings: List<String>,
    val succeeded: Boolean
)

@Serializable
data class CidrSummaryResult(
    val inputPrefixes: List<String>,
    val summaryNetwork: String,
    val summaryMask: String,
    val summaryRange: String,
    val exactContiguousFit: Boolean,
    val explanation: String
)

@Serializable
data class IpConversionResult(
    val dottedDecimal: String,
    val unsignedDecimal: Long,
    val dottedBinary: String,
    val rawBinary32: String,
    val hexRepresentation: String,
    val prefixLength: Int?,
    val subnetMask: String?,
    val wildcardMask: String?
)

@Serializable
data class IpPlanEntry(
    val id: String,
    val vlanId: Int,
    val name: String,
    val departmentOrSystem: String,
    val floorOrLocation: String,
    val subnetCidr: String,
    val defaultGateway: String,
    val dhcpScope: String,
    val requiredHosts: Int,
    val assignedDevices: String = "",
    val securityNotes: String = ""
)

@Serializable
data class IpPlanAuditReport(
    val entries: List<IpPlanEntry>,
    val errors: List<String>,
    val warnings: List<String>,
    val totalUsableCapacity: Long,
    val csvExport: String,
    val markdownExport: String
)

/**
 * Pure-Kotlin, zero-Android-dependency IP Addressing & Subnetting Toolkit.
 * Uses unsigned 64-bit math for IPv4 and exact 128-bit [BigInteger] arithmetic for IPv6
 * to eliminate signed overflow and rounding errors across all edge cases (`/0`, `/31`, `/32`, `/128`).
 */
object IpAddressingToolkit {

    // -------------------------------------------------------------------------
    // 1. IPv4 Subnet Calculator
    // -------------------------------------------------------------------------

    /**
     * Accepts `192.168.10.5/24`, `10.0.0.1 255.255.255.252`, or separate [ipOrCidr] + [optionalMask].
     */
    fun calculateIpv4Subnet(ipOrCidr: String, optionalMask: String = ""): Result<Ipv4SubnetResult> = runCatching {
        val raw = ipOrCidr.trim()
        require(raw.isNotEmpty()) { "Enter an IPv4 address or CIDR (e.g. 192.168.10.1/24)." }

        val ipStr: String
        val prefix: Int

        when {
            raw.contains("/") -> {
                val parts = raw.split("/")
                require(parts.size == 2) { "Invalid CIDR notation '$raw'. Expected format: A.B.C.D/prefix" }
                ipStr = parts[0].trim()
                prefix = parts[1].trim().toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid CIDR prefix '/${parts[1]}'. Must be 0..32.")
                require(prefix in 0..32) { "CIDR prefix must be between /0 and /32 (got /$prefix)." }
            }
            optionalMask.isNotBlank() -> {
                ipStr = raw
                val cleanMask = optionalMask.trim().removePrefix("/")
                prefix = cleanMask.toIntOrNull()?.also {
                    require(it in 0..32) { "Prefix length must be 0..32." }
                } ?: SubnetMask.parse(cleanMask).prefixLength
            }
            raw.contains(" ") -> {
                val parts = raw.split(Regex("\\s+"))
                require(parts.size == 2) { "Expected 'IP MASK' or 'IP/CIDR'." }
                ipStr = parts[0]
                prefix = SubnetMask.parse(parts[1]).prefixLength
            }
            else -> throw IllegalArgumentException("Specify a CIDR prefix (e.g. $raw/24) or a subnet mask.")
        }

        val ip = Ipv4Address.parse(ipStr)
        val ipU = ip.rawValue.toULong()
        val maskU = prefixToMaskU64(prefix)
        val wildcardU = maskU.inv() and 0xFFFF_FFFFUL
        val netU = ipU and maskU
        val bcastU = netU or wildcardU
        val exactTotal = if (prefix == 0) 4_294_967_296L else (1L shl (32 - prefix))

        val (firstUsable, lastUsable, usableHosts, rangeStr, specialNote) = when (prefix) {
            32 -> Quintuple(
                u64ToIpv4(netU),
                u64ToIpv4(netU),
                1L,
                "${u64ToIpv4(netU)} (Host Route /32)",
                "RFC host route (/32): identifies a single host/loopback address with 1 usable host and no separate broadcast."
            )
            31 -> Quintuple(
                u64ToIpv4(netU),
                u64ToIpv4(bcastU),
                2L,
                "${u64ToIpv4(netU)} – ${u64ToIpv4(bcastU)} (RFC 3021 P2P)",
                "RFC 3021 point-to-point link (/31): both addresses are usable on Cisco IOS router links (no network/broadcast loss)."
            )
            30 -> Quintuple(
                u64ToIpv4(netU + 1UL),
                u64ToIpv4(bcastU - 1UL),
                2L,
                "${u64ToIpv4(netU + 1UL)} – ${u64ToIpv4(bcastU - 1UL)}",
                "Classic /30 point-to-point transit subnet: 4 total addresses (network, 2 usable router IPs, broadcast)."
            )
            0 -> Quintuple(
                "0.0.0.1",
                "255.255.255.254",
                4_294_967_294L,
                "0.0.0.1 – 255.255.255.254",
                "Default route supernet (0.0.0.0/0): matches the entire 32-bit IPv4 address space."
            )
            else -> Quintuple(
                u64ToIpv4(netU + 1UL),
                u64ToIpv4(bcastU - 1UL),
                (exactTotal - 2L).coerceAtLeast(0L),
                "${u64ToIpv4(netU + 1UL)} – ${u64ToIpv4(bcastU - 1UL)}",
                "Standard /$prefix subnet: $prefix network bits, ${32 - prefix} host bits ($exactTotal total, ${exactTotal - 2L} usable after network & broadcast)."
            )
        }

        val firstOctet = ((ipU shr 24) and 0xFFUL).toInt()
        val ipClass = when (firstOctet) {
            in 0..127 -> "Class A (Default /8)"
            in 128..191 -> "Class B (Default /16)"
            in 192..223 -> "Class C (Default /24)"
            in 224..239 -> "Class D (Multicast 224.0.0.0/4)"
            else -> "Class E (Experimental 240.0.0.0/4)"
        }
        val scope = classifyIpv4Scope(ipU)
        val ipBin32 = u64ToBinary32(ipU)
        val netPortion = if (prefix == 0) "(none)" else ipBin32.substring(0, prefix)
        val hostPortion = if (prefix == 32) "(none)" else ipBin32.substring(prefix)

        Ipv4SubnetResult(
            inputSummary = "${ip.toDottedDecimal()}/$prefix",
            ipAddress = ip.toDottedDecimal(),
            prefixLength = prefix,
            subnetMask = u64ToIpv4(maskU),
            wildcardMask = u64ToIpv4(wildcardU),
            networkAddress = u64ToIpv4(netU),
            broadcastAddress = u64ToIpv4(bcastU),
            firstUsableHost = firstUsable,
            lastUsableHost = lastUsable,
            usableRange = rangeStr,
            totalAddresses = exactTotal,
            usableHosts = usableHosts,
            ipClass = ipClass,
            addressScope = scope,
            networkPortionBits = netPortion,
            hostPortionBits = hostPortion,
            ipBinary = formatDottedBinary(ipU),
            maskBinary = formatDottedBinary(maskU),
            networkBinary = formatDottedBinary(netU),
            explanation = "$specialNote Scope: $scope. Cisco ACL/OSPF wildcard: ${u64ToIpv4(wildcardU)}."
        )
    }

    // -------------------------------------------------------------------------
    // 2. IPv6 Subnet Calculator (Exact 128-bit BigInteger)
    // -------------------------------------------------------------------------

    fun calculateIpv6Subnet(inputCidrOrAddr: String, defaultPrefix: Int = 64): Result<Ipv6SubnetResult> = runCatching {
        val trimmed = inputCidrOrAddr.trim()
        require(trimmed.isNotEmpty()) { "Enter an IPv6 address (e.g. 2001:db8:acad:1::10/64)." }
        val parts = trimmed.split("/")
        require(parts.size <= 2) { "Invalid IPv6 CIDR format '$trimmed'." }

        val addrPart = parts[0].trim()
        require(addrPart.contains(":")) { "Not a valid IPv6 address: '$addrPart'." }
        val prefix = if (parts.size == 2) {
            parts[1].trim().toIntOrNull()?.also {
                require(it in 0..128) { "IPv6 prefix length must be 0..128 (got /$it)." }
            } ?: throw IllegalArgumentException("Invalid IPv6 prefix '/${parts[1]}'.")
        } else {
            defaultPrefix.coerceIn(0, 128)
        }

        val inet = InetAddress.getByName(addrPart)
        require(inet is Inet6Address) { "'$addrPart' is not a valid IPv6 address." }
        val rawBytes = inet.address // 16 bytes big-endian
        val addrInt = BigInteger(1, rawBytes)
        val allOnes = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        val maskInt = if (prefix == 0) BigInteger.ZERO else allOnes.shiftRight(128 - prefix).shiftLeft(128 - prefix)
        val hostMask = allOnes.xor(maskInt)

        val netInt = addrInt.and(maskInt)
        val lastInt = netInt.or(hostMask)
        val hostInt = addrInt.and(hostMask)

        val expandedAddr = formatIpv6Expanded(addrInt)
        val compressedAddr = formatIpv6Compressed(addrInt)
        val compressedNet = formatIpv6Compressed(netInt)
        val expandedNet = formatIpv6Expanded(netInt)
        val firstAddr = formatIpv6Compressed(netInt)
        val lastAddr = formatIpv6Compressed(lastInt)
        val classification = classifyIpv6(rawBytes, addrInt)

        val subnet64Count = when {
            prefix <= 64 -> BigInteger.ONE.shiftLeft(64 - prefix).toString()
            else -> "0 (prefix /$prefix is smaller than /64)"
        }

        val sampleSubnets = buildList {
            if (prefix < 64) {
                val targetPrefix = (prefix + 4).coerceAtMost(64)
                val step = BigInteger.ONE.shiftLeft(128 - targetPrefix)
                val count = minOf(4, 1 shl (targetPrefix - prefix).coerceAtMost(4))
                for (i in 0 until count) {
                    val sub = netInt.add(step.multiply(BigInteger.valueOf(i.toLong())))
                    add("${formatIpv6Compressed(sub)}/$targetPrefix")
                }
            } else {
                add("$compressedNet/$prefix")
            }
        }

        Ipv6SubnetResult(
            inputAddress = "$addrPart/$prefix",
            prefixLength = prefix,
            expandedAddress = expandedAddr,
            compressedAddress = compressedAddr,
            networkPrefix = "$compressedNet/$prefix",
            expandedPrefix = "$expandedNet/$prefix",
            firstAddress = firstAddr,
            lastAddress = lastAddr,
            hostPortionHex = formatIpv6Compressed(hostInt),
            classification = classification,
            subnet64Count = subnet64Count,
            sampleSubnets = sampleSubnets,
            explanation = "IPv6 /$prefix ($classification). RFC 5952 compressed form: $compressedAddr. " +
                if (prefix <= 64) "Contains $subnet64Count standard /64 LAN subnets."
                else "Host/point-to-point subnet (SLAAC requires /64)."
        )
    }

    // -------------------------------------------------------------------------
    // 3. VLSM Calculator (Zero-Overlap Descending Allocation)
    // -------------------------------------------------------------------------

    fun calculateVlsm(
        baseCidr: String,
        requirements: List<VlsmRequirement>,
        allowRfc3021Slash31: Boolean = false
    ): Result<VlsmPlanResult> = runCatching {
        val base = calculateIpv4Subnet(baseCidr).getOrThrow()
        require(requirements.isNotEmpty()) { "Add at least one subnet requirement." }
        requirements.forEach {
            require(it.requiredHosts >= 1) { "Subnet '${it.name}' must require at least 1 host." }
        }

        val baseNetU = Ipv4Address.parse(base.networkAddress).rawValue.toULong()
        val baseEndU = Ipv4Address.parse(base.broadcastAddress).rawValue.toULong()
        var cursorU = baseNetU

        // Sort largest host requirement first for optimal contiguous VLSM packing
        val sorted = requirements.sortedByDescending { it.requiredHosts }
        val rows = mutableListOf<VlsmAllocationRow>()
        val warnings = mutableListOf<String>()

        for (req in sorted) {
            val prefix = smallestPrefixForHosts(req.requiredHosts, allowRfc3021Slash31)
            val blockSize = 1UL shl (32 - prefix)

            // Align cursor up to blockSize boundary so subnet never overlaps or misaligns!
            val rem = cursorU % blockSize
            if (rem != 0UL) {
                cursorU += (blockSize - rem)
            }
            val subEndU = cursorU + blockSize - 1UL
            if (subEndU > baseEndU || cursorU > baseEndU) {
                warnings.add("Exhausted base space ${base.networkAddress}/${base.prefixLength} before allocating '${req.name}' (${req.requiredHosts} hosts, needs /$prefix).")
                return@runCatching VlsmPlanResult(
                    baseNetwork = "${base.networkAddress}/${base.prefixLength}",
                    allocations = rows,
                    totalAllocatedAddresses = rows.sumOf { 1L shl (32 - it.prefixLength) },
                    totalBaseAddresses = base.totalAddresses,
                    utilizationPercent = (rows.sumOf { 1L shl (32 - it.prefixLength) }.toDouble() / base.totalAddresses.toDouble()) * 100.0,
                    remainingSpaceSummary = "Insufficient space in ${base.networkAddress}/${base.prefixLength}",
                    warnings = warnings,
                    succeeded = false
                )
            }

            val subInfo = calculateIpv4Subnet("${u64ToIpv4(cursorU)}/$prefix").getOrThrow()
            rows.add(
                VlsmAllocationRow(
                    name = req.name.ifBlank { "Subnet-${rows.size + 1}" },
                    requiredHosts = req.requiredHosts,
                    allocatedNetwork = "${subInfo.networkAddress}/$prefix",
                    prefixLength = prefix,
                    subnetMask = subInfo.subnetMask,
                    usableRange = subInfo.usableRange,
                    broadcastAddress = subInfo.broadcastAddress,
                    usableCapacity = subInfo.usableHosts,
                    remainingAddresses = (subInfo.usableHosts - req.requiredHosts).coerceAtLeast(0L)
                )
            )
            cursorU = subEndU + 1UL
        }

        val usedTotal = rows.sumOf { 1L shl (32 - it.prefixLength) }
        val pct = (usedTotal.toDouble() / base.totalAddresses.toDouble()) * 100.0
        val freeCount = (base.totalAddresses - usedTotal).coerceAtLeast(0L)
        val remainingSummary = if (cursorU <= baseEndU) {
            "$freeCount addresses unallocated (next free IP: ${u64ToIpv4(cursorU)})"
        } else {
            "0 addresses remaining (100% allocated)"
        }

        VlsmPlanResult(
            baseNetwork = "${base.networkAddress}/${base.prefixLength}",
            allocations = rows,
            totalAllocatedAddresses = usedTotal,
            totalBaseAddresses = base.totalAddresses,
            utilizationPercent = pct,
            remainingSpaceSummary = remainingSummary,
            warnings = warnings,
            succeeded = true
        )
    }

    // -------------------------------------------------------------------------
    // 4. CIDR Route Summarization & Subnet Splitting
    // -------------------------------------------------------------------------

    fun summarizeCidrRoutes(cidrs: List<String>): Result<CidrSummaryResult> = runCatching {
        val clean = cidrs.map { it.trim() }.filter { it.isNotEmpty() }
        require(clean.isNotEmpty()) { "Enter at least one CIDR prefix (one per line)." }

        val parsed = clean.map { calculateIpv4Subnet(it).getOrThrow() }
        val minNet = parsed.minOf { Ipv4Address.parse(it.networkAddress).rawValue.toULong() }
        val maxBcast = parsed.maxOf { Ipv4Address.parse(it.broadcastAddress).rawValue.toULong() }

        val xor = minNet xor maxBcast
        var diffBits = 0
        var tmp = xor
        while (tmp > 0UL) {
            diffBits++
            tmp = tmp shr 1
        }
        val summaryPrefix = (32 - diffBits).coerceIn(0, 32)
        val summaryMask = prefixToMaskU64(summaryPrefix)
        val summaryNet = minNet and summaryMask
        val summaryBcast = summaryNet or (summaryMask.inv() and 0xFFFF_FFFFUL)
        val summarySize = if (summaryPrefix == 0) 4_294_967_296L else (1L shl (32 - summaryPrefix))

        // Check whether input prefixes cover 100% of the summary block without gaps (disjoint union size)
        val intervals = parsed.map {
            Ipv4Address.parse(it.networkAddress).rawValue.toULong() to
                Ipv4Address.parse(it.broadcastAddress).rawValue.toULong()
        }.sortedBy { it.first }
        var covered = 0L
        var curStart = intervals.first().first
        var curEnd = intervals.first().second
        for (i in 1 until intervals.size) {
            val (s, e) = intervals[i]
            if (s <= curEnd + 1UL) {
                if (e > curEnd) curEnd = e
            } else {
                covered += (curEnd - curStart + 1UL).toLong()
                curStart = s
                curEnd = e
            }
        }
        covered += (curEnd - curStart + 1UL).toLong()
        val exactFit = covered == summarySize

        CidrSummaryResult(
            inputPrefixes = parsed.map { "${it.networkAddress}/${it.prefixLength}" },
            summaryNetwork = "${u64ToIpv4(summaryNet)}/$summaryPrefix",
            summaryMask = u64ToIpv4(summaryMask),
            summaryRange = "${u64ToIpv4(summaryNet)} – ${u64ToIpv4(summaryBcast)}",
            exactContiguousFit = exactFit,
            explanation = if (exactFit) {
                "Exact contiguous summary route! Covers all ${parsed.size} prefixes with zero unallocated gaps."
            } else {
                "Supernet covers all ${parsed.size} prefixes (${covered} IPs) plus ${summarySize - covered} gap IP(s) — verify no unintended overlap before advertising in OSPF/BGP/EIGRP."
            }
        )
    }

    fun splitSubnet(baseCidr: String, newPrefix: Int): Result<List<Ipv4SubnetResult>> = runCatching {
        val base = calculateIpv4Subnet(baseCidr).getOrThrow()
        require(newPrefix in (base.prefixLength)..32) {
            "Target prefix /$newPrefix must be between /${base.prefixLength} and /32."
        }
        val bitDiff = newPrefix - base.prefixLength
        require(bitDiff <= 10) { "Splitting by $bitDiff bits creates ${1 shl bitDiff} subnets; limit is 1024 subnets per view." }
        val count = 1 shl bitDiff
        val baseNetU = Ipv4Address.parse(base.networkAddress).rawValue.toULong()
        val step = 1UL shl (32 - newPrefix)
        (0 until count).map { idx ->
            val subNet = baseNetU + (step * idx.toULong())
            calculateIpv4Subnet("${u64ToIpv4(subNet)}/$newPrefix").getOrThrow()
        }
    }

    // -------------------------------------------------------------------------
    // 5. IP Address Converter (Decimal, Binary, Hex, Dotted, CIDR)
    // -------------------------------------------------------------------------

    fun convertIpAddress(input: String): Result<IpConversionResult> = runCatching {
        val clean = input.trim()
        require(clean.isNotEmpty()) { "Enter dotted IPv4, IP/CIDR, 32-bit decimal, 0xHex, or 32-bit binary." }

        var prefix: Int? = null
        val ipPart = if (clean.contains("/")) {
            val parts = clean.split("/")
            prefix = parts[1].trim().toIntOrNull()?.also { require(it in 0..32) { "Prefix must be 0..32." } }
            parts[0].trim()
        } else {
            clean
        }

        val u32: ULong = when {
            ipPart.startsWith("0x", ignoreCase = true) -> {
                val hex = ipPart.substring(2)
                require(hex.length in 1..8) { "Hex IPv4 must be 1..8 hex digits." }
                hex.toULong(16)
            }
            ipPart.matches(Regex("^[01]{32}$")) -> ipPart.toULong(2)
            ipPart.matches(Regex("^[01]{8}\\.[01]{8}\\.[01]{8}\\.[01]{8}$")) ->
                ipPart.replace(".", "").toULong(2)
            ipPart.matches(Regex("^\\d+$")) -> {
                val n = ipPart.toULong()
                require(n <= 0xFFFF_FFFFUL) { "32-bit unsigned IPv4 integer must be 0..4294967295." }
                n
            }
            else -> Ipv4Address.parse(ipPart).rawValue.toULong()
        }

        val dotted = u64ToIpv4(u32)
        val maskStr = prefix?.let { u64ToIpv4(prefixToMaskU64(it)) }
        val wildStr = prefix?.let { u64ToIpv4(prefixToMaskU64(it).inv() and 0xFFFF_FFFFUL) }

        IpConversionResult(
            dottedDecimal = dotted,
            unsignedDecimal = u32.toLong(),
            dottedBinary = formatDottedBinary(u32),
            rawBinary32 = u64ToBinary32(u32),
            hexRepresentation = "0x%08X".format(u32.toLong()),
            prefixLength = prefix,
            subnetMask = maskStr,
            wildcardMask = wildStr
        )
    }

    // -------------------------------------------------------------------------
    // 6. Project-Integrated Enterprise IP & VLAN Planner + Exporter
    // -------------------------------------------------------------------------

    fun extractPlanFromTopology(engine: SimulationEngine): List<IpPlanEntry> {
        val entries = mutableListOf<IpPlanEntry>()
        val seenSubnets = mutableSetOf<String>()
        var seq = 1

        for (dev in engine.topology.devices.values) {
            if (dev is SwitchDevice) {
                for ((vlanId, vlanInfo) in dev.vlans) {
                    val svi = if (dev is MultilayerSwitchDevice) {
                        dev.interfaces.values.firstOrNull {
                            it.name.type == com.mobiletracer.engine.model.InterfaceType.VLAN &&
                                it.name.slotPort == vlanId.value.toString() &&
                                it.ipAddress != null
                        }
                    } else null
                    val cidr = svi?.ipAddress?.let { "${it.networkAddress}/${it.mask.prefixLength}" } ?: "Unassigned (L2 Only)"
                    val key = "${vlanId.value}|$cidr"
                    if (key in seenSubnets) continue
                    seenSubnets.add(key)

                    val assignedHosts = dev.interfaces.values
                        .filter { it.isSwitchport && it.accessVlan == vlanId }
                        .map { "${dev.hostname}:${it.name.shortName}" }
                    val dhcpScope = svi?.ipAddress?.let {
                        calculateIpv4Subnet(cidr).getOrNull()?.let { s -> "${s.firstUsableHost} - ${s.lastUsableHost}" }
                    } ?: "N/A"
                    entries.add(
                        IpPlanEntry(
                            id = "plan-${seq++}",
                            vlanId = vlanId.value,
                            name = vlanInfo.name,
                            departmentOrSystem = vlanInfo.name,
                            floorOrLocation = dev.hostname,
                            subnetCidr = cidr,
                            defaultGateway = svi?.ipAddress?.address?.toDottedDecimal() ?: "N/A",
                            dhcpScope = dhcpScope,
                            requiredHosts = maxOf(10, assignedHosts.size * 4),
                            assignedDevices = assignedHosts.joinToString(", "),
                            securityNotes = if (vlanId.value == 1) "Default VLAN 1 — move user ports to dedicated VLAN" else "Standard VLAN segmentation"
                        )
                    )
                }
            }
            if (dev is CiscoIosDevice && dev !is SwitchDevice) {
                for (iface in dev.interfaces.values) {
                    val cfg = iface.ipAddress ?: continue
                    val cidr = "${cfg.networkAddress}/${cfg.mask.prefixLength}"
                    if (cidr in seenSubnets) continue
                    seenSubnets.add(cidr)
                    val vlanNum = iface.dot1qEncapsulationVlan?.value ?: 0
                    entries.add(
                        IpPlanEntry(
                            id = "plan-${seq++}",
                            vlanId = vlanNum,
                            name = "${dev.hostname}-${iface.name.shortName}",
                            departmentOrSystem = iface.zoneName?.uppercase() ?: "Routed Transit/LAN",
                            floorOrLocation = dev.hostname,
                            subnetCidr = cidr,
                            defaultGateway = cfg.address.toDottedDecimal(),
                            dhcpScope = "Static / Routed",
                            requiredHosts = 2,
                            assignedDevices = "${dev.hostname}:${iface.name.shortName}",
                            securityNotes = iface.zoneName?.let { "ASA Zone '$it' (sec-level ${iface.securityLevel})" } ?: ""
                        )
                    )
                }
            }
        }
        return entries
    }

    fun auditAndExportIpPlan(entries: List<IpPlanEntry>): IpPlanAuditReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var totalCap = 0L

        // Duplicate VLAN ID detection (ignoring 0 = routed port)
        entries.filter { it.vlanId > 0 }.groupBy { it.vlanId }.forEach { (vid, group) ->
            if (vid !in 1..4094) errors.add("Invalid VLAN ID $vid (valid Cisco range is 1–4094).")
            if (group.size > 1) errors.add("Duplicate VLAN ID $vid used by: ${group.joinToString { it.name }}.")
        }

        // Parse valid subnets & detect overlaps + insufficient capacity + gateway outside subnet
        data class RangeRec(val entry: IpPlanEntry, val start: ULong, val end: ULong, val info: Ipv4SubnetResult)
        val parsed = mutableListOf<RangeRec>()
        for (e in entries) {
            if (!e.subnetCidr.contains("/")) continue
            val subRes = calculateIpv4Subnet(e.subnetCidr)
            val sub = subRes.getOrNull()
            if (sub == null) {
                errors.add("Invalid subnet '${e.subnetCidr}' on '${e.name}': ${subRes.exceptionOrNull()?.message}")
                continue
            }
            totalCap += sub.usableHosts
            if (e.requiredHosts > sub.usableHosts) {
                errors.add("Insufficient capacity on '${e.name}': requires ${e.requiredHosts} hosts, but ${e.subnetCidr} only provides ${sub.usableHosts} usable hosts.")
            } else if (e.requiredHosts > (sub.usableHosts * 0.85)) {
                warnings.add("High utilization (>85%) on '${e.name}' (${e.requiredHosts}/${sub.usableHosts} hosts) — consider enlarging prefix.")
            }

            if (e.defaultGateway.isNotBlank() && e.defaultGateway != "N/A") {
                val gw = Ipv4Address.parseOrNull(e.defaultGateway.trim())
                if (gw == null) {
                    errors.add("Invalid default gateway '${e.defaultGateway}' on '${e.name}'.")
                } else {
                    val gwU = gw.rawValue.toULong()
                    val sU = Ipv4Address.parse(sub.networkAddress).rawValue.toULong()
                    val eU = Ipv4Address.parse(sub.broadcastAddress).rawValue.toULong()
                    if (gwU !in sU..eU) {
                        errors.add("Gateway ${e.defaultGateway} for '${e.name}' is outside subnet ${sub.networkAddress}/${sub.prefixLength}.")
                    }
                }
            }
            parsed.add(
                RangeRec(
                    entry = e,
                    start = Ipv4Address.parse(sub.networkAddress).rawValue.toULong(),
                    end = Ipv4Address.parse(sub.broadcastAddress).rawValue.toULong(),
                    info = sub
                )
            )
        }

        for (i in parsed.indices) {
            for (j in i + 1 until parsed.size) {
                val a = parsed[i]
                val b = parsed[j]
                if (a.start <= b.end && b.start <= a.end) {
                    errors.add(
                        "Overlapping subnets: '${a.entry.name}' (${a.info.networkAddress}/${a.info.prefixLength}) overlaps '${b.entry.name}' (${b.info.networkAddress}/${b.info.prefixLength})."
                    )
                }
            }
        }

        val csv = buildString {
            appendLine("VLAN_ID,Name,Department_System,Location,Subnet_CIDR,Default_Gateway,DHCP_Scope,Required_Hosts,Assigned_Devices,Security_Notes")
            for (e in entries) {
                fun esc(s: String) = "\"${s.replace("\"", "\"\"")}\""
                appendLine(listOf(e.vlanId.toString(), esc(e.name), esc(e.departmentOrSystem), esc(e.floorOrLocation), esc(e.subnetCidr), esc(e.defaultGateway), esc(e.dhcpScope), e.requiredHosts.toString(), esc(e.assignedDevices), esc(e.securityNotes)).joinToString(","))
            }
        }.trimEnd()

        val md = buildString {
            appendLine("# Enterprise IP & VLAN Addressing Plan")
            appendLine("| VLAN | Name | System | Location | Subnet | Gateway | Required | Notes |")
            appendLine("|---|---|---|---|---|---|---|---|")
            for (e in entries) {
                appendLine("| ${e.vlanId} | ${e.name} | ${e.departmentOrSystem} | ${e.floorOrLocation} | `${e.subnetCidr}` | `${e.defaultGateway}` | ${e.requiredHosts} | ${e.securityNotes} |")
            }
            if (errors.isNotEmpty()) {
                appendLine("\n## Validation Errors")
                errors.forEach { appendLine("- [ERROR] $it") }
            }
            if (warnings.isNotEmpty()) {
                appendLine("\n## Warnings")
                warnings.forEach { appendLine("- [WARN] $it") }
            }
        }.trimEnd()

        return IpPlanAuditReport(
            entries = entries,
            errors = errors,
            warnings = warnings,
            totalUsableCapacity = totalCap,
            csvExport = csv,
            markdownExport = md
        )
    }

    // -------------------------------------------------------------------------
    // Internal Math Helpers
    // -------------------------------------------------------------------------

    private data class Quintuple<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

    internal fun prefixToMaskU64(prefix: Int): ULong =
        if (prefix == 0) 0UL else (0xFFFF_FFFFUL shl (32 - prefix)) and 0xFFFF_FFFFUL

    internal fun u64ToIpv4(v: ULong): String =
        "${(v shr 24) and 0xFFUL}.${(v shr 16) and 0xFFUL}.${(v shr 8) and 0xFFUL}.${v and 0xFFUL}"

    private fun u64ToBinary32(v: ULong): String =
        v.toString(2).padStart(32, '0')

    private fun formatDottedBinary(v: ULong): String {
        val b = u64ToBinary32(v)
        return "${b.substring(0, 8)}.${b.substring(8, 16)}.${b.substring(16, 24)}.${b.substring(24, 32)}"
    }

    private fun smallestPrefixForHosts(requiredHosts: Int, allowSlash31: Boolean): Int {
        if (requiredHosts == 1) return 32
        if (requiredHosts == 2 && allowSlash31) return 31
        var hostBits = 2
        while (((1L shl hostBits) - 2L) < requiredHosts.toLong() && hostBits < 32) {
            hostBits++
        }
        return (32 - hostBits).coerceIn(0, 30)
    }

    private fun classifyIpv4Scope(ipU: ULong): String {
        val o1 = ((ipU shr 24) and 0xFFUL).toInt()
        val o2 = ((ipU shr 16) and 0xFFUL).toInt()
        val o3 = ((ipU shr 8) and 0xFFUL).toInt()
        return when {
            o1 == 10 -> "Private (RFC 1918 — 10.0.0.0/8)"
            o1 == 172 && o2 in 16..31 -> "Private (RFC 1918 — 172.16.0.0/12)"
            o1 == 192 && o2 == 168 -> "Private (RFC 1918 — 192.168.0.0/16)"
            o1 == 100 && o2 in 64..127 -> "Carrier-Grade NAT (RFC 6598 — 100.64.0.0/10)"
            o1 == 127 -> "Loopback (RFC 1122 — 127.0.0.0/8)"
            o1 == 169 && o2 == 254 -> "Link-Local / APIPA (RFC 3927 — 169.254.0.0/16)"
            o1 == 192 && o2 == 0 && o3 == 2 -> "Documentation TEST-NET-1 (RFC 5737)"
            o1 == 198 && o2 == 51 && o3 == 100 -> "Documentation TEST-NET-2 (RFC 5737)"
            o1 == 203 && o2 == 0 && o3 == 113 -> "Documentation TEST-NET-3 (RFC 5737)"
            o1 in 224..239 -> "Multicast (RFC 5771 — 224.0.0.0/4)"
            o1 >= 240 -> "Reserved / Broadcast (240.0.0.0/4)"
            o1 == 0 -> "This Network / Default (RFC 1122 — 0.0.0.0/8)"
            else -> "Public Routable IPv4"
        }
    }

    private fun formatIpv6Expanded(value: BigInteger): String {
        val hex = value.toString(16).padStart(32, '0')
        return (0 until 8).joinToString(":") { i -> hex.substring(i * 4, i * 4 + 4) }
    }

    private fun formatIpv6Compressed(value: BigInteger): String {
        val groups = formatIpv6Expanded(value).split(":").map { it.trimStart('0').ifEmpty { "0" } }
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0
        for (i in groups.indices) {
            if (groups[i] == "0") {
                if (curStart == -1) curStart = i
                curLen++
                if (curLen > bestLen) {
                    bestLen = curLen
                    bestStart = curStart
                }
            } else {
                curStart = -1
                curLen = 0
            }
        }
        if (bestLen < 2) return groups.joinToString(":")
        val left = groups.subList(0, bestStart).joinToString(":")
        val right = groups.subList(bestStart + bestLen, groups.size).joinToString(":")
        return "$left::$right"
    }

    private fun classifyIpv6(bytes: ByteArray, intVal: BigInteger): String {
        if (intVal == BigInteger.ZERO) return "Unspecified (::/128)"
        if (intVal == BigInteger.ONE) return "Loopback (::1/128)"
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        return when {
            b0 == 0xFF -> "Multicast (ff00::/8)"
            b0 == 0xFE && (b1 and 0xC0) == 0x80 -> "Link-Local Unicast (fe80::/10)"
            (b0 and 0xFE) == 0xFC -> "Unique Local Address — ULA (fc00::/7)"
            b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8 -> "Documentation Prefix (2001:db8::/32)"
            (b0 and 0xE0) == 0x20 -> "Global Unicast Address — GUA (2000::/3)"
            else -> "Reserved / Special-Purpose IPv6"
        }
    }
}
