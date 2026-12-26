package com.mobiletracer.engine.toolkit

import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

@Serializable
data class WifiChannelInfo(
    val band: String,
    val channel: Int,
    val centerFreqMhz: Int,
    val widthsSupported: String,
    val nonOverlappingNote: String,
    val regulatoryNote: String
)

@Serializable
data class FrequencyWavelengthResult(
    val frequencyMhz: Double,
    val frequencyGhz: Double,
    val wavelengthMeters: Double,
    val wavelengthCentimeters: Double,
    val wavelengthMillimeters: Double,
    val explanation: String
)

@Serializable
data class PowerConversionResult(
    val dbm: Double,
    val dbw: Double,
    val milliwatts: Double,
    val watts: Double,
    val explanation: String
)

@Serializable
data class RfUnitConversionResult(
    val dbi: Double,
    val dbd: Double,
    val linearGainRatio: Double,
    val explanation: String
)

@Serializable
data class FsplResult(
    val frequencyMhz: Double,
    val distanceKm: Double,
    val fsplDb: Double,
    val explanation: String
)

@Serializable
data class WirelessLinkBudgetResult(
    val fsplDb: Double,
    val eirpDbm: Double,
    val estimatedRslDbm: Double,
    val fadeMarginDb: Double,
    val verdict: String, // PASS, MARGINAL, FAIL
    val explanation: String
)

@Serializable
enum class FiberMediaPreset(
    val label: String,
    val wavelengthNm: Int,
    val typicalAttenuationDbPerKm: Double
) {
    SMF_OS2_1310("Single-Mode OS2 (1310 nm)", 1310, 0.35),
    SMF_OS2_1550("Single-Mode OS2 (1550 nm)", 1550, 0.22),
    MMF_OM3_850("Multi-Mode OM3 (850 nm)", 850, 3.0),
    MMF_OM4_850("Multi-Mode OM4 (850 nm)", 850, 2.5),
    MMF_OM3_1300("Multi-Mode OM3/OM4 (1300 nm)", 1300, 1.0)
}

@Serializable
data class FiberLinkBudgetResult(
    val fiberLossDb: Double,
    val connectorLossDb: Double,
    val spliceLossDb: Double,
    val safetyMarginDb: Double,
    val totalLinkLossDb: Double,
    val estimatedRxPowerDbm: Double,
    val powerMarginDb: Double,
    val passed: Boolean,
    val explanation: String
)

@Serializable
data class CableMaterialResult(
    val dropCount: Int,
    val avgRunMeters: Double,
    val sparePercent: Double,
    val baseMeters: Double,
    val totalMetersWithSpare: Double,
    val totalFeetWithSpare: Double,
    val drums305mNeeded: Int,
    val explanation: String
)

@Serializable
enum class IeeePoeStandard(
    val label: String,
    val pseWattsMax: Double,
    val pdWattsMax: Double,
    val typicalNotes: String
) {
    AF_802_3AF("IEEE 802.3af (PoE Type 1)", 15.4, 12.95, "Basic IP phones, static indoor cameras"),
    AT_802_3AT("IEEE 802.3at (PoE+ Type 2)", 30.0, 25.5, "Enterprise Wi-Fi 6 APs, PTZ cameras, video phones"),
    BT_TYPE3("IEEE 802.3bt (UPOE / Type 3)", 60.0, 51.0, "Wi-Fi 6E/7 APs, smart LED lighting, PoE switches"),
    BT_TYPE4("IEEE 802.3bt (UPOE+ / Type 4)", 90.0, 71.3, "High-power PTZ/heater cameras, digital signage, thin clients")
}

@Serializable
data class PoeDeviceLoad(
    val label: String,
    val standard: IeeePoeStandard,
    val quantity: Int,
    val customPseWattsEach: Double? = null
)

@Serializable
data class PoeBudgetResult(
    val switchBudgetWatts: Double,
    val totalPseDrawWatts: Double,
    val totalPdDeliveredWatts: Double,
    val cableDissipationWatts: Double,
    val remainingBudgetWatts: Double,
    val utilizationPercent: Double,
    val withinBudget: Boolean,
    val breakdown: List<String>,
    val explanation: String
)

