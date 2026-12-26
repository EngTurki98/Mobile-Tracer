package com.mobiletracer.engine.model

import kotlinx.serialization.Serializable

/**
 * Authentic Cisco hardware models & IOS / IOS-XE capability profiles.
 * Commands, interface naming (`Gi1/0/1`, `Te1/1/1`, `Gi0/0/0`), `show version`,
 * `show inventory`, and feature availability strictly depend on the selected model!
 */
@Serializable
enum class CiscoHardwareModel(
    val displayName: String,
    val pid: String,
    val osFamily: String,
    val iosVersion: String,
    val softwareImage: String,
    val deviceType: DeviceType,
    val supportsIpRouting: Boolean,
    val supportsDynamicRouting: Boolean,
    val supportsSwitchports: Boolean,
    val supportsL2Security: Boolean,
    val supportsStatefulFirewall: Boolean = false
) {
    CATALYST_2960(
        displayName = "Catalyst 2960-24TT",
        pid = "WS-C2960-24TT-L",
        osFamily = "IOS",
        iosVersion = "15.0(2)SE4",
        softwareImage = "C2960-LANBASEK9-M",
        deviceType = DeviceType.SWITCH_L2,
        supportsIpRouting = false,
        supportsDynamicRouting = false,
        supportsSwitchports = true,
        supportsL2Security = true
    ),
    CATALYST_2960X(
        displayName = "Catalyst 2960-X-24TS-L",
        pid = "WS-C2960X-24TS-L",
        osFamily = "IOS",
        iosVersion = "15.2(7)E8",
        softwareImage = "C2960X-UNIVERSALK9-M",
        deviceType = DeviceType.SWITCH_L2,
        supportsIpRouting = false,
        supportsDynamicRouting = false,
        supportsSwitchports = true,
        supportsL2Security = true
    ),
    CATALYST_9200L(
        displayName = "Catalyst 9200L-24P-4G",
        pid = "C9200L-24P-4G",
        osFamily = "IOS-XE",
        iosVersion = "17.9.4a",
        softwareImage = "CAT9K_LITE_IOSXE",
        deviceType = DeviceType.SWITCH_L3,
        supportsIpRouting = true,
        supportsDynamicRouting = false,
        supportsSwitchports = true,
        supportsL2Security = true
    ),
    CATALYST_9300(
        displayName = "Catalyst 9300-24P",
        pid = "C9300-24P",
        osFamily = "IOS-XE",
        iosVersion = "17.9.4a",
        softwareImage = "CAT9K_IOSXE",
        deviceType = DeviceType.SWITCH_L3,
        supportsIpRouting = true,
        supportsDynamicRouting = true,
        supportsSwitchports = true,
        supportsL2Security = true
    ),
    CATALYST_3650(
        displayName = "Catalyst 3650-24PS",
        pid = "WS-C3650-24PS",
        osFamily = "IOS-XE",
        iosVersion = "16.12.4",
        softwareImage = "CAT3K_CAA-UNIVERSALK9-M",
        deviceType = DeviceType.SWITCH_L3,
        supportsIpRouting = true,
        supportsDynamicRouting = true,
        supportsSwitchports = true,
        supportsL2Security = true
    ),
    ISR_2911(
        displayName = "Cisco 2911 ISR",
        pid = "CISCO2911/K9",
        osFamily = "IOS",
        iosVersion = "15.1(4)M4",
        softwareImage = "C2900-UNIVERSALK9-M",
        deviceType = DeviceType.ROUTER,
        supportsIpRouting = true,
        supportsDynamicRouting = true,
        supportsSwitchports = false,
        supportsL2Security = false
    ),
    ISR_4321(
        displayName = "Cisco ISR 4321/K9",
        pid = "ISR4321/K9",
        osFamily = "IOS-XE",
        iosVersion = "17.6.5",
        softwareImage = "ISR4300-UNIVERSALK9-M",
        deviceType = DeviceType.ROUTER,
        supportsIpRouting = true,
        supportsDynamicRouting = true,
        supportsSwitchports = false,
        supportsL2Security = false
    ),
    ASA_5506X(
        displayName = "Cisco ASA 5506-X",
        pid = "ASA5506-K9",
        osFamily = "ASA",
        iosVersion = "9.16(4)",
        softwareImage = "asa9-16-4-smp-k8.bin",
        deviceType = DeviceType.FIREWALL,
        supportsIpRouting = true,
        supportsDynamicRouting = false,
        supportsSwitchports = false,
        supportsL2Security = false,
        supportsStatefulFirewall = true
    ),
    WLC_3504(
        displayName = "Cisco 3504 WLC",
        pid = "AIR-CT3504-K9",
        osFamily = "AireOS",
        iosVersion = "8.10.185.0",
        softwareImage = "AIR-CT3504-K9-8-10-185-0.aes",
        deviceType = DeviceType.WLC,
        supportsIpRouting = false,
        supportsDynamicRouting = false,
        supportsSwitchports = false,
        supportsL2Security = false
    ),
    AIRONET_2800(
        displayName = "Cisco Aironet 2802i",
        pid = "AIR-AP2802I-B-K9",
        osFamily = "CAPWAP",
        iosVersion = "8.10.185.0",
        softwareImage = "ap3g3-k9w8-tar",
        deviceType = DeviceType.ACCESS_POINT,
        supportsIpRouting = false,
        supportsDynamicRouting = false,
        supportsSwitchports = false,
        supportsL2Security = false
    );

    companion object {
        fun defaultFor(deviceType: DeviceType): CiscoHardwareModel = when (deviceType) {
            DeviceType.SWITCH_L2 -> CATALYST_2960
            DeviceType.SWITCH_L3 -> CATALYST_3650
            DeviceType.ROUTER -> ISR_2911
            DeviceType.FIREWALL -> ASA_5506X
            DeviceType.WLC -> WLC_3504
            DeviceType.ACCESS_POINT -> AIRONET_2800
            else -> CATALYST_2960
        }
    }
}

/**
 * Cisco IOS syslog record stored in each device's live logging buffer (`show logging`).
 */
@Serializable
data class DeviceSyslogEntry(
    val timestampMs: Long,
    val facility: String,
    val severity: Int,
    val mnemonic: String,
    val message: String
) {
    fun formatCiscoLine(): String {
        val totalSec = timestampMs / 1000L
        val h = (totalSec / 3600L) % 24L
        val m = (totalSec / 60L) % 60L
        val s = totalSec % 60L
        val ms = timestampMs % 1000L
        val ts = "%02d:%02d:%02d.%03d".format(h, m, s, ms)
        return "*$ts: %$facility-$severity-$mnemonic: $message"
    }
}

@Serializable
enum class NetworkEventCategory(val label: String) {
    LINK_STATE("Link State"),
    VLAN("VLAN"),
    MAC_LEARNING("MAC Table"),
    STP("Spanning Tree"),
    ARP("ARP"),
    DHCP("DHCP"),
    ROUTING("Routing"),
    SECURITY("Security / ACL"),
    FIREWALL("Firewall"),
    QOS("QoS"),
    WIRELESS("Wireless"),
    SYSTEM("System")
}

/**
 * Chronological network-wide event entry powering the Event Timeline & Diagnostics correlation.
 */
@Serializable
data class NetworkEventRecord(
    val eventId: Long,
    val timestampMs: Long,
    val deviceId: DeviceId,
    val interfaceName: InterfaceName? = null,
    val category: NetworkEventCategory,
    val severity: String = "INFO", // INFO, WARN, ERROR
    val title: String,
    val detail: String
)
