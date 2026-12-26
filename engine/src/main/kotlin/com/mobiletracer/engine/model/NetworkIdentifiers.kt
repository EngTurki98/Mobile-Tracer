package com.mobiletracer.engine.model

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class DeviceId(val value: String) {
    init {
        require(value.isNotBlank()) { "DeviceId must not be blank" }
    }

    override fun toString(): String = value
}

@Serializable
@JvmInline
value class LinkId(val value: String) {
    init {
        require(value.isNotBlank()) { "LinkId must not be blank" }
    }

    override fun toString(): String = value
}

/**
 * IEEE 802.1Q VLAN identifier (valid range 1..4094).
 */
@Serializable
@JvmInline
value class VlanId(val value: Int) : Comparable<VlanId> {
    init {
        require(value in 1..4094) { "VLAN ID must be in 1..4094, got $value" }
    }

    override fun compareTo(other: VlanId): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    companion object {
        val DEFAULT: VlanId = VlanId(1)
    }
}

/**
 * Canonical Cisco-style interface type prefix and short abbreviation.
 */
@Serializable
enum class InterfaceType(val canonicalPrefix: String, val shortPrefix: String, val defaultSpeedMbps: Int) {
    ETHERNET("Ethernet", "Eth", 10),
    FAST_ETHERNET("FastEthernet", "Fa", 100),
    GIGABIT_ETHERNET("GigabitEthernet", "Gi", 1000),
    TEN_GIGABIT_ETHERNET("TenGigabitEthernet", "Te", 10000),
    SERIAL("Serial", "Se", 2),
    LOOPBACK("Loopback", "Lo", 1000),
    TUNNEL("Tunnel", "Tu", 1000),
    VLAN("Vlan", "Vl", 1000),
    PORT_CHANNEL("Port-channel", "Po", 1000),
    CONSOLE("Console", "Con", 0);

    companion object {
        fun matchPrefix(rawPrefix: String): InterfaceType? {
            val lower = rawPrefix.trim().lowercase()
            if (lower.isEmpty()) return null
            return when {
                "fastethernet".startsWith(lower) && lower.startsWith("f") -> FAST_ETHERNET
                "gigabitethernet".startsWith(lower) && lower.startsWith("g") -> GIGABIT_ETHERNET
                "tunnel".startsWith(lower) && lower.startsWith("tu") -> TUNNEL
                "tengigabitethernet".startsWith(lower) && lower.startsWith("t") -> TEN_GIGABIT_ETHERNET
                "ethernet".startsWith(lower) && lower.startsWith("e") -> ETHERNET
                "serial".startsWith(lower) && lower.startsWith("s") -> SERIAL
                "loopback".startsWith(lower) && lower.startsWith("l") -> LOOPBACK
                "vlan".startsWith(lower) && lower.startsWith("v") -> VLAN
                "port-channel".startsWith(lower) && lower.startsWith("p") -> PORT_CHANNEL
                "console".startsWith(lower) && lower.startsWith("c") -> CONSOLE
                else -> null
            }
        }
    }
}

/**
 * Canonical Cisco interface name (e.g. `FastEthernet0/1` / `Fa0/1`, `GigabitEthernet0/0` / `Gi0/0`).
 */
@Serializable
data class InterfaceName(
    val type: InterfaceType,
    val slotPort: String
) : Comparable<InterfaceName> {

    init {
        require(slotPort.isNotBlank()) { "Interface slot/port number must not be blank" }
    }

    val canonical: String get() = "${type.canonicalPrefix}$slotPort"
    val shortName: String get() = "${type.shortPrefix}$slotPort"

    override fun compareTo(other: InterfaceName): Int {
        val typeCmp = type.ordinal.compareTo(other.type.ordinal)
        if (typeCmp != 0) return typeCmp
        val aNums = slotPort.split('/', '.').mapNotNull { it.toIntOrNull() }
        val bNums = other.slotPort.split('/', '.').mapNotNull { it.toIntOrNull() }
        val len = minOf(aNums.size, bNums.size)
        for (i in 0 until len) {
            val cmp = aNums[i].compareTo(bNums[i])
            if (cmp != 0) return cmp
        }
        return slotPort.compareTo(other.slotPort)
    }

    override fun toString(): String = canonical

    companion object {
        private val NAME_REGEX = Regex("^([A-Za-z-]+)\\s*([0-9]+(?:/[0-9]+)*(?:\\.[0-9]+)?)$")

        fun parse(input: String): InterfaceName {
            val match = NAME_REGEX.matchEntire(input.trim())
                ?: throw IllegalArgumentException("Invalid Cisco interface name: '$input'")
            val prefix = match.groupValues[1]
            val slotPort = match.groupValues[2]
            val type = InterfaceType.matchPrefix(prefix)
                ?: throw IllegalArgumentException("Unknown interface type prefix '$prefix' in '$input'")
            return InterfaceName(type, slotPort)
        }

        fun parseOrNull(input: String): InterfaceName? = runCatching { parse(input) }.getOrNull()

        fun fastEthernet(slot: Int, port: Int): InterfaceName =
            InterfaceName(InterfaceType.FAST_ETHERNET, "$slot/$port")

        fun fastEthernet(port: Int): InterfaceName =
            InterfaceName(InterfaceType.FAST_ETHERNET, "$port")

        fun gigabitEthernet(slot: Int, port: Int): InterfaceName =
            InterfaceName(InterfaceType.GIGABIT_ETHERNET, "$slot/$port")

        fun serial(slot: Int, subslot: Int, port: Int): InterfaceName =
            InterfaceName(InterfaceType.SERIAL, "$slot/$subslot/$port")
    }
}

@Serializable
enum class DeviceType(val displayName: String, val modelNumber: String) {
    PC("PC", "Generic PC"),
    LAPTOP("Laptop", "Generic Laptop"),
    SERVER("Server", "Generic Server"),
    SWITCH_L2("L2 Switch", "Catalyst 2960-24TT"),
    SWITCH_L3("L3 Switch", "Catalyst 3650-24PS"),
    ROUTER("Router", "Cisco 2911 ISR"),
    FIREWALL("Firewall", "Cisco ASA 5506-X"),
    ACCESS_POINT("Access Point", "Aironet 2800i"),
    WLC("Wireless LAN Controller", "Cisco 3504 WLC"),
    CLOUD("Cloud / ISP", "WAN Cloud")
}