@Serializable
data class SwitchCapacityResult(
    val totalRequiredPorts: Int,
    val usablePortsPerSwitch: Int,
    val sparePercent: Double,
    val totalPortsWithSpare: Int,
    val switchesRequired: Int,
    val totalDeployedPorts: Int,
    val utilizationPercent: Double,
    val explanation: String
)

@Serializable
data class UplinkOversubscriptionResult(
    val accessSwitchCount: Int,
    val accessPortsPerSwitch: Int,
    val accessPortSpeedMbps: Double,
    val totalAccessAggregateGbps: Double,
    val uplinkCountPerSwitch: Int,
    val uplinkSpeedGbps: Double,
    val totalUplinkCapacityGbps: Double,
    val oversubscriptionRatio: Double,
    val ratioLabel: String,
    val assessment: String
)

@Serializable
data class AvailabilityResult(
    val availabilityPercent: Double,
    val downtimePerDay: String,
    val downtimePerMonth: String,
    val downtimePerYear: String,
    val downtimeSecondsPerYear: Double,
    val tierDescription: String
)

@Serializable
data class TopologyResilienceReport(
    val deviceCount: Int,
    val linkCount: Int,
    val singlePointsOfFailure: List<String>,
    val singleLinkBridges: List<String>,
    val gatewayRedundancyNotes: List<String>,
    val resilienceScorePercent: Int,
    val summary: String
)

@Serializable
data class RackPowerPlanResult(
    val rackCapacityU: Int,
    val usedU: Int,
    val freeU: Int,
    val totalWatts: Double,
    val estimatedVa: Double,
    val btuPerHour: Double,
    val ampsAt230V: Double,
    val ampsAt120V: Double,
    val circuitLimitWatts: Double,
    val powerUtilizationPercent: Double,
    val assumptions: String
)

/**
 * Pure-Kotlin Wireless RF, Fiber Optics, PoE, Capacity, Availability, Rack/Power,
 * and Live Topology Redundancy/SPOF Toolkit.
 */
object WirelessFiberCapacityToolkit {

    private const val SPEED_OF_LIGHT_MPS = 299_792_458.0

    // -------------------------------------------------------------------------
    // 1. Wireless RF Tools
    // -------------------------------------------------------------------------

    val WIFI_CHANNEL_REFERENCE: List<WifiChannelInfo> = listOf(
        WifiChannelInfo("2.4 GHz", 1, 2412, "20 MHz", "Primary non-overlapping (1-6-11 plan)", "Permitted globally (FCC/ETSI/CST Saudi Arabia)"),
        WifiChannelInfo("2.4 GHz", 6, 2437, "20 MHz", "Primary non-overlapping (1-6-11 plan)", "Permitted globally (FCC/ETSI/CST Saudi Arabia)"),
        WifiChannelInfo("2.4 GHz", 11, 2462, "20 MHz", "Primary non-overlapping (1-6-11 plan)", "Permitted globally (FCC/ETSI/CST Saudi Arabia)"),
        WifiChannelInfo("2.4 GHz", 12, 2467, "20 MHz", "Overlaps Ch 11", "ETSI/CST allowed; RESTRICTED in FCC (US)"),
        WifiChannelInfo("2.4 GHz", 13, 2472, "20 MHz", "Overlaps Ch 11", "ETSI/CST allowed; RESTRICTED in FCC (US)"),
        WifiChannelInfo("2.4 GHz", 14, 2484, "20 MHz (802.11b only)", "Japan DSSS only", "Japan ONLY — prohibited in FCC, ETSI, and Saudi Arabia"),
        WifiChannelInfo("5 GHz (UNII-1)", 36, 5180, "20/40/80/160 MHz", "Non-overlapping; non-DFS", "Indoor permitted globally (FCC/ETSI/CST)"),
        WifiChannelInfo("5 GHz (UNII-1)", 40, 5200, "20/40/80/160 MHz", "Non-overlapping; non-DFS", "Indoor permitted globally"),
        WifiChannelInfo("5 GHz (UNII-1)", 44, 5220, "20/40/80/160 MHz", "Non-overlapping; non-DFS", "Indoor permitted globally"),
        WifiChannelInfo("5 GHz (UNII-1)", 48, 5240, "20/40/80/160 MHz", "Non-overlapping; non-DFS", "Indoor permitted globally"),
        WifiChannelInfo("5 GHz (UNII-2A)", 52, 5260, "20/40/80/160 MHz", "Non-overlapping", "DFS (Dynamic Frequency Selection) & TPC required"),
        WifiChannelInfo("5 GHz (UNII-2C)", 100, 5500, "20/40/80/160 MHz", "Non-overlapping", "DFS required; Ch 120-128 weather radar CAC 10 min in ETSI"),
        WifiChannelInfo("5 GHz (UNII-3)", 149, 5745, "20/40/80 MHz", "Non-overlapping; non-DFS", "FCC/CST permitted; limited/SRD power in some ETSI domains"),
        WifiChannelInfo("5 GHz (UNII-3)", 165, 5825, "20 MHz only", "Non-overlapping; non-DFS", "FCC/CST permitted; 20 MHz channel only"),
        WifiChannelInfo("6 GHz (Wi-Fi 6E/7)", 5, 5975, "20/40/80/160/320 MHz", "PSC (Preferred Scanning Channel)", "FCC/CST Saudi Arabia (full 5925-7125 MHz); ETSI lower 500 MHz (5945-6425 MHz)"),
        WifiChannelInfo("6 GHz (Wi-Fi 6E/7)", 21, 6055, "20/40/80/160/320 MHz", "PSC Channel", "Check local regulatory domain (LPI / AFC for Standard Power)"),
        WifiChannelInfo("6 GHz (Wi-Fi 6E/7)", 37, 6135, "20/40/80/160/320 MHz", "PSC Channel", "Check local regulatory domain")
    )

