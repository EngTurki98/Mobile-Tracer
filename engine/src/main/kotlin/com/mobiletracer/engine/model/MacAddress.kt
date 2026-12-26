package com.mobiletracer.engine.model

import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable 48-bit IEEE 802 MAC address.
 * Internally stored in the lower 48 bits of a [Long].
 */
@Serializable
@JvmInline
value class MacAddress(val rawValue: Long) : Comparable<MacAddress> {

    init {
        require((rawValue and MASK_48_BIT.inv()) == 0L) {
            "MAC address must fit in 48 bits, got 0x${rawValue.toString(16)}"
        }
    }

    val isBroadcast: Boolean
        get() = rawValue == BROADCAST.rawValue

    /**
     * IEEE 802 multicast bit is the least significant bit of the first octet (bit 40).
     */
    val isMulticast: Boolean
        get() = !isBroadcast && ((rawValue ushr 40) and 0x01L) != 0L

    val isUnicast: Boolean
        get() = !isBroadcast && !isMulticast

    val isZero: Boolean
        get() = rawValue == 0L

    fun toBytes(): ByteArray = ByteArray(6) { index ->
        ((rawValue ushr ((5 - index) * 8)) and 0xFFL).toByte()
    }

    /**
     * Cisco IOS dotted notation: `aabb.ccdd.eeff`.
     */
    fun toCiscoString(): String {
        val hex = rawValue.toString(16).padStart(12, '0')
        return "${hex.substring(0, 4)}.${hex.substring(4, 8)}.${hex.substring(8, 12)}"
    }

    /**
     * Standard IEEE colon-separated notation: `aa:bb:cc:dd:ee:ff`.
     */
    fun toColonString(): String {
        val hex = rawValue.toString(16).padStart(12, '0')
        return (0 until 12 step 2).joinToString(":") { hex.substring(it, it + 2) }
    }

    override fun compareTo(other: MacAddress): Int = rawValue.compareTo(other.rawValue)

    override fun toString(): String = toCiscoString()

    companion object {
        private const val MASK_48_BIT = 0xFFFF_FFFF_FFFFL

        val ZERO: MacAddress = MacAddress(0x0000_0000_0000L)
        val BROADCAST: MacAddress = MacAddress(0xFFFF_FFFF_FFFFL)
        val STP_MULTICAST: MacAddress = MacAddress(0x0180_C200_0000L)
        val PVST_MULTICAST: MacAddress = MacAddress(0x0100_0CCC_CCCDL)
        val CISCO_CONTROL_MULTICAST: MacAddress = MacAddress(0x0100_0CCC_CCCCL)
        val LACP_MULTICAST: MacAddress = MacAddress(0x0180_C200_0002L)
        val LLDP_MULTICAST: MacAddress = MacAddress(0x0180_C200_000EL)

        /**
         * Parses a MAC address in Cisco (`aabb.ccdd.eeff`), colon (`aa:bb:cc:dd:ee:ff`),
         * hyphen (`aa-bb-cc-dd-ee-ff`), or bare 12-hex-digit (`aabbccddeeff`) notation.
         */
        fun parse(input: String): MacAddress {
            val trimmed = input.trim().lowercase()
            val cleaned = when {
                trimmed.matches(Regex("^[0-9a-f]{4}\\.[0-9a-f]{4}\\.[0-9a-f]{4}$")) ->
                    trimmed.replace(".", "")
                trimmed.matches(Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")) ->
                    trimmed.replace(":", "")
                trimmed.matches(Regex("^([0-9a-f]{2}-){5}[0-9a-f]{2}$")) ->
                    trimmed.replace("-", "")
                trimmed.matches(Regex("^[0-9a-f]{12}$")) ->
                    trimmed
                else -> throw IllegalArgumentException("Invalid MAC address format: '$input'")
            }
            return MacAddress(cleaned.toLong(16))
        }

        fun parseOrNull(input: String): MacAddress? = runCatching { parse(input) }.getOrNull()

        fun fromBytes(bytes: ByteArray): MacAddress {
            require(bytes.size == 6) { "MAC address requires exactly 6 bytes, got ${bytes.size}" }
            var value = 0L
            for (b in bytes) {
                value = (value shl 8) or (b.toLong() and 0xFFL)
            }
            return MacAddress(value)
        }
    }
}

/**
 * Deterministic generator for unique locally administered / Cisco-style unicast MAC addresses.
 */
class MacAddressGenerator(
    private val oui: Long = 0x000C_29L,
    initialNic: Long = 0x0000_01L
) {
    private val counter = AtomicLong(initialNic)

    init {
        require((oui and 0xFF_FFFFL.inv()) == 0L) { "OUI must be 24 bits" }
        require(((oui ushr 16) and 0x01L) == 0L) { "OUI must have unicast bit (LSB of first octet = 0)" }
    }

    fun next(): MacAddress {
        val nic = counter.getAndIncrement() and 0xFF_FFFFL
        return MacAddress((oui shl 24) or nic)
    }
}
