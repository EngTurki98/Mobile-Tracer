package com.mobiletracer.engine.device

import com.mobiletracer.engine.cli.IosCliSession
import com.mobiletracer.engine.l3.ArpEntry
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.DuplexMode
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import kotlinx.serialization.Serializable

@Serializable
data class VlanConfig(
    val id: VlanId,
    var name: String,
    var active: Boolean = true
)

@Serializable
enum class LineType(val keyword: String) {
    CONSOLE("con"),
    VTY("vty")
}

@Serializable
data class LineKey(
    val type: LineType,
    val startIndex: Int,
    val endIndex: Int
) : Comparable<LineKey> {
    val label: String
        get() = if (startIndex == endIndex) "${type.keyword} $startIndex" else "${type.keyword} $startIndex $endIndex"

    override fun compareTo(other: LineKey): Int {
        val typeCmp = type.ordinal.compareTo(other.type.ordinal)
        if (typeCmp != 0) return typeCmp
        return startIndex.compareTo(other.startIndex)
    }
}

@Serializable
enum class LoginMode {
    NONE,
    PASSWORD,
    LOCAL
}

@Serializable
data class LineConfig(
    val key: LineKey,
    var password: String? = null,
    var loginMode: LoginMode = LoginMode.NONE,
    var loggingSynchronous: Boolean = false,
    var execTimeoutMinutes: Int = 10,
    var execTimeoutSeconds: Int = 0,
    var transportInput: Set<String> = emptySet()
)

@Serializable
data class LocalUser(
    val username: String,
    val privilege: Int = 1,
    val secret: String? = null,
    val password: String? = null
)

/**
 * Base class for Cisco IOS / IOS-XE managed devices (Catalyst switches, ISR routers, L3 switches).
 * Holds authoritative live configuration state from which `show running-config` is dynamically
 * generated and into which `reload` replays `startup-config`.
 */