    fun convertFrequencyAndWavelength(value: Double, inputUnit: String): Result<FrequencyWavelengthResult> = runCatching {
        require(value > 0.0) { "Value must be greater than zero." }
        val freqHz = when (inputUnit.uppercase()) {
            "MHZ" -> value * 1_000_000.0
            "GHZ" -> value * 1_000_000_000.0
            "METERS", "M" -> SPEED_OF_LIGHT_MPS / value
            "CM" -> SPEED_OF_LIGHT_MPS / (value / 100.0)
            else -> throw IllegalArgumentException("Unsupported unit '$inputUnit'. Use MHz, GHz, M, or CM.")
        }
        val mhz = freqHz / 1_000_000.0
        val ghz = freqHz / 1_000_000_000.0
        val lambdaM = SPEED_OF_LIGHT_MPS / freqHz
        FrequencyWavelengthResult(
            frequencyMhz = mhz,
            frequencyGhz = ghz,
            wavelengthMeters = lambdaM,
            wavelengthCentimeters = lambdaM * 100.0,
            wavelengthMillimeters = lambdaM * 1000.0,
            explanation = "λ = c / f (c = 299,792,458 m/s). Half-wave dipole length ≈ ${"%.2f".format(lambdaM * 50.0)} cm."
        )
    }

    fun convertPower(value: Double, inputUnit: String): Result<PowerConversionResult> = runCatching {
        val mw = when (inputUnit.uppercase()) {
            "DBM" -> 10.0.pow(value / 10.0)
            "DBW" -> 10.0.pow((value + 30.0) / 10.0)
            "MW" -> {
                require(value > 0.0) { "Power in mW must be > 0 (logarithmic scale has no 0 mW in dBm)." }
                value
            }
            "W" -> {
                require(value > 0.0) { "Power in Watts must be > 0." }
                value * 1000.0
            }
            else -> throw IllegalArgumentException("Unsupported power unit '$inputUnit'. Use dBm, dBW, mW, or W.")
        }
        val dbm = 10.0 * log10(mw)
        val dbw = dbm - 30.0
        val watts = mw / 1000.0
        PowerConversionResult(
            dbm = dbm,
            dbw = dbw,
            milliwatts = mw,
            watts = watts,
            explanation = "P(dBm) = 10·log10(P_mW). Rule of 3s & 10s: +3 dB doubles power, +10 dB multiplies power by 10x. 0 dBm = 1 mW; 30 dBm = 1 W."
        )
    }

