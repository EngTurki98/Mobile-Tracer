package com.mobiletracer.engine.persistence

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Serializable Mobile Tracer (`.mtr`) lab document schema.
 */
@Serializable
data class MtrCanvasZone(
    val id: String,
    val label: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val colorHex: Long = 0xFF1D4ED8L
)

@Serializable
data class MtrCanvasNote(
    val id: String,
    val text: String,
    val x: Float,
    val y: Float
)

@Serializable
data class MtrLabDocument(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val labName: String,
    val description: String = "",
    val savedAtEpochMs: Long = 0L,
    val devices: List<MtrDeviceSnapshot>,
    val links: List<MtrLinkSnapshot>,
    val zones: List<MtrCanvasZone> = emptyList(),
    val notes: List<MtrCanvasNote> = emptyList()
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 2
    }
}

@Serializable
data class MtrDhcpPoolSnapshot(
    val name: String,
    val network: String? = null,
    val mask: String? = null,
    val defaultRouter: String? = null,
    val dnsServer: String? = null
)

@Serializable
data class MtrDeviceSnapshot(
    val id: String,
    val hostname: String,
    val deviceType: DeviceType,
    val hardwareModel: com.mobiletracer.engine.model.CiscoHardwareModel? = null,
    val canvasX: Float,
    val canvasY: Float,
    val poweredOn: Boolean = true,
    val pcIpv4Address: String? = null,
    val pcSubnetMask: String? = null,
    val pcDefaultGateway: String? = null,
    val pcDnsServer: String? = null,
    val runningConfig: String? = null,
    val startupConfig: String? = null,
    val rsaKeyModulusBits: Int? = null,
    val installedModules: Map<Int, com.mobiletracer.engine.physical.HardwareModuleType> = emptyMap(),
    val serverDnsRecords: Map<String, String> = emptyMap(),
    val serverAaaUsers: Map<String, String> = emptyMap(),
    val serverTacacsKey: String? = null,
    val serverRadiusKey: String? = null,
    val serverDhcpPools: List<MtrDhcpPoolSnapshot> = emptyList(),
    val wirelessLightweightMode: Boolean = false,
    val wirelessWlans: List<com.mobiletracer.engine.device.WlanProfile> = emptyList(),
    val wlcManagementIp: String? = null,
    val wlcManagementMask: String? = null
)

@Serializable
data class MtrLinkSnapshot(
    val id: String,
    val deviceA: String,
    val interfaceA: String,
    val deviceB: String,
    val interfaceB: String,
    val cableType: CableType,
    val propagationDelayMs: Long = 1L
)

/**
 * Pure-Kotlin serializer/deserializer for `.mtr` (Mobile Tracer) lab files.
 * Supports both compact GZIP-compressed `.mtr` binary archives and plain JSON.
 *
 * When loading a lab, Cisco IOS device configurations are replayed genuinely through
 * [com.mobiletracer.engine.cli.IosCliSession.replayConfigScript] so every interface, VLAN,
 * password, hostname, routing protocol, ACL/NAT/QoS/VPN policy, and L1 link state is reconstructed authentically.
 */
