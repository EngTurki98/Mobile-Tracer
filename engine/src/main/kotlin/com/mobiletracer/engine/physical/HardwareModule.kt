package com.mobiletracer.engine.physical

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import kotlinx.serialization.Serializable

/**
 * Modular Cisco hardware cards and SFP transceivers that can be installed in open chassis bays
 * (strictly while the device is powered OFF).
 */
@Serializable
enum class HardwareModuleType(
    val code: String,
    val displayName: String,
    val description: String,
    val portCount: Int,
    val portInterfaceType: InterfaceType,
    val portMaxSpeed: LinkSpeed
) {
    EMPTY(
        code = "EMPTY",
        displayName = "Blank Cover Plate",
        description = "Empty hardware expansion bay",
        portCount = 0,
        portInterfaceType = InterfaceType.ETHERNET,
        portMaxSpeed = LinkSpeed.MBPS_100
    ),
    HWIC_2T(
        code = "HWIC-2T",
        displayName = "2-Port Serial High-Speed WAN Card",
        description = "Adds 2 synchronous Serial WAN interfaces (supports DCE clock rate)",
        portCount = 2,
        portInterfaceType = InterfaceType.SERIAL,
        portMaxSpeed = LinkSpeed.MBPS_10
    ),
    NIM_2T(
        code = "NIM-2T",
        displayName = "2-Port Serial Network Interface Module",
        description = "ISR 4000-series 2-port Serial WAN module (DCE/DTE)",
        portCount = 2,
        portInterfaceType = InterfaceType.SERIAL,
        portMaxSpeed = LinkSpeed.MBPS_10
    ),
    HWIC_4ESW(
        code = "HWIC-4ESW",
        displayName = "4-Port FastEthernet Switch Module",
        description = "Adds 4 FastEthernet ports to a router chassis",
        portCount = 4,
        portInterfaceType = InterfaceType.FAST_ETHERNET,
        portMaxSpeed = LinkSpeed.MBPS_100
    ),
    GLC_LH_SMD(
        code = "GLC-LH-SMD",
        displayName = "1000BASE-LX/LH Fiber SFP Transceiver",
        description = "Adds 1 GigabitEthernet optical SFP fiber uplink port",
        portCount = 1,
        portInterfaceType = InterfaceType.GIGABIT_ETHERNET,
        portMaxSpeed = LinkSpeed.MBPS_1000
    );

    fun generatePortNames(slotIndex: Int): List<InterfaceName> = when (this) {
        EMPTY -> emptyList()
        HWIC_2T, NIM_2T -> (0 until portCount).map { port ->
            InterfaceName(InterfaceType.SERIAL, "0/$slotIndex/$port")
        }
        HWIC_4ESW -> (0 until portCount).map { port ->
            InterfaceName(InterfaceType.FAST_ETHERNET, "0/$slotIndex/$port")
        }
        GLC_LH_SMD -> listOf(
            InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/$slotIndex/0")
        )
    }
}

/**
 * Physical expansion bay inside a Cisco Router or Switch chassis.
 */
data class HardwareSlot(
    val slotIndex: Int,
    val label: String,
    val acceptedModules: Set<HardwareModuleType>,
    var installedModule: HardwareModuleType = HardwareModuleType.EMPTY,
    val installedInterfaces: MutableList<InterfaceName> = mutableListOf()
)

sealed interface HardwareSwapResult {
    data class Success(
        val slotIndex: Int,
        val module: HardwareModuleType,
        val interfaces: List<InterfaceName>
    ) : HardwareSwapResult

    data class Rejected(val reason: String) : HardwareSwapResult
}