    fun convertRfGainUnits(value: Double, inputUnit: String): Result<RfUnitConversionResult> = runCatching {
        val (dbi, dbd) = when (inputUnit.uppercase()) {
            "DBI" -> value to (value - 2.15)
            "DBD" -> (value + 2.15) to value
            "DB" -> value to (value - 2.15)
            else -> throw IllegalArgumentException("Use dBi, dBd, or dB for antenna gain conversion.")
        }
        val ratio = 10.0.pow(dbi / 10.0)
        RfUnitConversionResult(
            dbi = dbi,
            dbd = dbd,
            linearGainRatio = ratio,
            explanation = "dBi = dBd + 2.15 dB (dipole has 2.15 dBi gain over an isotropic radiator). IMPORTANT: dB, dBi, and dBd are RELATIVE gain/loss ratios and CANNOT be converted directly into absolute power (dBm, mW, W) without a known transmit power reference!"
        )
    }

    fun calculateFspl(frequencyMhz: Double, distanceKm: Double): Result<FsplResult> = runCatching {
        require(frequencyMhz > 0.0) { "Frequency must be > 0 MHz." }
        require(distanceKm > 0.0) { "Distance must be > 0 km." }
        // Exact ITU Free-Space Path Loss: FSPL(dB) = 20*log10(d_km) + 20*log10(f_MHz) + 32.44778
        val fspl = 20.0 * log10(distanceKm) + 20.0 * log10(frequencyMhz) + 32.44778
        FsplResult(
            frequencyMhz = frequencyMhz,
            distanceKm = distanceKm,
            fsplDb = fspl,
            explanation = "FSPL = 20·log10(d_km) + 20·log10(f_MHz) + 32.45 dB. Doubling distance OR frequency adds +6.02 dB of path loss."
        )
    }

    fun calculateWirelessLinkBudget(
        txPowerDbm: Double,
        txAntennaGainDbi: Double,
        txCableAndConnLossDb: Double,
        frequencyMhz: Double,
        distanceKm: Double,
        rxAntennaGainDbi: Double,
        rxCableAndConnLossDb: Double,
        rxSensitivityDbm: Double
    ): Result<WirelessLinkBudgetResult> = runCatching {
        require(txCableAndConnLossDb >= 0.0 && rxCableAndConnLossDb >= 0.0) { "Cable/connector losses must be >= 0 dB." }
        val fspl = calculateFspl(frequencyMhz, distanceKm).getOrThrow().fsplDb
        val eirp = txPowerDbm + txAntennaGainDbi - txCableAndConnLossDb
        val rsl = eirp - fspl + rxAntennaGainDbi - rxCableAndConnLossDb
        val margin = rsl - rxSensitivityDbm
        val verdict = when {
            margin >= 15.0 -> "PASS (Healthy >= 15 dB fade margin)"
            margin >= 6.0 -> "MARGINAL (6–15 dB fade margin — vulnerable to rain/obstruction)"
            else -> "FAIL (< 6 dB margin — link unreliable or below receiver sensitivity)"
        }
        WirelessLinkBudgetResult(
            fsplDb = fspl,
            eirpDbm = eirp,
            estimatedRslDbm = rsl,
            fadeMarginDb = margin,
            verdict = verdict,
            explanation = "EIRP = ${"%.2f".format(eirp)} dBm; RSL = EIRP - FSPL(${"%.2f".format(fspl)} dB) + RxGain - RxLoss = ${"%.2f".format(rsl)} dBm; Fade Margin = RSL - RxSens(${"%.1f".format(rxSensitivityDbm)} dBm) = ${"%.2f".format(margin)} dB."
        )
    }

    // -------------------------------------------------------------------------
    // 2. Fiber Optics, Structured Cabling & IEEE PoE Calculators
    // -------------------------------------------------------------------------

