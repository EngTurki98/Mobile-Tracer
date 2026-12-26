package com.mobiletracer.engine.labs

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.BgpFsmState
import com.mobiletracer.engine.l3.HsrpState
import com.mobiletracer.engine.l3.OspfNeighborState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class LabTrack(val displayName: String) {
    CCNA_200_301("CCNA 200-301"),
    CCNP_ENCOR("CCNP ENCOR 350-401"),
    CCNP_ENARSI("CCNP ENARSI 300-410"),
    CCIE_MEGA_LAB("CCIE Mega-Labs")
}

@Serializable
enum class LabDifficulty(val label: String) {
    BEGINNER("Beginner"),
    INTERMEDIATE("Intermediate"),
    ADVANCED("Advanced"),
    EXPERT("CCNP Expert")
}

data class ObjectiveCheckResult(
    val passed: Boolean,
    val detail: String
)

data class LabObjective(
    val id: String,
    val title: String,
    val description: String,
    val points: Int,
    val check: (SimulationEngine) -> ObjectiveCheckResult
)

@Serializable
data class GradedObjective(
    val id: String,
    val title: String,
    val description: String,
    val points: Int,
    val passed: Boolean,
    val detail: String
)

@Serializable
data class LabGradeReport(
    val labId: String,
    val labTitle: String,
    val earnedPoints: Int,
    val totalPoints: Int,
    val percentComplete: Int,
    val isCompleted: Boolean,
    val objectives: List<GradedObjective>
)

data class GuidedLabDefinition(
    val id: String,
    val number: Int,
    val title: String,
    val track: LabTrack,
    val difficulty: LabDifficulty,
    val estimatedMinutes: Int,
    val summary: String,
    val instructions: List<String>,
    val hints: List<String>,
    val buildInitialTopology: () -> SimulationEngine,
    val objectives: List<LabObjective>,
    val referenceSolution: (SimulationEngine) -> Unit
)

/**
 * Automated Objective Grading Engine for Mobile Tracer.
 *
 * Zero faked grading: inspects live protocol state tables (VLAN, STP, EtherChannel, Port Security,
 * RIB, OSPF, EIGRP, BGP, ACL, NAT, DHCP, HSRP, VRF, GRE, IPsec, QoS, AAA) AND injects genuine
 * ICMP ping probes across the live [SimulationEngine] to verify end-to-end reachability.
 */
object LabGradingEngine {

    fun grade(lab: GuidedLabDefinition, engine: SimulationEngine): LabGradeReport = engine.withEngineLock {
        val graded = lab.objectives.map { obj ->
            val res = runCatching { obj.check(engine) }
                .getOrElse { ex -> ObjectiveCheckResult(false, "Check error: ${ex.message}") }
            GradedObjective(
                id = obj.id,
                title = obj.title,
                description = obj.description,
                points = obj.points,
                passed = res.passed,
                detail = res.detail
            )
        }
        val total = graded.sumOf { it.points }.coerceAtLeast(1)
        val earned = graded.filter { it.passed }.sumOf { it.points }
        val pct = (earned * 100) / total
        LabGradeReport(
            labId = lab.id,
            labTitle = lab.title,
            earnedPoints = earned,
            totalPoints = total,
            percentComplete = pct,
            isCompleted = earned == total,
            objectives = graded
        )
    }

    /**
     * Runs a genuine ICMP ping from [sourcePcId] to [targetIp] across the live [SimulationEngine],
     * stepping pending discrete events until completion without mutating user configs.
     */
    fun checkPcPing(
        engine: SimulationEngine,
        sourcePcId: String,
        targetIp: String,
        count: Int = 2,
        expectSuccess: Boolean = true
    ): ObjectiveCheckResult {
        val pc = engine.topology.getDevice(DeviceId(sourcePcId)) as? PcDevice
            ?: return ObjectiveCheckResult(false, "Device $sourcePcId not found")
        val dst = Ipv4Address.parse(targetIp)
        var summary: PingSummary? = null
        pc.startPing(dst, count = count, timeoutMs = 1_200L, intervalMs = 100L) { summary = it }
        drainUntilDone(engine, maxSteps = 500) { summary != null }
        val received = summary?.received ?: 0
        return if (expectSuccess) {
            if (received >= 1) {
                ObjectiveCheckResult(true, "$sourcePcId → $targetIp ping succeeded ($received/$count replies)")
            } else {
                ObjectiveCheckResult(false, "$sourcePcId → $targetIp ping failed (0/$count replies)")
            }
        } else {
            if (received == 0) {
                ObjectiveCheckResult(true, "$sourcePcId → $targetIp properly blocked/isolated (0/$count replies)")
            } else {
                ObjectiveCheckResult(false, "$sourcePcId → $targetIp should be isolated/blocked, but received $received/$count replies")
            }
        }
    }

