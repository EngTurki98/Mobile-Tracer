package com.mobiletracer.engine.diagnostics

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.InterfaceName
import kotlinx.serialization.Serializable

@Serializable
data class ConfigValidationReport(
    val deviceId: String,
    val hostname: String,
    val hardwareModel: String,
    val iosVersion: String,
    val generatedCommands: List<String>,
    val explanation: String,
    val warnings: List<String>,
    val unsupportedCommands: List<String>,
    val diffLines: List<String>,
    val expectedResult: String,
    val isValid: Boolean
)

/**
 * Model-aware Cisco IOS / IOS-XE / ASA Configuration Generator & Pre-Apply Validator.
 * Checks every command against the target device's exact hardware capabilities and available interfaces
 * before generating a unified diff against the live running-config.
 */
object CiscoConfigGeneratorValidator {

    enum class DeviceRoleTemplate(val label: String) {
        ACCESS_SWITCH_HARDENED("Hardened Access Switch (VLANs + PortFast + BPDU Guard + Snooping/DAI)"),
        CORE_L3_SWITCH("Core L3 Switch (SVIs + ip routing + Rapid-PVST Root)"),
        WAN_EDGE_ROUTER("WAN Edge Router (OSPF + SSHv2 + PAT Overload)"),
        ASA_PERIMETER_FW("Cisco ASA Perimeter Firewall (inside/outside zones + ACL + NAT)")
    }

    fun generateForRole(device: CiscoIosDevice, role: DeviceRoleTemplate): ConfigValidationReport {
        val ports = device.interfaces.values.sortedBy { it.name }
        val firstPort = ports.firstOrNull()?.name?.canonical ?: "GigabitEthernet0/0"
        val secondPort = ports.getOrNull(1)?.name?.canonical ?: firstPort
        val uplinkPort = ports.lastOrNull()?.name?.canonical ?: secondPort

        val (cmds, explanation, expected) = when (role) {
            DeviceRoleTemplate.ACCESS_SWITCH_HARDENED -> Triple(
                listOf(
                    "configure terminal",
                    "spanning-tree mode rapid-pvst",
                    "vlan 10",
                    "name STAFF",
                    "exit",
                    "vlan 20",
                    "name VOICE",
                    "exit",
                    "vlan 30",
                    "name GUEST",
                    "exit",
                    "ip dhcp snooping",
                    "ip dhcp snooping vlan 10,20,30",
                    "ip arp inspection vlan 10,20,30",
                    "interface $firstPort",
                    "description Access-Port-VLAN10",
                    "switchport mode access",
                    "switchport access vlan 10",
                    "switchport voice vlan 20",
                    "spanning-tree portfast",
                    "spanning-tree bpduguard enable",
                    "switchport port-security",
                    "switchport port-security maximum 2",
                    "switchport port-security mac-address sticky",
                    "exit",
                    "interface $uplinkPort",
                    "description Uplink-Trunk-To-Core",
                    "switchport mode trunk",
                    "switchport trunk allowed vlan 10,20,30",
                    "ip dhcp snooping trust",
                    "ip arp inspection trust",
                    "end"
                ),
                "Hardens ${device.hardwareModel.displayName} as an enterprise access switch with VLANs 10/20/30, Rapid-PVST+, PortFast + BPDU Guard, sticky Port Security, and trusted uplink DHCP Snooping + DAI.",
                "Access port $firstPort forwards VLAN 10+Voice 20 securely; uplink $uplinkPort trunks VLANs 10,20,30 with DHCP Snooping & DAI trust."
            )
            DeviceRoleTemplate.CORE_L3_SWITCH -> Triple(
                listOf(
                    "configure terminal",
                    "ip routing",
                    "spanning-tree mode rapid-pvst",
                    "spanning-tree vlan 10,20,30 root primary",
                    "vlan 10",
                    "name STAFF",
                    "exit",
                    "vlan 20",
                    "name VOICE",
                    "exit",
                    "vlan 30",
                    "name GUEST",
                    "exit",
                    "interface Vlan10",
                    "ip address 10.10.10.1 255.255.255.0",
                    "no shutdown",
                    "exit",
                    "interface Vlan20",
                    "ip address 10.10.20.1 255.255.255.0",
                    "no shutdown",
                    "exit",
                    "interface Vlan30",
                    "ip address 10.10.30.1 255.255.255.0",
                    "no shutdown",
                    "end"
                ),
                "Configures ${device.hardwareModel.displayName} as a Layer 3 Core/Distribution switch with Rapid-PVST Root Bridge election and Inter-VLAN SVIs for VLANs 10, 20, 30.",
                "Inter-VLAN routing becomes active across Vlan10, Vlan20, and Vlan30 with deterministic STP Root placement."
            )
            DeviceRoleTemplate.WAN_EDGE_ROUTER -> Triple(
                listOf(
                    "configure terminal",
                    "ip domain-name enterprise.local",
                    "crypto key generate rsa modulus 1024",
                    "username netadmin privilege 15 secret Cisco2026!",
                    "line vty 0 4",
                    "transport input ssh",
                    "login local",
                    "exit",
                    "interface $firstPort",
                    "description LAN-Inside",
                    "ip address 10.0.0.1 255.255.255.0",
                    "ip nat inside",
                    "no shutdown",
                    "exit",
                    "interface $secondPort",
                    "description WAN-Outside",
                    "ip address 203.0.113.1 255.255.255.252",
                    "ip nat outside",
                    "no shutdown",
                    "exit",
                    "ip access-list standard NAT_INSIDE",
                    "permit 10.0.0.0 0.255.255.255",
                    "exit",
                    "ip nat inside source list NAT_INSIDE interface $secondPort overload",
                    "router ospf 1",
                    "router-id 1.1.1.1",
                    "network 10.0.0.0 0.255.255.255 area 0",
                    "end"
                ),
                "Provisions ${device.hardwareModel.displayName} as an enterprise WAN edge router with SSHv2 management, OSPFv2 area 0, and PAT overload on $secondPort.",
                "SSHv2 secures VTY access, OSPF advertises internal 10.0.0.0/8 prefixes, and inside traffic NATs out $secondPort."
            )
            DeviceRoleTemplate.ASA_PERIMETER_FW -> Triple(
                listOf(
                    "configure terminal",
                    "interface $firstPort",
                    "nameif outside",
                    "security-level 0",
                    "ip address 198.51.100.1 255.255.255.252",
                    "ip nat outside",
                    "no shutdown",
                    "exit",
                    "interface $secondPort",
                    "nameif inside",
                    "security-level 100",
                    "ip address 10.10.0.1 255.255.255.0",
                    "ip nat inside",
                    "no shutdown",
                    "exit",
                    "ip access-list standard ASA_NAT",
                    "permit 10.10.0.0 0.0.0.255",
                    "exit",
                    "ip nat inside source list ASA_NAT interface $firstPort overload",
                    "ip route 0.0.0.0 0.0.0.0 198.51.100.2",
                    "end"
                ),
                "Configures ${device.hardwareModel.displayName} with stateful inside (100) / outside (0) zones, PAT overload, and default WAN routing.",
                "Outbound inside→outside sessions build stateful connections allowing return replies while unsolicited outside→inside traffic is blocked."
            )
        }

        return validateCommands(device, cmds, explanation, expected)
    }

