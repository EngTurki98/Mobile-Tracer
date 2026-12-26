package com.mobiletracer.engine.device

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.DuplexMode
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.topology.NetworkTopology

/**
 * Base class for all simulated network devices (Switches, Routers, PCs, Servers, Firewalls, APs).
 */
abstract class NetworkDevice(
    val id: DeviceId,
    var hostname: String,
    val deviceType: DeviceType,
    var canvasX: Float = 0f,
    var canvasY: Float = 0f
) {
    protected val _interfaces = LinkedHashMap<InterfaceName, NetworkInterface>()
    val interfaces: Map<InterfaceName, NetworkInterface> get() = _interfaces

    var poweredOn: Boolean = true
        private set

    internal var topology: NetworkTopology? = null

    protected val engine: SimulationEngine?
        get() = topology?.engine

    protected fun registerInterface(iface: NetworkInterface) {
        _interfaces[iface.name] = iface
    }

    fun getInterface(name: InterfaceName): NetworkInterface? = _interfaces[name]

    fun getInterface(nameOrAbbreviation: String): NetworkInterface? {
        val parsed = InterfaceName.parseOrNull(nameOrAbbreviation) ?: return null
        return _interfaces[parsed]
    }

    fun powerOff() {
        if (!poweredOn) return
        poweredOn = false
        onPowerOff()
        topology?.renegotiateLinksForDevice(id)
    }

    fun powerOn() {
        if (poweredOn) return
        poweredOn = true
        onPowerOn()
        topology?.renegotiateLinksForDevice(id)
    }

    fun setInterfaceAdminState(interfaceName: InterfaceName, state: AdminState) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        val wasErrDisabled = iface.errDisableReason != null
        if (iface.adminState == state && !wasErrDisabled) return
        if (state == AdminState.ADMIN_DOWN && iface.isUpUp) {
            onBeforeInterfaceShutdown(interfaceName)
        }
        iface.adminState = state
        if (state == AdminState.UP && wasErrDisabled) {
            iface.errDisableReason = null
        }
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    protected open fun onBeforeInterfaceShutdown(interfaceName: InterfaceName) {}

    fun shutdownInterface(interfaceName: InterfaceName) =
        setInterfaceAdminState(interfaceName, AdminState.ADMIN_DOWN)

    fun noShutdownInterface(interfaceName: InterfaceName) =
        setInterfaceAdminState(interfaceName, AdminState.UP)

    fun setInterfaceSpeed(interfaceName: InterfaceName, speed: LinkSpeed) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        iface.configuredSpeed = speed
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    fun setInterfaceDuplex(interfaceName: InterfaceName, duplex: DuplexMode) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        iface.configuredDuplex = duplex
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    protected val _hardwareSlots = LinkedHashMap<Int, com.mobiletracer.engine.physical.HardwareSlot>()
    val hardwareSlots: Map<Int, com.mobiletracer.engine.physical.HardwareSlot> get() = _hardwareSlots

    protected open fun nextModuleMacAddress(): com.mobiletracer.engine.model.MacAddress =
        com.mobiletracer.engine.model.MacAddressGenerator(oui = 0x000C_29L).next()

    protected open fun defaultModuleAdminState(): AdminState = AdminState.UP

    protected open fun defaultModuleMediaRole(): com.mobiletracer.engine.physical.MediaRole =
        com.mobiletracer.engine.physical.MediaRole.MDI

    protected open fun defaultModuleIsSwitchport(): Boolean = false

    protected fun registerHardwareSlot(slot: com.mobiletracer.engine.physical.HardwareSlot) {
        _hardwareSlots[slot.slotIndex] = slot
    }

    /**
     * Installs or replaces a modular hardware card (e.g. `HWIC-2T`, `NIM-2T`, `GLC-LH-SMD`).
     * Enforces authentic Cisco hardware safety: the device MUST be powered OFF first.
     */
    fun installModule(
        slotIndex: Int,
        moduleType: com.mobiletracer.engine.physical.HardwareModuleType
    ): com.mobiletracer.engine.physical.HardwareSwapResult {
        if (poweredOn) {
            return com.mobiletracer.engine.physical.HardwareSwapResult.Rejected(
                "Cannot add/remove a module when the power is on. Turn off the power switch first."
            )
        }
        val slot = _hardwareSlots[slotIndex]
            ?: return com.mobiletracer.engine.physical.HardwareSwapResult.Rejected("Hardware slot $slotIndex does not exist on $hostname.")

        if (moduleType == com.mobiletracer.engine.physical.HardwareModuleType.EMPTY) {
            return removeModule(slotIndex)
        }

        if (moduleType !in slot.acceptedModules) {
            return com.mobiletracer.engine.physical.HardwareSwapResult.Rejected(
                "Module ${moduleType.code} is not compatible with ${slot.label}."
            )
        }

        // Remove any previously installed module in this slot first
        if (slot.installedModule != com.mobiletracer.engine.physical.HardwareModuleType.EMPTY) {
            removeModuleLocked(slot)
        }

        val added = mutableListOf<InterfaceName>()
        for (portName in moduleType.generatePortNames(slotIndex)) {
            val iface = NetworkInterface(
                deviceId = id,
                name = portName,
                macAddress = nextModuleMacAddress(),
                maxSpeed = moduleType.portMaxSpeed,
                mediaRole = defaultModuleMediaRole(),
                initialAdminState = defaultModuleAdminState(),
                autoMdixEnabled = true,
                isSwitchport = defaultModuleIsSwitchport() &&
                    moduleType.portInterfaceType != com.mobiletracer.engine.model.InterfaceType.SERIAL
            )
            registerInterface(iface)
            slot.installedInterfaces.add(portName)
            added.add(portName)
        }
        slot.installedModule = moduleType
        return com.mobiletracer.engine.physical.HardwareSwapResult.Success(slotIndex, moduleType, added)
    }

    fun removeModule(slotIndex: Int): com.mobiletracer.engine.physical.HardwareSwapResult {
        if (poweredOn) {
            return com.mobiletracer.engine.physical.HardwareSwapResult.Rejected(
                "Cannot add/remove a module when the power is on. Turn off the power switch first."
            )
        }
        val slot = _hardwareSlots[slotIndex]
            ?: return com.mobiletracer.engine.physical.HardwareSwapResult.Rejected("Hardware slot $slotIndex does not exist on $hostname.")

        val removed = removeModuleLocked(slot)
        return com.mobiletracer.engine.physical.HardwareSwapResult.Success(
            slotIndex = slotIndex,
            module = com.mobiletracer.engine.physical.HardwareModuleType.EMPTY,
            interfaces = removed
        )
    }

    private fun removeModuleLocked(slot: com.mobiletracer.engine.physical.HardwareSlot): List<InterfaceName> {
        val removed = slot.installedInterfaces.toList()
        for (portName in removed) {
            val linkId = _interfaces[portName]?.connectedLinkId
            if (linkId != null) {
                topology?.disconnect(linkId)
            }
            _interfaces.remove(portName)
        }
        slot.installedInterfaces.clear()
        slot.installedModule = com.mobiletracer.engine.physical.HardwareModuleType.EMPTY
        return removed
    }

    fun setInterfaceAutoMdix(interfaceName: InterfaceName, enabled: Boolean) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        iface.autoMdixEnabled = enabled
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    fun setInterfaceClockRate(interfaceName: InterfaceName, bps: Long?) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        iface.clockRateBps = bps
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    /**
     * Transmits an [EthernetFrame] out of [egressInterface] onto its attached [com.mobiletracer.engine.physical.VirtualLink].
     * Returns `true` if successfully queued on the wire, or `false` if dropped at Layer 1.
     */
    protected open fun transmitFrame(
        egressInterface: InterfaceName,
        frame: EthernetFrame,
        traceSummary: String
    ): Boolean {
        val iface = _interfaces[egressInterface] ?: return false
        if (!poweredOn || !iface.isUpUp) {
            iface.counters.txDrops++
            return false
        }
        val topo = topology ?: return false
        val sent = topo.transmitFrame(
            sourceDeviceId = id,
            sourceInterface = egressInterface,
            frame = frame,
            traceSummary = traceSummary
        )
        if (sent) {
            iface.counters.txFrames++
            iface.counters.txBytes += frame.wireSizeBytes
        } else {
            iface.counters.txDrops++
        }
        return sent
    }

    /**
     * Entry point called by [NetworkTopology] when a frame arrives from a [com.mobiletracer.engine.physical.VirtualLink].
     */
    abstract fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    )

    internal open fun onInterfaceLinkStateChanged(interfaceName: InterfaceName, isNowUp: Boolean) {}

    protected open fun onPowerOff() {}

    protected open fun onPowerOn() {}
}