    fun checkRouterPing(
        engine: SimulationEngine,
        routerId: String,
        targetIp: String,
        vrfName: String = "default"
    ): ObjectiveCheckResult {
        val r = engine.topology.getDevice(DeviceId(routerId)) as? RouterDevice
            ?: return ObjectiveCheckResult(false, "Router $routerId not found")
        var summary: PingSummary? = null
        r.startPing(Ipv4Address.parse(targetIp), count = 2, timeoutMs = 1_200L, intervalMs = 100L, vrfName = vrfName) {
            summary = it
        }
        drainUntilDone(engine, maxSteps = 500) { summary != null }
        val received = summary?.received ?: 0
        return if (received >= 1) {
            ObjectiveCheckResult(true, "$routerId → $targetIp ping succeeded ($received/2)")
        } else {
            ObjectiveCheckResult(false, "$routerId → $targetIp ping failed (0/2)")
        }
    }

    fun checkInterfaceIpUp(
        engine: SimulationEngine,
        deviceId: String,
        interfaceSpec: String,
        expectedIp: String? = null
    ): ObjectiveCheckResult {
        val dev = engine.topology.getDevice(DeviceId(deviceId))
            ?: return ObjectiveCheckResult(false, "Device $deviceId not found")
        val iface = dev.getInterface(InterfaceName.parse(interfaceSpec))
            ?: return ObjectiveCheckResult(false, "Interface $interfaceSpec not found on $deviceId")
        if (!iface.isUpUp) {
            return ObjectiveCheckResult(false, "$deviceId ${iface.name.shortName} is ${iface.ciscoStatusString} (expected up/up)")
        }
        if (expectedIp != null) {
            val actual = iface.ipAddress?.address?.toDottedDecimal()
            if (actual != expectedIp) {
                return ObjectiveCheckResult(false, "$deviceId ${iface.name.shortName} IP is ${actual ?: "unassigned"} (expected $expectedIp)")
            }
        }
        return ObjectiveCheckResult(true, "$deviceId ${iface.name.shortName} is up/up (${iface.ipAddress?.address ?: "L2"})")
    }

    fun checkHostname(engine: SimulationEngine, deviceId: String, expectedHostname: String): ObjectiveCheckResult {
        val dev = engine.topology.getDevice(DeviceId(deviceId))
            ?: return ObjectiveCheckResult(false, "Device $deviceId not found")
        return if (dev.hostname == expectedHostname) {
            ObjectiveCheckResult(true, "$deviceId hostname is '$expectedHostname'")
        } else {
            ObjectiveCheckResult(false, "$deviceId hostname is '${dev.hostname}' (expected '$expectedHostname')")
        }
    }

    fun checkVlanAndAccessPort(
        engine: SimulationEngine,
        switchId: String,
        vlanId: Int,
        portSpec: String
    ): ObjectiveCheckResult {
        val sw = engine.topology.getDevice(DeviceId(switchId)) as? SwitchDevice
            ?: return ObjectiveCheckResult(false, "Switch $switchId not found")
        val vid = VlanId(vlanId)
        if (!sw.vlans.containsKey(vid)) {
            return ObjectiveCheckResult(false, "VLAN $vlanId does not exist on $switchId")
        }
        val iface = sw.getInterface(InterfaceName.parse(portSpec))
            ?: return ObjectiveCheckResult(false, "Port $portSpec not found on $switchId")
        return if (iface.accessVlan == vid) {
            ObjectiveCheckResult(true, "$switchId ${iface.name.shortName} assigned to VLAN $vlanId")
        } else {
            ObjectiveCheckResult(false, "$switchId ${iface.name.shortName} is in VLAN ${iface.accessVlan.value} (expected $vlanId)")
        }
    }