    fun calculateFiberLinkBudget(
        lengthKm: Double,
        attenuationDbPerKm: Double,
        connectorCount: Int,
        lossPerConnectorDb: Double = 0.5,
        spliceCount: Int,
        lossPerSpliceDb: Double = 0.1,
        safetyMarginDb: Double = 3.0,
        txPowerDbm: Double = -5.0,
        rxSensitivityDbm: Double = -20.0
    ): Result<FiberLinkBudgetResult> = runCatching {
        require(lengthKm >= 0.0 && attenuationDbPerKm >= 0.0) { "Fiber length and attenuation must be >= 0." }
        require(connectorCount >= 0 && spliceCount >= 0) { "Connector and splice counts must be >= 0." }
        require(lossPerConnectorDb >= 0.0 && lossPerSpliceDb >= 0.0 && safetyMarginDb >= 0.0) { "Losses/margins must be >= 0 dB." }

        val fiberLoss = lengthKm * attenuationDbPerKm
        val connLoss = connectorCount * lossPerConnectorDb
        val spliceLoss = spliceCount * lossPerSpliceDb
        val totalLoss = fiberLoss + connLoss + spliceLoss + safetyMarginDb
        val rxPower = txPowerDbm - totalLoss
        val margin = rxPower - rxSensitivityDbm
        val passed = margin >= 0.0

        FiberLinkBudgetResult(
            fiberLossDb = fiberLoss,
            connectorLossDb = connLoss,
            spliceLossDb = spliceLoss,
            safetyMarginDb = safetyMarginDb,
            totalLinkLossDb = totalLoss,
            estimatedRxPowerDbm = rxPower,
            powerMarginDb = margin,
            passed = passed,
            explanation = "Total Loss = Fiber(${"%.2f".format(fiberLoss)} dB) + Connectors(${"%.2f".format(connLoss)} dB) + Splices(${"%.2f".format(spliceLoss)} dB) + Safety(${"%.2f".format(safetyMarginDb)} dB) = ${"%.2f".format(totalLoss)} dB. Est. Rx = ${"%.2f".format(rxPower)} dBm vs Sensitivity ${"%.1f".format(rxSensitivityDbm)} dBm."
        )
    }

    fun calculateCableMaterials(
        dropCount: Int,
        avgRunMeters: Double,
        sparePercent: Double = 15.0,
        drumLengthMeters: Double = 305.0
    ): Result<CableMaterialResult> = runCatching {
        require(dropCount > 0) { "Drop count must be > 0." }
        require(avgRunMeters in 1.0..100.0) { "TIA-568 horizontal copper channel limit is 90 m permanent link (100 m channel)." }
        require(sparePercent in 0.0..100.0) { "Spare percentage must be 0..100%." }
        require(drumLengthMeters > 0.0) { "Drum length must be > 0 m." }

        val base = dropCount * avgRunMeters
        val totalM = base * (1.0 + sparePercent / 100.0)
        val totalFt = totalM * 3.28084
        val drums = ceil(totalM / drumLengthMeters).toInt()
        CableMaterialResult(
            dropCount = dropCount,
            avgRunMeters = avgRunMeters,
            sparePercent = sparePercent,
            baseMeters = base,
            totalMetersWithSpare = totalM,
            totalFeetWithSpare = totalFt,
            drums305mNeeded = drums,
            explanation = "$dropCount drops × ${"%.1f".format(avgRunMeters)} m + ${"%.0f".format(sparePercent)}% service loop/spare = ${"%.1f".format(totalM)} m (${"%.0f".format(totalFt)} ft) → $drums standard 305 m (1,000 ft) box(es)."
        )
    }

    fun calculatePoeBudget(
        switchBudgetWatts: Double,
        loads: List<PoeDeviceLoad>
    ): Result<PoeBudgetResult> = runCatching {
        require(switchBudgetWatts > 0.0) { "Switch PoE budget must be > 0 W." }
        require(loads.isNotEmpty()) { "Add at least one PoE powered device load." }

        var totalPse = 0.0
        var totalPd = 0.0
        val breakdown = mutableListOf<String>()

        for (item in loads) {
            val qty = item.quantity.coerceAtLeast(0)
            if (qty == 0) continue
            val pseEach = item.customPseWattsEach ?: item.standard.pseWattsMax
            val ratio = item.standard.pdWattsMax / item.standard.pseWattsMax
            val pdEach = pseEach * ratio
            totalPse += pseEach * qty
            totalPd += pdEach * qty
            breakdown.add("${qty}× ${item.label} [${item.standard.label}]: ${"%.1f".format(pseEach * qty)} W PSE (${"%.1f".format(pdEach * qty)} W delivered at PD)")
        }

        val cableLoss = (totalPse - totalPd).coerceAtLeast(0.0)
        val remaining = switchBudgetWatts - totalPse
        val util = (totalPse / switchBudgetWatts) * 100.0

        PoeBudgetResult(
            switchBudgetWatts = switchBudgetWatts,
            totalPseDrawWatts = totalPse,
            totalPdDeliveredWatts = totalPd,
            cableDissipationWatts = cableLoss,
            remainingBudgetWatts = remaining,
            utilizationPercent = util,
            withinBudget = remaining >= 0.0,
            breakdown = breakdown,
            explanation = "Switch PSE sources ${"%.1f".format(totalPse)} W (budget ${"%.0f".format(switchBudgetWatts)} W, ${"%.1f".format(util)}% used). Endpoints receive ${"%.1f".format(totalPd)} W PD power after ${"%.1f".format(cableLoss)} W Cat6 cable dissipation."
        )
    }

