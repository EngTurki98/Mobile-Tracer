package com.mobiletracer.engine.model

import kotlinx.serialization.Serializable

/**
 * Immutable 32-bit IPv4 address backed by an unsigned 32-bit value stored in the lower 32 bits of [rawValue].
 */
@Serializable
@JvmInline
value class Ipv4Address(val rawValue: Long) : Comparable<Ipv4Address> {

    init {
        require((rawValue and MASK_32_BIT.inv()) == 0L) {
            "IPv4 address must fit in 32 bits, got 0x${rawValue.toString(16)}"
        }
    }

    val octet1: Int get() = ((rawValue ushr 24) and 0xFFL).toInt()
    val octet2: Int get() = ((rawValue ushr 16) and 0xFFL).toInt()
    val octet3: Int get() = ((rawValue ushr 8) and 0xFFL).toInt()
    val octet4: Int get() = (rawValue and 0xFFL).toInt()

    val isUnspecified: Boolean get() = rawValue == 0L
    val isLimitedBroadcast: Boolean get() = rawValue == MASK_32_BIT
    val isLoopback: Boolean get() = octet1 == 127
    val isMulticast: Boolean get() = octet1 in 224..239

    fun toDottedDecimal(): String = "$octet1.$octet2.$octet3.$octet4"

    fun toBytes(): ByteArray = byteArrayOf(
        octet1.toByte(),
        octet2.toByte(),
        octet3.toByte(),
        octet4.toByte()
    )

    fun networkAddress(mask: SubnetMask): Ipv4Address =
        Ipv4Address(rawValue and mask.rawValue)

    fun broadcastAddress(mask: SubnetMask): Ipv4Address =
        Ipv4Address((rawValue and mask.rawValue) or mask.wildcardValue)

    fun isSameSubnet(other: Ipv4Address, mask: SubnetMask): Boolean =
        (rawValue and mask.rawValue) == (other.rawValue and mask.rawValue)

    override fun compareTo(other: Ipv4Address): Int = rawValue.compareTo(other.rawValue)

    override fun toString(): String = toDottedDecimal()

    companion object {
        internal const val MASK_32_BIT = 0xFFFF_FFFFL

        val UNSPECIFIED: Ipv4Address = Ipv4Address(0L)
        val LIMITED_BROADCAST: Ipv4Address = Ipv4Address(MASK_32_BIT)
        val LOOPBACK: Ipv4Address = Ipv4Address(0x7F00_0001L)

        fun parse(input: String): Ipv4Address {
            val parts = input.trim().split('.')
            require(parts.size == 4) { "Invalid IPv4 address: '$input'" }
            var value = 0L
            for (part in parts) {
                require(part.isNotEmpty() && part.all { it.isDigit() }) {
                    "Invalid IPv4 octet '$part' in '$input'"
                }
                val octet = part.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid IPv4 octet '$part' in '$input'")
                require(octet in 0..255) { "IPv4 octet out of range (0..255): $octet in '$input'" }
                value = (value shl 8) or octet.toLong()
            }
            return Ipv4Address(value)
        }

        fun parseOrNull(input: String): Ipv4Address? = runCatching { parse(input) }.getOrNull()

        fun fromOctets(o1: Int, o2: Int, o3: Int, o4: Int): Ipv4Address {
            require(o1 in 0..255 && o2 in 0..255 && o3 in 0..255 && o4 in 0..255) {
                "Octets must be in 0..255"
            }
            val value = (o1.toLong() shl 24) or
                (o2.toLong() shl 16) or
                (o3.toLong() shl 8) or
                o4.toLong()
            return Ipv4Address(value)
        }
    }
}

/**
 * Validated contiguous IPv4 subnet mask (prefix length 0..32).
 */
@Serializable
@JvmInline
value class SubnetMask(val rawValue: Long) {

    init {
        require((rawValue and Ipv4Address.MASK_32_BIT.inv()) == 0L) {
            "Subnet mask must fit in 32 bits"
        }
        require(isContiguous(rawValue)) {
            "Subnet mask must be contiguous 1-bits followed by 0-bits: ${Ipv4Address(rawValue)}"
        }
    }

    val prefixLength: Int
        get() = java.lang.Long.bitCount(rawValue)

    val wildcardValue: Long
        get() = rawValue.inv() and Ipv4Address.MASK_32_BIT

    val wildcardMask: Ipv4Address
        get() = Ipv4Address(wildcardValue)

    val usableHostCount: Long
        get() = when (prefixLength) {
            32 -> 1L
            31 -> 2L
            else -> (1L shl (32 - prefixLength)) - 2L
        }

    fun toDottedDecimal(): String = Ipv4Address(rawValue).toDottedDecimal()

    override fun toString(): String = toDottedDecimal()

    companion object {
        fun fromPrefixLength(prefixLength: Int): SubnetMask {
            require(prefixLength in 0..32) { "Prefix length must be in 0..32, got $prefixLength" }
            val mask = if (prefixLength == 0) {
                0L
            } else {
                (Ipv4Address.MASK_32_BIT shl (32 - prefixLength)) and Ipv4Address.MASK_32_BIT
            }
            return SubnetMask(mask)
        }

        fun parse(input: String): SubnetMask {
            val trimmed = input.trim()
            if (trimmed.startsWith("/")) {
                val len = trimmed.substring(1).toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid prefix length: '$input'")
                return fromPrefixLength(len)
            }
            return SubnetMask(Ipv4Address.parse(trimmed).rawValue)
        }

        fun parseOrNull(input: String): SubnetMask? = runCatching { parse(input) }.getOrNull()

        private fun isContiguous(value: Long): Boolean {
            if (value == 0L) return true
            val inverted = value.inv() and Ipv4Address.MASK_32_BIT
            return (inverted and (inverted + 1L)) == 0L
        }
    }
}

/**
 * IPv4 address bound to a [SubnetMask] on a host or router interface (e.g. `192.168.1.10/24`).
 */
@Serializable
data class Ipv4InterfaceAddress(
    val address: Ipv4Address,
    val mask: SubnetMask
) {
    val prefixLength: Int get() = mask.prefixLength
    val networkAddress: Ipv4Address get() = address.networkAddress(mask)
    val broadcastAddress: Ipv4Address get() = address.broadcastAddress(mask)

    fun contains(target: Ipv4Address): Boolean = address.isSameSubnet(target, mask)

    fun isSubnetBroadcast(target: Ipv4Address): Boolean =
        prefixLength <= 30 && target == broadcastAddress

    fun toCidrString(): String = "${address.toDottedDecimal()}/$prefixLength"

    override fun toString(): String = toCidrString()

    companion object {
        fun parseCidr(cidr: String): Ipv4InterfaceAddress {
            val parts = cidr.trim().split('/')
            require(parts.size == 2) { "Expected CIDR notation a.b.c.d/len, got '$cidr'" }
            val ip = Ipv4Address.parse(parts[0])
            val len = parts[1].toIntOrNull()
                ?: throw IllegalArgumentException("Invalid prefix length in '$cidr'")
            return Ipv4InterfaceAddress(ip, SubnetMask.fromPrefixLength(len))
        }
    }
}