object MtrLabSerializer {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun captureFromEngine(
        engine: SimulationEngine,
        labName: String,
        description: String = "",
        savedAtEpochMs: Long = System.currentTimeMillis(),
        zones: List<MtrCanvasZone> = emptyList(),
        notes: List<MtrCanvasNote> = emptyList()
    ): MtrLabDocument {
        val deviceSnapshots = engine.topology.devices.values.map { device ->
            when (device) {
                is com.mobiletracer.engine.device.ServerDevice -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn,
                    pcIpv4Address = device.ipv4Address?.address?.toDottedDecimal(),
                    pcSubnetMask = device.ipv4Address?.mask?.toDottedDecimal(),
                    pcDefaultGateway = device.defaultGateway?.toDottedDecimal(),
                    pcDnsServer = device.dnsServer?.toDottedDecimal(),
                    serverDnsRecords = device.dnsRecords.mapValues { it.value.toDottedDecimal() },
                    serverAaaUsers = device.aaaUsers.toMap(),
                    serverTacacsKey = device.tacacsKey,
                    serverRadiusKey = device.radiusKey,
                    serverDhcpPools = device.dhcpEngine.pools.values.map { p ->
                        MtrDhcpPoolSnapshot(
                            name = p.name,
                            network = p.network?.toDottedDecimal(),
                            mask = p.mask?.toDottedDecimal(),
                            defaultRouter = p.defaultRouter?.toDottedDecimal(),
                            dnsServer = p.dnsServer?.toDottedDecimal()
                        )
                    }
                )
                is PcDevice -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn,
                    pcIpv4Address = device.ipv4Address?.address?.toDottedDecimal(),
                    pcSubnetMask = device.ipv4Address?.mask?.toDottedDecimal(),
                    pcDefaultGateway = device.defaultGateway?.toDottedDecimal(),
                    pcDnsServer = device.dnsServer?.toDottedDecimal()
                )
                is com.mobiletracer.engine.device.AccessPointDevice -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    hardwareModel = com.mobiletracer.engine.model.CiscoHardwareModel.AIRONET_2800,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn,
                    wirelessLightweightMode = device.isLightweightMode,
                    wirelessWlans = device.wlanProfiles.values.toList()
                )
                is com.mobiletracer.engine.device.WlcDevice -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    hardwareModel = com.mobiletracer.engine.model.CiscoHardwareModel.WLC_3504,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn,
                    wirelessWlans = device.wlans.values.toList(),
                    wlcManagementIp = device.managementPort.ipAddress?.address?.toDottedDecimal(),
                    wlcManagementMask = device.managementPort.ipAddress?.mask?.toDottedDecimal()
                )
                is CiscoIosDevice -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    hardwareModel = device.hardwareModel,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn,
                    runningConfig = device.generateRunningConfig(),
                    startupConfig = device.startupConfig,
                    rsaKeyModulusBits = device.rsaKeyModulusBits,
                    installedModules = device.hardwareSlots
                        .filterValues { it.installedModule != com.mobiletracer.engine.physical.HardwareModuleType.EMPTY }
                        .mapValues { it.value.installedModule }
                )
                else -> MtrDeviceSnapshot(
                    id = device.id.value,
                    hostname = device.hostname,
                    deviceType = device.deviceType,
                    canvasX = device.canvasX,
                    canvasY = device.canvasY,
                    poweredOn = device.poweredOn
                )
            }
        }

        val linkSnapshots = engine.topology.links.values.map { link ->
            MtrLinkSnapshot(
                id = link.id.value,
                deviceA = link.endpointADeviceId.value,
                interfaceA = link.endpointAInterface.canonical,
                deviceB = link.endpointBDeviceId.value,
                interfaceB = link.endpointBInterface.canonical,
                cableType = link.cableType,
                propagationDelayMs = link.propagationDelayMs
            )
        }

        return MtrLabDocument(
            labName = labName,
            description = description,
            savedAtEpochMs = savedAtEpochMs,
            devices = deviceSnapshots,
            links = linkSnapshots,
            zones = zones,
            notes = notes
        )
    }

    fun encodeToJson(document: MtrLabDocument): String = json.encodeToString(document)

    fun decodeFromJson(jsonText: String): MtrLabDocument = json.decodeFromString(jsonText)

    /**
     * Compresses [document] into standard GZIP `.mtr` bytes.
     */
    fun encodeToMtrBytes(document: MtrLabDocument): ByteArray {
        val rawBytes = encodeToJson(document).toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip -> gzip.write(rawBytes) }
        return out.toByteArray()
    }

    /**
     * Decodes `.mtr` bytes (auto-detects GZIP magic header `0x1F 0x8B` or raw UTF-8 JSON).
     */
    fun decodeFromMtrBytes(bytes: ByteArray): MtrLabDocument {
        val isGzip = bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0x1F &&
            (bytes[1].toInt() and 0xFF) == 0x8B
        val jsonText = if (isGzip) {
            GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            String(bytes, Charsets.UTF_8)
        }
        return decodeFromJson(jsonText)
    }

    /**
     * Reconstructs a live [SimulationEngine] and [com.mobiletracer.engine.topology.NetworkTopology]
     * from a saved [MtrLabDocument].
     */
    fun restoreIntoEngine(
        document: MtrLabDocument,
        initialMode: SimMode = SimMode.SIMULATION,
        macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x000C_29L, initialNic = 1L)
    ): SimulationEngine {
        val engine = SimulationEngine(initialMode = initialMode)

        // Step 1: Instantiate all devices and replay IOS configs before wiring links
        for (snap in document.devices) {
            val deviceId = DeviceId(snap.id)
            val model = snap.hardwareModel ?: com.mobiletracer.engine.model.CiscoHardwareModel.defaultFor(snap.deviceType)
            val device = when (snap.deviceType) {
                DeviceType.ROUTER -> RouterDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    gigabitPorts = if (model == com.mobiletracer.engine.model.CiscoHardwareModel.ISR_4321) 2 else 3,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY,
                    hardwareModelOverride = model
                )
                DeviceType.FIREWALL -> com.mobiletracer.engine.device.FirewallDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                )
                DeviceType.SWITCH_L2 -> SwitchDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY,
                    hardwareModel = model
                )
                DeviceType.SWITCH_L3 -> com.mobiletracer.engine.device.MultilayerSwitchDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY,
                    hardwareModel = model
                )
                DeviceType.PC, DeviceType.LAPTOP -> PcDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    deviceType = snap.deviceType,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                ).apply {
                    if (snap.pcIpv4Address != null && snap.pcSubnetMask != null) {
                        val ip = Ipv4Address.parse(snap.pcIpv4Address)
                        val mask = SubnetMask.parse(snap.pcSubnetMask)
                        val gw = snap.pcDefaultGateway?.let { Ipv4Address.parse(it) }
                        val dns = snap.pcDnsServer?.let { Ipv4Address.parse(it) }
                        configureIpv4(Ipv4InterfaceAddress(ip, mask), gw, dns)
                    } else if (snap.pcDnsServer != null) {
                        dnsServer = Ipv4Address.parse(snap.pcDnsServer)
                    }
                }
                DeviceType.SERVER -> com.mobiletracer.engine.device.ServerDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                ).apply {
                    if (snap.pcIpv4Address != null && snap.pcSubnetMask != null) {
                        val ip = Ipv4Address.parse(snap.pcIpv4Address)
                        val mask = SubnetMask.parse(snap.pcSubnetMask)
                        val gw = snap.pcDefaultGateway?.let { Ipv4Address.parse(it) }
                        val dns = snap.pcDnsServer?.let { Ipv4Address.parse(it) }
                        configureIpv4(Ipv4InterfaceAddress(ip, mask), gw, dns)
                    }
                    snap.serverDnsRecords.forEach { (host, ip) -> addDnsRecord(host, ip) }
                    snap.serverAaaUsers.forEach { (u, p) -> addAaaUser(u, p) }
                    tacacsKey = snap.serverTacacsKey
                    radiusKey = snap.serverRadiusKey
                    snap.serverDhcpPools.forEach { p ->
                        val pool = dhcpEngine.getOrCreatePool(p.name)
                        if (p.network != null && p.mask != null) {
                            pool.network = Ipv4Address.parse(p.network)
                            pool.mask = SubnetMask.parse(p.mask)
                        }
                        pool.defaultRouter = p.defaultRouter?.let { Ipv4Address.parse(it) }
                        pool.dnsServer = p.dnsServer?.let { Ipv4Address.parse(it) }
                    }
                }
                DeviceType.ACCESS_POINT -> com.mobiletracer.engine.device.AccessPointDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    isLightweightMode = snap.wirelessLightweightMode,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                ).apply {
                    snap.wirelessWlans.forEach { wlanProfiles[it.ssid] = it }
                }
                DeviceType.WLC -> com.mobiletracer.engine.device.WlcDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    initialManagementIp = if (snap.wlcManagementIp != null && snap.wlcManagementMask != null) {
                        Ipv4InterfaceAddress(Ipv4Address.parse(snap.wlcManagementIp), SubnetMask.parse(snap.wlcManagementMask))
                    } else null,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                ).apply {
                    snap.wirelessWlans.forEach { wlans[it.wlanId] = it }
                }
                else -> SwitchDevice(
                    id = deviceId,
                    hostname = snap.hostname,
                    macGenerator = macGenerator,
                    canvasX = snap.canvasX,
                    canvasY = snap.canvasY
                )
            }

            engine.topology.addDevice(device)

            if (snap.installedModules.isNotEmpty()) {
                device.powerOff()
                for ((slotIdx, modType) in snap.installedModules.entries.sortedBy { it.key }) {
                    device.installModule(slotIdx, modType)
                }
                device.powerOn()
            }

            if (device is CiscoIosDevice) {
                if (!snap.runningConfig.isNullOrBlank()) {
                    device.cli.replayConfigScript(snap.runningConfig)
                }
                if (snap.rsaKeyModulusBits != null) {
                    device.rsaKeyModulusBits = snap.rsaKeyModulusBits
                }
                device.startupConfig = snap.startupConfig
            }
        }

        // Step 2: Reconnect all virtual links (auto-triggers IEEE 802.3 L1 negotiation)
        for (linkSnap in document.links) {
            engine.topology.connect(
                deviceAId = DeviceId(linkSnap.deviceA),
                interfaceA = InterfaceName.parse(linkSnap.interfaceA),
                deviceBId = DeviceId(linkSnap.deviceB),
                interfaceB = InterfaceName.parse(linkSnap.interfaceB),
                cableType = linkSnap.cableType,
                propagationDelayMs = linkSnap.propagationDelayMs,
                customLinkId = LinkId(linkSnap.id)
            )
        }

        // Step 3: Apply saved power-off states after cabling so links reflect exact power status
        for (snap in document.devices) {
            if (!snap.poweredOn) {
                engine.topology.getDevice(DeviceId(snap.id))?.powerOff()
            }
        }

        return engine
    }
}