    fun extractPoeLoadsFromTopology(engine: SimulationEngine): List<PoeDeviceLoad> {
        val aps = engine.topology.devices.values.count { it is AccessPointDevice }
        val pcs = engine.topology.devices.values.count { it is PcDevice && it !is com.mobiletracer.engine.device.ServerDevice }
        return buildList {
            if (aps > 0) add(PoeDeviceLoad("Cisco Aironet APs (from topology)", IeeePoeStandard.AT_802_3AT, aps))
            if (pcs > 0) add(PoeDeviceLoad("Workstation / IP Phone Endpoints", IeeePoeStandard.AF_802_3AF, pcs))
            if (isEmpty()) add(PoeDeviceLoad("Wi-Fi 6 Access Points", IeeePoeStandard.AT_802_3AT, 8))
        }
    }

    // -------------------------------------------------------------------------
    // 3. Capacity, Availability, Live Topology SPOF & Rack/Power Planners
    // -------------------------------------------------------------------------

    fun calculateSwitchPortCapacity(
        requiredPorts: Int,
        portsPerSwitch: Int = 48,
        sparePercent: Double = 20.0
    ): Result<SwitchCapacityResult> = runCatching {
        require(requiredPorts > 0 && portsPerSwitch > 0) { "Required ports and ports per switch must be > 0." }
        require(sparePercent in 0.0..100.0) { "Spare percentage must be 0..100%." }
        val totalNeeded = ceil(requiredPorts * (1.0 + sparePercent / 100.0)).toInt()
        val switches = ceil(totalNeeded.toDouble() / portsPerSwitch.toDouble()).toInt()
        val deployed = switches * portsPerSwitch
        val util = (requiredPorts.toDouble() / deployed.toDouble()) * 100.0
        SwitchCapacityResult(
            totalRequiredPorts = requiredPorts,
            usablePortsPerSwitch = portsPerSwitch,
            sparePercent = sparePercent,
            totalPortsWithSpare = totalNeeded,
            switchesRequired = switches,
            totalDeployedPorts = deployed,
            utilizationPercent = util,
            explanation = "$requiredPorts endpoints + ${"%.0f".format(sparePercent)}% growth = $totalNeeded ports → $switches × ${portsPerSwitch}-port Catalyst switch(es) ($deployed total ports, ${"%.1f".format(util)}% Day-1 utilization)."
        )
    }

    fun calculateUplinkOversubscription(
        accessSwitchCount: Int = 1,
        accessPortsPerSwitch: Int = 48,
        accessPortSpeedMbps: Double = 1000.0,
        uplinkCountPerSwitch: Int = 2,
        uplinkSpeedGbps: Double = 10.0
    ): Result<UplinkOversubscriptionResult> = runCatching {
        require(accessSwitchCount > 0 && accessPortsPerSwitch > 0 && uplinkCountPerSwitch > 0) { "Counts must be > 0." }
        require(accessPortSpeedMbps > 0.0 && uplinkSpeedGbps > 0.0) { "Speeds must be > 0." }
        val totalAccessGbps = (accessSwitchCount * accessPortsPerSwitch * accessPortSpeedMbps) / 1000.0
        val totalUplinkGbps = accessSwitchCount * uplinkCountPerSwitch * uplinkSpeedGbps
        val ratio = totalAccessGbps / totalUplinkGbps
        val assessment = when {
            ratio <= 4.0 -> "EXCELLENT (Distribution/Core Cisco target <= 4:1)"
            ratio <= 20.0 -> "GOOD (Cisco Enterprise Campus Access target <= 20:1)"
            else -> "CONGESTION RISK (> 20:1 oversubscription — add LACP uplink member or upgrade to 10G/25G SFP)"
        }
        UplinkOversubscriptionResult(
            accessSwitchCount = accessSwitchCount,
            accessPortsPerSwitch = accessPortsPerSwitch,
            accessPortSpeedMbps = accessPortSpeedMbps,
            totalAccessAggregateGbps = totalAccessGbps,
            uplinkCountPerSwitch = uplinkCountPerSwitch,
            uplinkSpeedGbps = uplinkSpeedGbps,
            totalUplinkCapacityGbps = totalUplinkGbps,
            oversubscriptionRatio = ratio,
            ratioLabel = "${"%.2f".format(ratio)} : 1",
            assessment = assessment
        )
    }

