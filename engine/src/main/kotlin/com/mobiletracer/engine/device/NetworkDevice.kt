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
        iface.adminState = state
        if (state == AdminState.UP && wasErrDisabled) {
            iface.errDisableReason = null
        }
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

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

    fun setInterfaceAutoMdix(interfaceName: InterfaceName, enabled: Boolean) {
        val iface = requireNotNull(_interfaces[interfaceName]) {
            "Interface ${interfaceName.canonical} not found on ${id.value}"
        }
        iface.autoMdixEnabled = enabled
        topology?.renegotiateLinksForInterface(id, interfaceName)
    }

    /**
     * Transmits an [EthernetFrame] out of [egressInterface] onto its attached [com.mobiletracer.engine.physical.VirtualLink].
     * Returns `true` if successfully queued on the wire, or `false` if dropped at Layer 1.
     */
    protected fun transmitFrame(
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