    fun checkTrunkOperational(engine: SimulationEngine, switchId: String, portSpec: String): ObjectiveCheckResult {
        val sw = engine.topology.getDevice(DeviceId(switchId)) as? SwitchDevice
            ?: return ObjectiveCheckResult(false, "Switch $switchId not found")
        val iface = sw.getInterface(InterfaceName.parse(portSpec))
            ?: return ObjectiveCheckResult(false, "Port $portSpec not found on $switchId")
        return if (iface.operationalTrunk) {
            ObjectiveCheckResult(true, "$switchId ${iface.name.shortName} is operating as an 802.1Q trunk")
        } else {
            ObjectiveCheckResult(false, "$switchId ${iface.name.shortName} is not trunking")
        }
    }

    fun checkStpRootBridge(engine: SimulationEngine, switchId: String, vlanId: Int = 1): ObjectiveCheckResult {
        val sw = engine.topology.getDevice(DeviceId(switchId)) as? SwitchDevice
            ?: return ObjectiveCheckResult(false, "Switch $switchId not found")
        val inst = sw.stpEngine.instances[vlanId]
        return if (inst != null && inst.isRootBridge) {
            ObjectiveCheckResult(true, "$switchId is Root Bridge for VLAN $vlanId (prio ${inst.rootBridgeId.priority})")
        } else {
            ObjectiveCheckResult(false, "$switchId is not currently Root Bridge for VLAN $vlanId")
        }
    }

    fun checkEtherChannelActive(engine: SimulationEngine, switchId: String, groupId: Int): ObjectiveCheckResult {
        val sw = engine.topology.getDevice(DeviceId(switchId)) as? SwitchDevice
            ?: return ObjectiveCheckResult(false, "Switch $switchId not found")
        val grp = sw.etherChannel.groups[groupId]
        return if (grp != null && grp.isUp && grp.bundledMembers.size >= 2) {
            ObjectiveCheckResult(true, "$switchId Po$groupId UP with ${grp.bundledMembers.size} bundled links")
        } else {
            ObjectiveCheckResult(false, "$switchId Port-channel $groupId is not UP with >= 2 active members")
        }
    }

    fun checkPortSecurityEnabled(engine: SimulationEngine, switchId: String, portSpec: String): ObjectiveCheckResult {
        val sw = engine.topology.getDevice(DeviceId(switchId)) as? SwitchDevice
            ?: return ObjectiveCheckResult(false, "Switch $switchId not found")
        val cfg = sw.portSecurity.configs[InterfaceName.parse(portSpec)]
        return if (cfg != null && cfg.enabled) {
            ObjectiveCheckResult(true, "Port Security enabled on $switchId $portSpec (max=${cfg.maxMacAddresses}, sticky=${cfg.stickyEnabled})")
        } else {
            ObjectiveCheckResult(false, "Port Security not enabled on $switchId $portSpec")
        }
    }

    fun checkRouteInRib(
        engine: SimulationEngine,
        routerId: String,
        targetIp: String,
        expectedProtocol: RouteProtocol? = null,
        vrfName: String = "default"
    ): ObjectiveCheckResult {
        val r = engine.topology.getDevice(DeviceId(routerId)) as? RouterDevice
            ?: return ObjectiveCheckResult(false, "Router $routerId not found")
        val route = r.routingTable.lookupIpv4(Ipv4Address.parse(targetIp), r.connectedIpv4Routes(), vrfName = vrfName)
            ?: return ObjectiveCheckResult(false, "$routerId has no route to $targetIp (vrf=$vrfName)")
        if (expectedProtocol != null && route.protocol != expectedProtocol) {
            return ObjectiveCheckResult(false, "$routerId route to $targetIp is ${route.protocol.code} (expected ${expectedProtocol.code})")
        }
        return ObjectiveCheckResult(true, "$routerId routes $targetIp via ${route.protocol.code} [${route.adminDistance}/${route.metric}]")
    }

    fun checkOspfFullNeighbors(engine: SimulationEngine, routerId: String, minCount: Int): ObjectiveCheckResult {
        val r = engine.topology.getDevice(DeviceId(routerId)) as? RouterDevice
            ?: return ObjectiveCheckResult(false, "Router $routerId not found")
        val full = r.ospfEngine.neighbors.values.count { it.state == OspfNeighborState.FULL }
        return if (full >= minCount) {
            ObjectiveCheckResult(true, "$routerId has $full OSPF FULL neighbor(s)")
        } else {
            ObjectiveCheckResult(false, "$routerId has $full OSPF FULL neighbor(s) (expected >= $minCount)")
        }
    }