    fun calculateAvailability(availabilityPercent: Double): Result<AvailabilityResult> = runCatching {
        require(availabilityPercent in 50.0..99.99999) { "Availability must be between 50% and 99.99999%." }
        val unavail = (100.0 - availabilityPercent) / 100.0
        val secYear = 365.25 * 86400.0 * unavail
        val secMonth = (365.25 / 12.0) * 86400.0 * unavail
        val secDay = 86400.0 * unavail
        val tier = when {
            availabilityPercent >= 99.999 -> "Five Nines (Carrier / Mission-Critical Redundant Core)"
            availabilityPercent >= 99.99 -> "Four Nines (Enterprise HA Dual-Core + HSRP + Dual WAN)"
            availabilityPercent >= 99.9 -> "Three Nines (Standard Enterprise Campus)"
            else -> "Basic Single-Homed Infrastructure"
        }
        AvailabilityResult(
            availabilityPercent = availabilityPercent,
            downtimePerDay = formatDowntime(secDay),
            downtimePerMonth = formatDowntime(secMonth),
            downtimePerYear = formatDowntime(secYear),
            downtimeSecondsPerYear = secYear,
            tierDescription = tier
        )
    }

    /**
     * Inspects the LIVE [SimulationEngine] topology graph using articulation-point & bridge analysis
     * to identify real Single Points of Failure (SPOFs), single-homed links, and missing FHRP redundancy.
     */
    fun analyzeTopologyResilience(engine: SimulationEngine): TopologyResilienceReport = engine.withEngineLock {
        val devs = engine.topology.devices.values.toList()
        val links = engine.topology.links.values.filter { it.isUp }
        val adj = mutableMapOf<DeviceId, MutableList<DeviceId>>()
        devs.forEach { adj[it.id] = mutableListOf() }
        for (l in links) {
            adj[l.endpointADeviceId]?.add(l.endpointBDeviceId)
            adj[l.endpointBDeviceId]?.add(l.endpointADeviceId)
        }

        val spofs = mutableListOf<String>()
        val infraIds = devs.filter { it is CiscoIosDevice }.map { it.id }

        fun connectedComponents(excluded: DeviceId? = null, excludedLinkId: String? = null): Int {
            val visited = mutableSetOf<DeviceId>()
            var comps = 0
            val nodes = devs.map { it.id }.filter { it != excluded && (adj[it]?.isNotEmpty() == true) }
            for (start in nodes) {
                if (start in visited) continue
                comps++
                val q = ArrayDeque<DeviceId>()
                q.add(start)
                visited.add(start)
                while (q.isNotEmpty()) {
                    val u = q.removeFirst()
                    for (l in links) {
                        if (l.id.value == excludedLinkId) continue
                        val v = when {
                            l.endpointADeviceId == u -> l.endpointBDeviceId
                            l.endpointBDeviceId == u -> l.endpointADeviceId
                            else -> null
                        } ?: continue
                        if (v != excluded && v !in visited) {
                            visited.add(v)
                            q.add(v)
                        }
                    }
                }
            }
            return comps
        }

        val baseComps = connectedComponents()
        for (id in infraIds) {
            val dev = engine.topology.getDevice(id) ?: continue
            if ((adj[id]?.distinct()?.size ?: 0) >= 2 && connectedComponents(excluded = id) > baseComps) {
                spofs.add("${dev.hostname} (${dev.id.value}): removing this device partitions the active network!")
            }
        }

        val bridges = mutableListOf<String>()
        for (l in links) {
            val devA = engine.topology.getDevice(l.endpointADeviceId) ?: continue
            val devB = engine.topology.getDevice(l.endpointBDeviceId) ?: continue
            if (devA is CiscoIosDevice && devB is CiscoIosDevice) {
                if (connectedComponents(excludedLinkId = l.id.value) > baseComps) {
                    bridges.add("${devA.hostname}:${l.endpointAInterface.shortName} ↔ ${devB.hostname}:${l.endpointBInterface.shortName} (single inter-device link — consider LACP EtherChannel or redundant path)")
                }
            }
        }

        val fhrpNotes = mutableListOf<String>()
        val hsrpActiveCount = devs.filterIsInstance<RouterDevice>().sumOf { it.fhrpEngine.hsrpGroups.size }
        if (hsrpActiveCount == 0 && devs.count { it is RouterDevice || it is MultilayerSwitchDevice } >= 1) {
            fhrpNotes.add("No HSRP/VRRP First-Hop Redundancy configured — default gateway failure will isolate end hosts.")
        } else if (hsrpActiveCount > 0) {
            fhrpNotes.add("Active HSRP gateway redundancy detected ($hsrpActiveCount group(s)).")
        }

        val penalty = (spofs.size * 22) + (bridges.size * 12) + (if (hsrpActiveCount == 0) 15 else 0)
        val score = (100 - penalty).coerceIn(10, 100)

        TopologyResilienceReport(
            deviceCount = devs.size,
            linkCount = links.size,
            singlePointsOfFailure = spofs,
            singleLinkBridges = bridges,
            gatewayRedundancyNotes = fhrpNotes,
            resilienceScorePercent = score,
            summary = if (spofs.isEmpty() && bridges.isEmpty()) {
                "Resilience Score: $score% — No inter-infrastructure single points of failure detected."
            } else {
                "Resilience Score: $score% — Found ${spofs.size} SPOF device(s) and ${bridges.size} single-link bridge(s)."
            }
        )
    }

