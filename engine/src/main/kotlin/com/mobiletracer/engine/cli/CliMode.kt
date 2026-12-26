package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.LineKey
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.VlanId

/**
 * Complete Cisco IOS / IOS-XE CLI mode hierarchy and prompt state machine.
 */
sealed class CliMode {
    abstract val promptSuffix: String
    abstract val isConfigMode: Boolean
    abstract val parentMode: CliMode?

    fun formatPrompt(hostname: String): String = "$hostname$promptSuffix"

    data object UserExec : CliMode() {
        override val promptSuffix: String = ">"
        override val isConfigMode: Boolean = false
        override val parentMode: CliMode? = null
    }

    data object PrivilegedExec : CliMode() {
        override val promptSuffix: String = "#"
        override val isConfigMode: Boolean = false
        override val parentMode: CliMode = UserExec
    }

    data object GlobalConfig : CliMode() {
        override val promptSuffix: String = "(config)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = PrivilegedExec
    }

    data class InterfaceConfig(val interfaceName: InterfaceName) : CliMode() {
        override val promptSuffix: String = "(config-if)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class SubinterfaceConfig(val interfaceName: InterfaceName) : CliMode() {
        override val promptSuffix: String = "(config-subif)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class InterfaceRangeConfig(val interfaces: List<InterfaceName>) : CliMode() {
        override val promptSuffix: String = "(config-if-range)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class LineConfigMode(val lineKey: LineKey) : CliMode() {
        override val promptSuffix: String = "(config-line)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class VlanConfigMode(val vlanId: VlanId) : CliMode() {
        override val promptSuffix: String = "(config-vlan)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class RouterConfig(val protocol: String, val instanceId: String) : CliMode() {
        override val promptSuffix: String = "(config-router)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class RouterAfConfig(
        val parentRouter: RouterConfig,
        val addressFamily: String
    ) : CliMode() {
        override val promptSuffix: String = "(config-router-af)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = parentRouter
    }

    data class RouterAfInterfaceConfig(
        val parentAf: RouterAfConfig,
        val interfaceName: InterfaceName
    ) : CliMode() {
        override val promptSuffix: String = "(config-router-af-interface)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = parentAf
    }

    data class StdNamedAclConfig(val aclName: String) : CliMode() {
        override val promptSuffix: String = "(config-std-nacl)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class ExtNamedAclConfig(val aclName: String) : CliMode() {
        override val promptSuffix: String = "(config-ext-nacl)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class RouteMapConfig(
        val mapName: String,
        val action: String,
        val sequence: Int
    ) : CliMode() {
        override val promptSuffix: String = "(config-route-map)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class ClassMapConfig(val mapName: String) : CliMode() {
        override val promptSuffix: String = "(config-cmap)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class PolicyMapConfig(val mapName: String) : CliMode() {
        override val promptSuffix: String = "(config-pmap)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class PolicyMapClassConfig(
        val parentPolicy: PolicyMapConfig,
        val className: String
    ) : CliMode() {
        override val promptSuffix: String = "(config-pmap-c)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = parentPolicy
    }

    data class VrfConfig(val vrfName: String) : CliMode() {
        override val promptSuffix: String = "(config-vrf)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class IsakmpPolicyConfig(val priority: Int) : CliMode() {
        override val promptSuffix: String = "(config-isakmp)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class CryptoMapConfig(
        val mapName: String,
        val sequence: Int
    ) : CliMode() {
        override val promptSuffix: String = "(config-crypto-map)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }

    data class DhcpPoolConfig(val poolName: String) : CliMode() {
        override val promptSuffix: String = "(config-dhcp)#"
        override val isConfigMode: Boolean = true
        override val parentMode: CliMode = GlobalConfig
    }
}