abstract class CiscoIosDevice(
    id: DeviceId,
    hostname: String,
    deviceType: DeviceType,
    val defaultHostname: String,
    val defaultInterfaceAdminState: AdminState,
    val hardwareModel: com.mobiletracer.engine.model.CiscoHardwareModel = com.mobiletracer.engine.model.CiscoHardwareModel.defaultFor(deviceType),
    val iosVersion: String = hardwareModel.iosVersion,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : NetworkDevice(
    id = id,
    hostname = hostname,
    deviceType = deviceType,
    canvasX = canvasX,
    canvasY = canvasY
) {
    val syslogEntries: MutableList<com.mobiletracer.engine.model.DeviceSyslogEntry> = mutableListOf()

    fun logSyslog(
        facility: String,
        severity: Int,
        mnemonic: String,
        message: String,
        category: com.mobiletracer.engine.model.NetworkEventCategory = com.mobiletracer.engine.model.NetworkEventCategory.SYSTEM,
        interfaceName: InterfaceName? = null
    ) {
        val nowMs = engine?.currentTimeMs ?: 0L
        val entry = com.mobiletracer.engine.model.DeviceSyslogEntry(nowMs, facility, severity, mnemonic, message)
        if (syslogEntries.size >= 200) syslogEntries.removeAt(0)
        syslogEntries.add(entry)
        val sevLabel = when {
            severity <= 3 -> "ERROR"
            severity == 4 -> "WARN"
            else -> "INFO"
        }
        engine?.recordEvent(
            deviceId = id,
            category = category,
            title = "%$facility-$severity-$mnemonic",
            detail = message,
            interfaceName = interfaceName,
            severity = sevLabel
        )
    }

    var enableSecret: String? = null
    var enablePassword: String? = null
    var servicePasswordEncryption: Boolean = false
    var ipDomainLookup: Boolean = true
    var domainName: String? = null
    var bannerMotd: String? = null
    var ipRoutingEnabled: Boolean = deviceType == DeviceType.ROUTER || deviceType == DeviceType.FIREWALL
    var ipv6UnicastRouting: Boolean = false
    var rsaKeyModulusBits: Int? = null

    val isSshV2Enabled: Boolean
        get() = !domainName.isNullOrBlank() && (rsaKeyModulusBits ?: 0) >= 768

    open fun authenticateVty(protocol: String, username: String, password: String): Pair<Boolean, String> {
        val vty = lines.values.firstOrNull { it.key.type == LineType.VTY }
            ?: return false to "No VTY lines configured"
        val protoLower = protocol.lowercase()
        if (protoLower == "ssh" && !isSshV2Enabled) {
            return false to "SSHv2 not enabled (configure 'ip domain-name' and 'crypto key generate rsa modulus 1024')"
        }
        val allowedTransports = vty.transportInput
        val transportAllowed = when {
            allowedTransports.isEmpty() -> true // Default Cisco IOS allows telnet/ssh unless restricted
            "none" in allowedTransports -> false
            "all" in allowedTransports -> true
            else -> protoLower in allowedTransports
        }
        if (!transportAllowed) {
            return false to "Connection refused by VTY transport input (${allowedTransports.joinToString(" ")})"
        }
        return when (vty.loginMode) {
            LoginMode.LOCAL -> {
                val user = localUsers[username]
                val ok = when {
                    user == null -> false
                    user.secret != null -> verifySecret(password, user.secret)
                    user.password != null -> password == user.password
                    else -> false
                }
                if (ok) true to "Authenticated via $protocol as $username" else false to "Authentication failed"
            }
            LoginMode.PASSWORD -> {
                if (vty.password != null && password == vty.password) {
                    true to "Authenticated via $protocol"
                } else {
                    false to "Invalid VTY password"
                }
            }
            LoginMode.NONE -> false to "Password required, but none set on VTY"
        }
    }

    fun getOrCreateLoopback(number: Int): NetworkInterface {
        val name = InterfaceName(com.mobiletracer.engine.model.InterfaceType.LOOPBACK, number.toString())
        _interfaces[name]?.let { return it }
        val lo = NetworkInterface(
            deviceId = id,
            name = name,
            macAddress = nextModuleMacAddress(),
            maxSpeed = LinkSpeed.MBPS_1000,
            mediaRole = MediaRole.MDI,
            initialAdminState = AdminState.UP,
            autoMdixEnabled = true,
            isSwitchport = false
        ).apply {
            lineStatus = com.mobiletracer.engine.physical.LineStatus.UP
            protocolStatus = com.mobiletracer.engine.physical.ProtocolStatus.UP
        }
        registerInterface(lo)
        return lo
    }

    fun getOrCreateTunnel(number: Int): NetworkInterface {
        val name = InterfaceName(com.mobiletracer.engine.model.InterfaceType.TUNNEL, number.toString())
        _interfaces[name]?.let { return it }
        val tun = NetworkInterface(
            deviceId = id,
            name = name,
            macAddress = nextModuleMacAddress(),
            maxSpeed = LinkSpeed.MBPS_1000,
            mediaRole = MediaRole.MDI,
            initialAdminState = AdminState.UP,
            autoMdixEnabled = true,
            isSwitchport = false
        ).apply {
            lineStatus = com.mobiletracer.engine.physical.LineStatus.UP
            protocolStatus = com.mobiletracer.engine.physical.ProtocolStatus.UP
        }
        registerInterface(tun)
        return tun
    }

    fun formatIpv6InterfaceBrief(): String = buildString {
        for (iface in _interfaces.values.sortedBy { it.name }) {
            val status = if (iface.isUpUp) "up/up" else iface.ciscoStatusString
            appendLine("${iface.name.canonical.padEnd(22)} [$status]")
            if (iface.ipv6Address != null) {
                appendLine("    ${iface.linkLocalIpv6.toCompressedString()}")
                appendLine("    ${iface.ipv6Address}")
            } else {
                appendLine("    unassigned")
            }
        }
    }.trimEnd()

    val vlans: MutableMap<VlanId, VlanConfig> = linkedMapOf(
        VlanId.DEFAULT to VlanConfig(VlanId.DEFAULT, "default", active = true)
    )

    val lines: MutableMap<LineKey, LineConfig> = linkedMapOf(
        LineKey(LineType.CONSOLE, 0, 0) to LineConfig(LineKey(LineType.CONSOLE, 0, 0)),
        LineKey(LineType.VTY, 0, 4) to LineConfig(LineKey(LineType.VTY, 0, 4))
    )

    val localUsers: MutableMap<String, LocalUser> = linkedMapOf()

    val neighborDiscovery: com.mobiletracer.engine.l2.NeighborDiscoveryTable =
        com.mobiletracer.engine.l2.NeighborDiscoveryTable()

    val errDisableRecoveryCauses: MutableSet<com.mobiletracer.engine.physical.ErrDisableReason> = linkedSetOf()
    var errDisableRecoveryIntervalMs: Long = 300_000L

    /**
     * Saved NVRAM startup-config text (`null` means `startup-config is not present`).
     */
    var startupConfig: String? = null

    /**
     * Primary console CLI session for this device.
     */
    val cli: IosCliSession by lazy { IosCliSession(this) }

    fun triggerErrDisable(interfaceName: InterfaceName, reason: com.mobiletracer.engine.physical.ErrDisableReason) {
        val iface = _interfaces[interfaceName] ?: return
        if (iface.errDisableReason == reason) return
        iface.errDisableReason = reason
        topology?.renegotiateLinksForInterface(id, interfaceName)
        if (reason in errDisableRecoveryCauses) {
            val sim = engine ?: return
            sim.scheduleTimer(
                deviceId = id,
                timerKey = "errdisable-recover-${interfaceName.shortName}",
                delayMs = errDisableRecoveryIntervalMs
            ) {
                if (iface.errDisableReason == reason) {
                    iface.errDisableReason = null
                    topology?.renegotiateLinksForInterface(id, interfaceName)
                }
            }
        }
    }

    fun recoverErrDisableOnAdminBounce(interfaceName: InterfaceName) {
        val iface = _interfaces[interfaceName] ?: return
        if (iface.errDisableReason != null) {
            iface.errDisableReason = null
            topology?.renegotiateLinksForInterface(id, interfaceName)
        }
    }

    fun sendDiscoveryOnInterface(interfaceName: InterfaceName) {
        val iface = _interfaces[interfaceName] ?: return
        if (!poweredOn || !iface.isUpUp) return
        val capabilities = when (deviceType) {
            DeviceType.ROUTER -> "R"
            DeviceType.SWITCH_L3 -> "R S I"
            else -> "S I"
        }
        if (neighborDiscovery.cdpEnabled) {
            val cdpFrame = com.mobiletracer.engine.packet.EthernetFrame(
                srcMac = iface.macAddress,
                dstMac = com.mobiletracer.engine.model.MacAddress.CISCO_CONTROL_MULTICAST,
                payload = com.mobiletracer.engine.packet.CdpPacket(
                    deviceHostname = hostname,
                    localPortName = iface.name.shortName,
                    platform = deviceType.modelNumber,
                    capabilities = capabilities,
                    managementIp = iface.ipAddress?.address ?: firstManagementIp(),
                    nativeVlan = iface.trunkNativeVlan.value
                )
            )
            transmitFrame(interfaceName, cdpFrame, "CDP advertisement out ${interfaceName.shortName}")
        }
        if (neighborDiscovery.lldpEnabled) {
            val lldpFrame = com.mobiletracer.engine.packet.EthernetFrame(
                srcMac = iface.macAddress,
                dstMac = com.mobiletracer.engine.model.MacAddress.LLDP_MULTICAST,
                payload = com.mobiletracer.engine.packet.LldpPacket(
                    systemName = hostname,
                    chassisMac = iface.macAddress,
                    portId = iface.name.shortName,
                    systemDescription = "Cisco IOS ${deviceType.modelNumber}",
                    capabilities = capabilities
                )
            )
            transmitFrame(interfaceName, lldpFrame, "LLDP advertisement out ${interfaceName.shortName}")
        }
    }

    fun sendDiscoveryOnAllUpInterfaces() {
        for (iface in _interfaces.values) {
            if (iface.isUpUp && iface.connectedLinkId != null) {
                sendDiscoveryOnInterface(iface.name)
            }
        }
    }

    private fun firstManagementIp(): Ipv4Address? =
        _interfaces.values.firstOrNull { it.ipAddress != null }?.ipAddress?.address

    fun getOrCreateLine(type: LineType, start: Int, end: Int): LineConfig {
        val key = LineKey(type, start, end)
        return lines.getOrPut(key) { LineConfig(key) }
    }

    fun getOrCreateVlan(vlanId: VlanId): VlanConfig =
        vlans.getOrPut(vlanId) {
            VlanConfig(
                id = vlanId,
                name = "VLAN${vlanId.value.toString().padStart(4, '0')}",
                active = true
            )
        }

    fun deleteVlan(vlanId: VlanId): Boolean {
        if (vlanId == VlanId.DEFAULT) return false
        return vlans.remove(vlanId) != null
    }

    /**
     * Creates a logical subinterface (e.g. `GigabitEthernet0/0.10`) if its parent interface exists.
     */
    fun getOrCreateSubinterface(subinterfaceName: InterfaceName, macGenerator: MacAddressGenerator? = null): NetworkInterface? {
        _interfaces[subinterfaceName]?.let { return it }
        if (!subinterfaceName.slotPort.contains('.')) return null
        val parentSlot = subinterfaceName.slotPort.substringBefore('.')
        val parentName = InterfaceName(subinterfaceName.type, parentSlot)
        val parent = _interfaces[parentName] ?: return null
        val sub = NetworkInterface(
            deviceId = id,
            name = subinterfaceName,
            macAddress = macGenerator?.next() ?: parent.macAddress,
            maxSpeed = parent.maxSpeed,
            mediaRole = parent.mediaRole,
            initialAdminState = AdminState.UP,
            autoMdixEnabled = parent.autoMdixEnabled
        )
        sub.lineStatus = parent.lineStatus
        sub.protocolStatus = parent.protocolStatus
        registerInterface(sub)
        return sub
    }

    /**
     * Returns live ARP entries on L3-capable devices (empty on pure L2 switches without SVI).
     */
    open fun currentArpEntries(nowMs: Long): List<ArpEntry> = emptyList()

    open fun clearArpCache() {}

    /**
     * Dynamically generates clean, properly indented Cisco IOS `show running-config` output
     * directly from live device state.
     */
    open fun generateRunningConfig(): String = buildString {
        appendLine("Building configuration...")
        appendLine()
        appendLine("Current configuration :")
        appendLine("!")
        appendLine("version ${iosVersion.substringBefore('(')}")
        appendLine("no service timestamps log datetime msec")
        appendLine("no service timestamps debug datetime msec")
        if (servicePasswordEncryption) {
            appendLine("service password-encryption")
        } else {
            appendLine("no service password-encryption")
        }
        appendLine("!")
        appendLine("hostname $hostname")
        appendLine("!")
        if (enableSecret != null) {
            appendLine("enable secret 5 ${enableSecret!!}")
        }
        if (enablePassword != null) {
            val rendered = if (servicePasswordEncryption) "7 ${obfuscateType7(enablePassword!!)}" else enablePassword!!
            appendLine("enable password $rendered")
        }
        if (!ipDomainLookup) {
            appendLine("no ip domain-lookup")
        }
        if (domainName != null) {
            appendLine("ip domain-name $domainName")
        }
        if (rsaKeyModulusBits != null && domainName != null) {
            appendLine("crypto key generate rsa modulus ${rsaKeyModulusBits}")
        }
        if (deviceType == DeviceType.ROUTER && !ipRoutingEnabled) {
            appendLine("no ip routing")
        } else if (deviceType != DeviceType.ROUTER && ipRoutingEnabled) {
            appendLine("ip routing")
        }
        if (localUsers.isNotEmpty()) {
            appendLine("!")
            for (user in localUsers.values.sortedBy { it.username }) {
                val privPart = if (user.privilege != 1) " privilege ${user.privilege}" else ""
                when {
                    user.secret != null -> appendLine("username ${user.username}$privPart secret 5 ${hashSecret(user.secret)}")
                    user.password != null -> {
                        val pw = if (servicePasswordEncryption) "7 ${obfuscateType7(user.password)}" else user.password
                        appendLine("username ${user.username}$privPart password $pw")
                    }
                }
            }
        }
        // Custom VLANs (VLAN 1 is implicit default)
        val customVlans = vlans.values.filter { it.id != VlanId.DEFAULT }.sortedBy { it.id }
        if (customVlans.isNotEmpty()) {
            appendLine("!")
            for (vlan in customVlans) {
                appendLine("vlan ${vlan.id.value}")
                appendLine(" name ${vlan.name}")
                if (!vlan.active) {
                    appendLine(" shutdown")
                }
            }
        }
        if (!neighborDiscovery.cdpEnabled) {
            appendLine("no cdp run")
        }
        if (neighborDiscovery.lldpEnabled) {
            appendLine("lldp run")
        }
        for (cause in errDisableRecoveryCauses) {
            appendLine("errdisable recovery cause ${cause.cliLabel}")
        }
        if (errDisableRecoveryIntervalMs != 300_000L) {
            appendLine("errdisable recovery interval ${errDisableRecoveryIntervalMs / 1000L}")
        }
        appendDeviceSpecificGlobalConfig(this)
        // Interfaces
        for (iface in _interfaces.values.sortedBy { it.name }) {
            appendLine("!")
            appendLine("interface ${iface.name.canonical}")
            if (iface.description.isNotEmpty()) {
                appendLine(" description ${iface.description}")
            }
            if (iface.dot1qEncapsulationVlan != null) {
                val nativeSuffix = if (iface.isDot1qNative) " native" else ""
                appendLine(" encapsulation dot1Q ${iface.dot1qEncapsulationVlan!!.value}$nativeSuffix")
            }
            if ((deviceType == DeviceType.SWITCH_L2 || deviceType == DeviceType.SWITCH_L3) &&
                iface.name.type != com.mobiletracer.engine.model.InterfaceType.VLAN
            ) {
                if (!iface.isSwitchport) {
                    appendLine(" no switchport")
                } else {
                    when (iface.switchportMode) {
                        com.mobiletracer.engine.physical.SwitchportMode.ACCESS -> appendLine(" switchport mode access")
                        com.mobiletracer.engine.physical.SwitchportMode.TRUNK -> appendLine(" switchport mode trunk")
                        com.mobiletracer.engine.physical.SwitchportMode.DYNAMIC_DESIRABLE -> appendLine(" switchport mode dynamic desirable")
                        com.mobiletracer.engine.physical.SwitchportMode.DYNAMIC_AUTO -> Unit
                    }
                    if (iface.accessVlan != VlanId.DEFAULT) {
                        appendLine(" switchport access vlan ${iface.accessVlan.value}")
                    }
                    if (iface.voiceVlan != null) {
                        appendLine(" switchport voice vlan ${iface.voiceVlan!!.value}")
                    }
                    if (iface.trunkNativeVlan != VlanId.DEFAULT) {
                        appendLine(" switchport trunk native vlan ${iface.trunkNativeVlan.value}")
                    }
                    if (iface.allowedTrunkVlans != null) {
                        val listStr = com.mobiletracer.engine.l2.VlanListParser.formatCompact(iface.allowedTrunkVlans)
                        appendLine(" switchport trunk allowed vlan $listStr")
                    }
                    if (iface.dtpNonegotiate) {
                        appendLine(" switchport nonegotiate")
                    }
                }
            }
            appendDeviceSpecificPreIpInterfaceConfig(this, iface)
            if (iface.ipAddress != null) {
                appendLine(" ip address ${iface.ipAddress!!.address} ${iface.ipAddress!!.mask}")
            } else if (deviceType == DeviceType.ROUTER && !iface.name.slotPort.contains('.')) {
                appendLine(" no ip address")
            }
            appendDeviceSpecificInterfaceConfig(this, iface)
            if (iface.mtuBytes != 1500) {
                appendLine(" mtu ${iface.mtuBytes}")
            }
            if (iface.configuredSpeed != LinkSpeed.AUTO) {
                appendLine(" speed ${iface.configuredSpeed.label}")
            }
            if (iface.configuredDuplex != DuplexMode.AUTO) {
                appendLine(" duplex ${iface.configuredDuplex.label}")
            }
            if (iface.clockRateBps != null) {
                appendLine(" clock rate ${iface.clockRateBps}")
            }
            if (!iface.autoMdixEnabled) {
                appendLine(" no mdix auto")
            }
            if (iface.adminState == AdminState.ADMIN_DOWN) {
                appendLine(" shutdown")
            } else if (defaultInterfaceAdminState == AdminState.ADMIN_DOWN ||
                iface.name.type == com.mobiletracer.engine.model.InterfaceType.VLAN
            ) {
                appendLine(" no shutdown")
            }
        }
        appendLine("!")
        if (bannerMotd != null) {
            appendLine("banner motd ^C$bannerMotd^C")
            appendLine("!")
        }
        for (line in lines.values.sortedBy { it.key }) {
            appendLine("line ${line.key.label}")
            if (line.execTimeoutMinutes != 10 || line.execTimeoutSeconds != 0) {
                appendLine(" exec-timeout ${line.execTimeoutMinutes} ${line.execTimeoutSeconds}")
            }
            if (line.loggingSynchronous) {
                appendLine(" logging synchronous")
            }
            if (line.password != null) {
                val pw = if (servicePasswordEncryption) "7 ${obfuscateType7(line.password!!)}" else line.password!!
                appendLine(" password $pw")
            }
            when (line.loginMode) {
                LoginMode.NONE -> Unit
                LoginMode.PASSWORD -> appendLine(" login")
                LoginMode.LOCAL -> appendLine(" login local")
            }
            if (line.transportInput.isNotEmpty()) {
                appendLine(" transport input ${line.transportInput.joinToString(" ")}")
            }
        }
        appendLine("!")
        appendLine("end")
    }

    protected open fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {}

    protected open fun appendDeviceSpecificPreIpInterfaceConfig(builder: StringBuilder, iface: NetworkInterface) {}

    protected open fun appendDeviceSpecificInterfaceConfig(builder: StringBuilder, iface: NetworkInterface) {}

    fun saveRunningToStartup(): String {
        startupConfig = generateRunningConfig()
        return "Building configuration...\n[OK]"
    }

    fun eraseStartupConfig(): String {
        startupConfig = null
        return "Erasing the nvram filesystem will remove all configuration files! Continue? [confirm]\n[OK]\nErase of nvram: complete"
    }

    /**
     * Resets live running state back to factory defaults, then replays every executable
     * line from [startupConfig] through the real CLI parser (zero faking).
     */
    open fun resetRunningStateToDefaults() {
        hostname = defaultHostname
        enableSecret = null
        enablePassword = null
        servicePasswordEncryption = false
        ipDomainLookup = true
        domainName = null
        bannerMotd = null
        ipRoutingEnabled = deviceType == DeviceType.ROUTER
        vlans.clear()
        vlans[VlanId.DEFAULT] = VlanConfig(VlanId.DEFAULT, "default", active = true)
        lines.clear()
        lines[LineKey(LineType.CONSOLE, 0, 0)] = LineConfig(LineKey(LineType.CONSOLE, 0, 0))
        lines[LineKey(LineType.VTY, 0, 4)] = LineConfig(LineKey(LineType.VTY, 0, 4))
        localUsers.clear()

        // Remove logical subinterfaces created at runtime and reset physical interfaces
        val subinterfaceKeys = _interfaces.keys.filter { it.slotPort.contains('.') }
        subinterfaceKeys.forEach { _interfaces.remove(it) }

        for (iface in _interfaces.values) {
            iface.description = ""
            iface.ipAddress = null
            iface.accessVlan = VlanId.DEFAULT
            iface.configuredSpeed = LinkSpeed.AUTO
            iface.configuredDuplex = DuplexMode.AUTO
            iface.autoMdixEnabled = true
            iface.adminState = defaultInterfaceAdminState
            iface.counters.reset()
        }
        clearArpCache()
        topology?.renegotiateLinksForDevice(id)
    }

    fun formatIpInterfaceBrief(): String = buildString {
        appendLine(
            "${"Interface".padEnd(23)}${"IP-Address".padEnd(16)}${"OK?".padEnd(4)}${"Method".padEnd(7)}${"Status".padEnd(23)}Protocol"
        )
        for (iface in _interfaces.values.sortedBy { it.name }) {
            val ipStr = iface.ipAddress?.address?.toDottedDecimal() ?: "unassigned"
            val method = if (iface.ipAddress != null) "manual" else "unset"
            val status = when {
                iface.adminState == AdminState.ADMIN_DOWN -> "administratively down"
                iface.lineStatus == com.mobiletracer.engine.physical.LineStatus.UP -> "up"
                else -> "down"
            }
            val proto = if (iface.protocolStatus == com.mobiletracer.engine.physical.ProtocolStatus.UP) "up" else "down"
            appendLine(
                "${iface.name.canonical.padEnd(23)}${ipStr.padEnd(16)}${"YES".padEnd(4)}${method.padEnd(7)}${status.padEnd(23)}$proto"
            )
        }
    }

    fun formatInterfaceDetail(filter: InterfaceName? = null): String = buildString {
        val targets = if (filter != null) {
            listOfNotNull(_interfaces[filter])
        } else {
            _interfaces.values.sortedBy { it.name }
        }
        for (iface in targets) {
            val lineStr = when {
                iface.adminState == AdminState.ADMIN_DOWN -> "administratively down"
                iface.lineStatus == com.mobiletracer.engine.physical.LineStatus.UP -> "up"
                else -> "down"
            }
            val protoStr = if (iface.protocolStatus == com.mobiletracer.engine.physical.ProtocolStatus.UP) "up" else "down"
            appendLine("${iface.name.canonical} is $lineStr, line protocol is $protoStr")
            appendLine("  Hardware is ${iface.name.type.canonicalPrefix}, address is ${iface.macAddress.toCiscoString()} (bia ${iface.macAddress.toCiscoString()})")
            if (iface.description.isNotEmpty()) {
                appendLine("  Description: ${iface.description}")
            }
            if (iface.ipAddress != null) {
                appendLine("  Internet address is ${iface.ipAddress!!.toCidrString()}")
            }
            val duplexLabel = when (iface.operationalDuplex) {
                DuplexMode.FULL -> "Full-duplex"
                DuplexMode.HALF -> "Half-duplex"
                DuplexMode.AUTO -> "Auto-duplex"
            }
            appendLine("  MTU ${iface.mtuBytes} bytes, BW ${iface.operationalSpeed.mbps * 1000} Kbit/sec, DLY 100 usec")
            appendLine("  $duplexLabel, ${iface.operationalSpeed.mbps}Mb/s, media type is 10/100/1000BaseTX")
            appendLine("     ${iface.counters.rxFrames} packets input, ${iface.counters.rxBytes} bytes")
            appendLine("     ${iface.counters.rxDrops} input drops, ${iface.counters.crcErrors} CRC")
            appendLine("     ${iface.counters.txFrames} packets output, ${iface.counters.txBytes} bytes")
            appendLine("     ${iface.counters.txDrops} output drops")
        }
    }

    fun formatShowInterfacesStatus(): String = buildString {
        appendLine("Port      Name               Status       Vlan       Duplex  Speed Type")
        for (iface in _interfaces.values.sortedBy { it.name }) {
            if (iface.name.type == com.mobiletracer.engine.model.InterfaceType.VLAN ||
                iface.name.type == com.mobiletracer.engine.model.InterfaceType.LOOPBACK
            ) continue
            val status = when {
                iface.isErrDisabled -> "err-disabled"
                iface.adminState == AdminState.ADMIN_DOWN -> "disabled"
                iface.isUpUp -> "connected"
                else -> "notconnect"
            }
            val vlanCol = when {
                !iface.isSwitchport -> "routed"
                iface.operationalTrunk -> "trunk"
                else -> iface.accessVlan.value.toString()
            }
            val duplex = when {
                !iface.isUpUp -> "auto"
                iface.operationalDuplex == DuplexMode.FULL -> "a-full"
                iface.operationalDuplex == DuplexMode.HALF -> "a-half"
                else -> "auto"
            }
            val speed = if (!iface.isUpUp) "auto" else "a-${iface.operationalSpeed.mbps}"
            val mediaType = when (iface.name.type) {
                com.mobiletracer.engine.model.InterfaceType.TEN_GIGABIT_ETHERNET -> "10GBase-SR"
                com.mobiletracer.engine.model.InterfaceType.GIGABIT_ETHERNET -> "10/100/1000BaseTX"
                com.mobiletracer.engine.model.InterfaceType.SERIAL -> "Serial WAN"
                else -> "10/100BaseTX"
            }
            val desc = iface.description.take(18)
            appendLine(
                "${iface.name.shortName.padEnd(9)} ${desc.padEnd(18)} ${status.padEnd(12)} ${vlanCol.padEnd(10)} ${duplex.padEnd(7)} ${speed.padEnd(6)} $mediaType"
            )
        }
    }.trimEnd()

    fun formatShowLogging(): String = buildString {
        appendLine("Syslog logging: enabled (${syslogEntries.size} messages logged in local buffer)")
        appendLine("    Console logging: level debugging")
        appendLine("    Buffer logging: level debugging, ${syslogEntries.size} messages logged")
        appendLine()
        appendLine("Log Buffer (${syslogEntries.size} entries):")
        if (syslogEntries.isEmpty()) {
            appendLine("  (no syslog events recorded yet)")
        } else {
            for (entry in syslogEntries) {
                appendLine(entry.formatCiscoLine())
            }
        }
    }.trimEnd()

    fun formatShowInventory(): String = buildString {
        val serial = "MTX${id.value.hashCode().toUInt().toString(16).uppercase().padStart(8, '0')}"
        appendLine("NAME: \"${hardwareModel.displayName}\", DESCR: \"Cisco ${hardwareModel.displayName} (${hardwareModel.osFamily})\"")
        appendLine("PID: ${hardwareModel.pid.padEnd(20)}, VID: V01  , SN: $serial")
        for (slot in hardwareSlots.values.sortedBy { it.slotIndex }) {
            if (slot.installedModule != com.mobiletracer.engine.physical.HardwareModuleType.EMPTY) {
                appendLine()
                appendLine("NAME: \"${slot.label}\", DESCR: \"${slot.installedModule.description}\"")
                appendLine("PID: ${slot.installedModule.code.padEnd(20)}, VID: V01  , SN: MOD${slot.slotIndex}$serial")
            }
        }
    }.trimEnd()

    fun formatVlanBrief(): String = buildString {
        appendLine("VLAN Name                             Status    Ports")
        appendLine("---- -------------------------------- --------- -------------------------------")
        for (vlan in vlans.values.sortedBy { it.id }) {
            val ports = _interfaces.values
                .filter { it.isSwitchport && !it.operationalTrunk && it.accessVlan == vlan.id }
                .sortedBy { it.name }
                .joinToString(", ") { it.name.shortName }
            val status = if (vlan.active) "active" else "act/lshut"
            appendLine(
                "${vlan.id.value.toString().padEnd(4)} ${vlan.name.padEnd(32)} ${status.padEnd(9)} $ports"
            )
        }
    }

    fun formatShowVersion(): String = buildString {
        appendLine("Cisco ${hardwareModel.osFamily} Software, ${hardwareModel.displayName} (${hardwareModel.softwareImage}), Version $iosVersion")
        appendLine("Technical Support: Mobile Tracer Offline Cisco Simulator")
        appendLine("ROM: Bootstrap Program, Version 17.1(1r)")
        appendLine("$hostname uptime is ${(engine?.currentTimeMs ?: 0L) / 1000L} seconds")
        appendLine("cisco ${hardwareModel.pid} processor with ${_interfaces.size} physical/logical interfaces.")
        appendLine("Capabilities: L3Routing=${hardwareModel.supportsIpRouting}, DynamicRouting=${hardwareModel.supportsDynamicRouting}, Switchports=${hardwareModel.supportsSwitchports}, StatefulFW=${hardwareModel.supportsStatefulFirewall}")
        appendLine("Configuration register is 0x2102")
    }

    companion object {
        fun hashSecret(plain: String): String {
            if (plain.startsWith("\$1\$mTr0\$")) return plain
            val hash = plain.fold(0x1357_9BDF_2468_ACE0L) { acc, c -> (acc * 31L) xor c.code.toLong() }
            return "\$1\$mTr0\$${java.lang.Long.toHexString(hash).padStart(16, '0')}"
        }

        fun verifySecret(candidatePlain: String, storedSecret: String): Boolean =
            storedSecret == candidatePlain || storedSecret == hashSecret(candidatePlain)

        fun obfuscateType7(plain: String): String =
            plain.toByteArray(Charsets.UTF_8).joinToString("") { "%02X".format((it.toInt() xor 0x5A) and 0xFF) }

        fun deobfuscateType7(encoded: String): String {
            if (encoded.length % 2 != 0 || !encoded.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                return encoded
            }
            val bytes = ByteArray(encoded.length / 2) { i ->
                val v = encoded.substring(i * 2, i * 2 + 2).toInt(16)
                ((v xor 0x5A) and 0xFF).toByte()
            }
            return String(bytes, Charsets.UTF_8)
        }
    }
}