    fun calculateRackAndPower(
        rackCapacityU: Int = 42,
        equipmentList: List<Triple<String, Int, Double>>, // (Name, U height, Watts)
        circuitLimitWatts: Double = 3000.0,
        powerFactor: Double = 0.90
    ): Result<RackPowerPlanResult> = runCatching {
        require(rackCapacityU in 6..52) { "Rack height should be 6U–52U." }
        require(circuitLimitWatts > 0.0) { "Circuit power limit must be > 0 W." }
        require(powerFactor in 0.5..1.0) { "Power factor must be 0.5–1.0." }

        val usedU = equipmentList.sumOf { it.second.coerceAtLeast(0) }
        val totalW = equipmentList.sumOf { it.third.coerceAtLeast(0.0) }
        val va = totalW / powerFactor
        val btu = totalW * 3.41214
        val amps230 = va / 230.0
        val amps120 = va / 120.0
        val util = (totalW / circuitLimitWatts) * 100.0

        RackPowerPlanResult(
            rackCapacityU = rackCapacityU,
            usedU = usedU,
            freeU = (rackCapacityU - usedU),
            totalWatts = totalW,
            estimatedVa = va,
            btuPerHour = btu,
            ampsAt230V = amps230,
            ampsAt120V = amps120,
            circuitLimitWatts = circuitLimitWatts,
            powerUtilizationPercent = util,
            assumptions = "Assumes PF=${"%.2f".format(powerFactor)}, 1 W = 3.412 BTU/hr cooling load, continuous steady-state draw (add 20% NEC/UPS headroom; dual A+B PDUs keep each feed <= 40% for N+1 failover)."
        )
    }

    private fun formatDowntime(seconds: Double): String {
        if (seconds < 1.0) return "${"%.0f".format(seconds * 1000.0)} ms"
        val totalSec = seconds.toLong()
        val days = totalSec / 86400
        val hrs = (totalSec % 86400) / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return buildString {
            if (days > 0) append("${days}d ")
            if (hrs > 0 || days > 0) append("${hrs}h ")
            if (mins > 0 || hrs > 0 || days > 0) append("${mins}m ")
            append("${secs}s")
        }.trim()
    }
}