    /**
     * Validates a proposed Cisco IOS/IOS-XE/ASA command list against [device]'s exact hardware model
     * and live running-config BEFORE applying anything.
     */
    fun validateCommands(
        device: CiscoIosDevice,
        commands: List<String>,
        explanation: String = "Validated Cisco configuration script",
        expectedResult: String = "Configuration applies cleanly to ${device.hostname}"
    ): ConfigValidationReport {
        val model = device.hardwareModel
        val warnings = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        val currentLines = device.generateRunningConfig().lines().map { it.trim() }.toSet()
        val diffLines = mutableListOf<String>()

        for (raw in commands) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("!")) continue
            val lower = line.lowercase()

            // Model capability checks
            if (lower == "ip routing" && !model.supportsIpRouting) {
                unsupported.add("'$line' — NOT supported on ${model.displayName} (Layer 2 only)")
            }
            if ((lower.startsWith("router ospf") || lower.startsWith("router eigrp") || lower.startsWith("router bgp")) &&
                !model.supportsDynamicRouting
            ) {
                unsupported.add("'$line' — Dynamic routing requires Catalyst 9300/3650 or Cisco ISR Router (not ${model.displayName})")
            }
            if ((lower.startsWith("switchport") || lower.startsWith("ip dhcp snooping") || lower.startsWith("ip arp inspection")) &&
                !model.supportsSwitchports
            ) {
                unsupported.add("'$line' — Switchport/L2 security command not supported on ${model.displayName}")
            }
            if ((lower.startsWith("nameif") || lower.startsWith("security-level")) && !model.supportsStatefulFirewall) {
                unsupported.add("'$line' — ASA zone command only supported on Cisco ASA 5506-X")
            }

            // Interface existence check
            if (lower.startsWith("interface ") && !lower.startsWith("interface range") &&
                !lower.startsWith("interface vlan") && !lower.startsWith("interface loopback") &&
                !lower.startsWith("interface tunnel") && !lower.startsWith("interface port-channel")
            ) {
                val ifToken = line.substringAfter("interface ").trim()
                val parsed = InterfaceName.parseOrNull(ifToken)
                if (parsed == null) {
                    warnings.add("Could not parse interface name '$ifToken'")
                } else if (!ifToken.contains('.') && device.getInterface(parsed) == null) {
                    warnings.add("Interface ${parsed.canonical} does not exist on ${device.hostname} (${model.displayName})")
                }
            }

            if (line !in currentLines && lower !in setOf("configure terminal", "conf t", "end", "exit", "enable")) {
                diffLines.add("+ $line")
            }
        }

        if (diffLines.isEmpty()) {
            warnings.add("No net configuration delta compared to current running-config.")
        }

        return ConfigValidationReport(
            deviceId = device.id.value,
            hostname = device.hostname,
            hardwareModel = model.displayName,
            iosVersion = "${model.osFamily} ${device.iosVersion}",
            generatedCommands = commands,
            explanation = explanation,
            warnings = warnings,
            unsupportedCommands = unsupported,
            diffLines = diffLines,
            expectedResult = expectedResult,
            isValid = unsupported.isEmpty()
        )
    }
}
