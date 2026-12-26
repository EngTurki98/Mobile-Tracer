package com.mobiletracer.engine.model

import kotlinx.serialization.Serializable

/**
 * Immutable 128-bit IPv6 address stored as two 64-bit unsigned segments ([highBits], [lowBits]).
 */
@Serializable
data class Ipv6Address(
    val highBits: Long,
    val lowBits: Long
) : Comparable<Ipv6Address> {

    val isLinkLocal: Boolean
        get() = (highBits ushr 54) == 0x3FAL // fe80::/10

    val isMulticast: Boolean
        get() = ((highBits ushr 56) and 0xFFL) == 0xFFL

    val isUnspecified: Boolean
        get() = highBits == 0L && lowBits == 0L

    fun toHextets(): IntArray = intArrayOf(
        ((highBits ushr 48) and 0xFFFFL).toInt(),
        ((highBits ushr 32) and 0xFFFFL).toInt(),
        ((highBits ushr 16) and 0xFFFFL).toInt(),
        (highBits and 0xFFFFL).toInt(),
        ((lowBits ushr 48) and 0xFFFFL).toInt(),
        ((lowBits ushr 32) and 0xFFFFL).toInt(),
        ((lowBits ushr 16) and 0xFFFFL).toInt(),
        (lowBits and 0xFFFFL).toInt()
    )

    /**
     * RFC 5952 canonical compressed IPv6 text notation (e.g. `2001:db8:1::1`).
     */
    fun toCompressedString(): String {
        val h = toHextets()
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0
        for (i in 0 until 8) {
            if (h[i] == 0) {
                if (curStart == -1) curStart = i
                curLen++
                if (curLen > bestLen) {
                    bestStart = curStart
                    bestLen = curLen
                }
            } else {
                curStart = -1
                curLen = 0
            }
        }
        if (bestLen < 2) {
            return h.joinToString(":") { it.toString(16) }
        }
        val sb = StringBuilder()
        var i = 0
        while (i < 8) {
            if (i == bestStart) {
                sb.append("::")
                i += bestLen
            } else {
                if (sb.isNotEmpty() && !sb.endsWith(":")) sb.append(':')
                sb.append(h[i].toString(16))
                i++
            }
        }
        return sb.toString()
    }

    fun matchesPrefix(network: Ipv6Address, prefixLength: Int): Boolean {
        require(prefixLength in 0..128)
        if (prefixLength == 0) return true
        return if (prefixLength <= 64) {
            val shift = 64 - prefixLength
            val mask = if (prefixLength == 64) -1L else (-1L shl shift)
            (highBits and mask) == (network.highBits and mask)
        } else {
            val lowPrefix = prefixLength - 64
            val shift = 64 - lowPrefix
            val lowMask = if (lowPrefix == 64) -1L else (-1L shl shift)
            highBits == network.highBits && (lowBits and lowMask) == (network.lowBits and lowMask)
        }
    }

    fun networkPrefix(prefixLength: Int): Ipv6Address {
        require(prefixLength in 0..128)
        return when {
            prefixLength == 0 -> UNSPECIFIED
            prefixLength <= 64 -> {
                val mask = if (prefixLength == 64) -1L else (-1L shl (64 - prefixLength))
                Ipv6Address(highBits and mask, 0L)
            }
            else -> {
                val lowPrefix = prefixLength - 64
                val lowMask = if (lowPrefix == 64) -1L else (-1L shl (64 - lowPrefix))
                Ipv6Address(highBits, lowBits and lowMask)
            }
        }
    }

    override fun compareTo(other: Ipv6Address): Int {
        val hi = java.lang.Long.compareUnsigned(highBits, other.highBits)
        return if (hi != 0) hi else java.lang.Long.compareUnsigned(lowBits, other.lowBits)
    }

    override fun toString(): String = toCompressedString()

    companion object {
        val UNSPECIFIED: Ipv6Address = Ipv6Address(0L, 0L)
        val LOOPBACK: Ipv6Address = Ipv6Address(0L, 1L)

        fun parse(input: String): Ipv6Address {
            val s = input.trim().lowercase()
            require(s.isNotEmpty()) { "Empty IPv6 address" }
            val doubleColonParts = s.split("::")
            require(doubleColonParts.size <= 2) { "Multiple '::' in IPv6 address: '$input'" }

            val hextets = IntArray(8)
            if (doubleColonParts.size == 1) {
                val parts = s.split(':')
                require(parts.size == 8) { "Expected 8 hextets in '$input'" }
                for (i in 0 until 8) {
                    hextets[i] = parseHextet(parts[i], input)
                }
            } else {
                val left = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
                val right = if (doubleColonParts[1].isEmpty()) emptyList() else doubleColonParts[1].split(':')
                require(left.size + right.size <= 8) { "Too many hextets in '$input'" }
                for (i in left.indices) hextets[i] = parseHextet(left[i], input)
                val rightStart = 8 - right.size
                for (i in right.indices) hextets[rightStart + i] = parseHextet(right[i], input)
            }

            var hi = 0L
            for (i in 0 until 4) hi = (hi shl 16) or (hextets[i].toLong() and 0xFFFFL)
            var lo = 0L
            for (i in 4 until 8) lo = (lo shl 16) or (hextets[i].toLong() and 0xFFFFL)
            return Ipv6Address(hi, lo)
        }

        fun parseOrNull(input: String): Ipv6Address? = runCatching { parse(input) }.getOrNull()

        /**
         * Derives RFC 4291 EUI-64 link-local `fe80::...` address from a 48-bit [MacAddress].
         */
        fun eui64LinkLocal(mac: MacAddress): Ipv6Address {
            val b = mac.toBytes()
            val flipped0 = (b[0].toInt() xor 0x02) and 0xFF
            val iid = (flipped0.toLong() shl 56) or
                ((b[1].toLong() and 0xFFL) shl 48) or
                ((b[2].toLong() and 0xFFL) shl 40) or
                (0xFFL shl 32) or
                (0xFEL shl 24) or
                ((b[3].toLong() and 0xFFL) shl 16) or
                ((b[4].toLong() and 0xFFL) shl 8) or
                (b[5].toLong() and 0xFFL)
            return Ipv6Address(0xFE80_0000_0000_0000u.toLong(), iid)
        }

        private fun parseHextet(part: String, full: String): Int {
            require(part.length in 1..4) { "Invalid hextet '$part' in '$full'" }
            return part.toIntOrNull(16) ?: throw IllegalArgumentException("Invalid hex '$part' in '$full'")
        }
    }
}

@Serializable
data class Ipv6Prefix(
    val address: Ipv6Address,
    val prefixLength: Int
) {
    init {
        require(prefixLength in 0..128) { "IPv6 prefix length must be 0..128, got $prefixLength" }
    }

    val network: Ipv6Address get() = address.networkPrefix(prefixLength)

    fun contains(target: Ipv6Address): Boolean = target.matchesPrefix(network, prefixLength)

    override fun toString(): String = "${address.toCompressedString()}/$prefixLength"

    companion object {
        fun parse(cidr: String): Ipv6Prefix {
            val parts = cidr.trim().split('/')
            require(parts.size == 2) { "Expected IPv6 prefix a::b/len, got '$cidr'" }
            return Ipv6Prefix(Ipv6Address.parse(parts[0]), parts[1].toInt())
        }

        fun parseOrNull(cidr: String): Ipv6Prefix? = runCatching { parse(cidr) }.getOrNull()
    }
}