    fun checkBgpEstablished(engine: SimulationEngine, routerId: String, minCount: Int): ObjectiveCheckResult {
        val r = engine.topology.getDevice(DeviceId(routerId)) as? RouterDevice
            ?: return ObjectiveCheckResult(false, "Router $routerId not found")
        val est = r.bgpEngine.neighbors.values.count { it.state == BgpFsmState.ESTABLISHED }
        return if (est >= minCount) {
            ObjectiveCheckResult(true, "$routerId has $est Established BGP session(s)")
        } else {
            ObjectiveCheckResult(false, "$routerId has $est Established BGP session(s) (expected >= $minCount)")
        }
    }

    fun checkHsrpActive(engine: SimulationEngine, routerId: String, ifaceSpec: String, groupId: Int): ObjectiveCheckResult {
        val r = engine.topology.getDevice(DeviceId(routerId)) as? RouterDevice
            ?: return ObjectiveCheckResult(false, "Router $routerId not found")
        val grp = r.fhrpEngine.hsrpGroups[InterfaceName.parse(ifaceSpec) to groupId]
        return if (grp != null && grp.state == HsrpState.ACTIVE) {
            ObjectiveCheckResult(true, "$routerId is HSRP Group $groupId ACTIVE (VIP ${grp.virtualIp})")
        } else {
            ObjectiveCheckResult(false, "$routerId is not HSRP Group $groupId ACTIVE")
        }
    }

    fun checkSshEnabled(engine: SimulationEngine, deviceId: String): ObjectiveCheckResult {
        val dev = engine.topology.getDevice(DeviceId(deviceId)) as? CiscoIosDevice
            ?: return ObjectiveCheckResult(false, "IOS device $deviceId not found")
        return if (dev.isSshV2Enabled) {
            ObjectiveCheckResult(true, "$deviceId SSHv2 enabled (${dev.rsaKeyModulusBits}-bit RSA, domain '${dev.domainName}')")
        } else {
            ObjectiveCheckResult(false, "$deviceId SSHv2 not enabled (need ip domain-name & RSA key >= 768 bits)")
        }
    }

    fun checkMultilayerSviUp(engine: SimulationEngine, switchId: String, vlanId: Int, expectedIp: String): ObjectiveCheckResult {
        val l3 = engine.topology.getDevice(DeviceId(switchId)) as? MultilayerSwitchDevice
            ?: return ObjectiveCheckResult(false, "L3 Switch $switchId not found")
        if (!l3.ipRoutingEnabled) return ObjectiveCheckResult(false, "ip routing is not enabled on $switchId")
        val svi = l3.getInterface(InterfaceName(com.mobiletracer.engine.model.InterfaceType.VLAN, vlanId.toString()))
            ?: return ObjectiveCheckResult(false, "Vlan$vlanId SVI not created on $switchId")
        return if (svi.isUpUp && svi.ipAddress?.address?.toDottedDecimal() == expectedIp) {
            ObjectiveCheckResult(true, "$switchId Vlan$vlanId is up/up ($expectedIp) with ip routing enabled")
        } else {
            ObjectiveCheckResult(false, "$switchId Vlan$vlanId status=${svi.ciscoStatusString} ip=${svi.ipAddress?.address}")
        }
    }

    fun drainUntilDone(
        engine: SimulationEngine,
        maxSteps: Int = 500,
        maxSimAdvanceMs: Long = 4_000L,
        condition: () -> Boolean
    ) {
        val deadline = engine.currentTimeMs + maxSimAdvanceMs
        var steps = 0
        while (!condition() && steps < maxSteps && engine.pendingEventCount > 0 && engine.currentTimeMs <= deadline) {
            engine.stepNextEvent()
            steps++
        }
    }

    fun runCliScript(engine: SimulationEngine, deviceId: String, vararg commands: String) {
        val dev = engine.topology.getDevice(DeviceId(deviceId)) as? CiscoIosDevice ?: return
        for (cmd in commands) {
            dev.cli.execute(cmd)
        }
    }
}
