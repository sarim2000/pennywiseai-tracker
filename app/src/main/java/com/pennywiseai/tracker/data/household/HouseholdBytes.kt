package com.pennywiseai.tracker.data.household

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/*
 * The one byte encoding everything hashed, signed or put on the wire uses
 * (docs/household-protocol.md, "Canonical bytes"): unsigned big-endian ints,
 * length-prefixed bytes and UTF-8 strings, and a purpose tag up front.
 */

internal const val PROTOCOL_VERSION = 1

/** Thrown for anything a peer sent that the protocol says to reject. */
class HouseholdRejectedException(message: String) : Exception(message)

internal fun reject(reason: String): Nothing = throw HouseholdRejectedException(reason)

internal class CanonicalWriter {
    private val out = ByteArrayOutputStream()

    fun u8(v: Int) = apply { out.write(v and 0xff) }
    fun u32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
    fun u64(v: Long) = apply {
        require(v >= 0) { "unsigned wire value exceeds the supported Long range" }
        out.write(ByteBuffer.allocate(8).putLong(v).array())
    }
    fun bool(v: Boolean) = u8(if (v) 1 else 0)
    fun bytes(b: ByteArray) = apply { u32(b.size).raw(b) }
    fun str(s: String?) = bytes((s ?: "").toByteArray(Charsets.UTF_8))
    fun tag(name: String) = str("pennywise-household/v1/$name")
    fun raw(b: ByteArray) = apply { out.write(b) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

internal inline fun canonical(build: CanonicalWriter.() -> Unit): ByteArray = CanonicalWriter().apply(build).toByteArray()

/** Reads what [CanonicalWriter] wrote; any malformed length rejects the input. */
internal class CanonicalReader(bytes: ByteArray) {
    private val buf = ByteBuffer.wrap(bytes)

    private fun need(n: Int) { if (n < 0 || buf.remaining() < n) reject("truncated") }
    fun u8(): Int { need(1); return buf.get().toInt() and 0xff }
    fun u32(): Int { need(4); return buf.int.also { if (it < 0) reject("length too large") } }
    fun u64(): Long { need(8); return buf.long.also { if (it < 0) reject("value too large") } }
    fun bool(): Boolean = when (u8()) { 0 -> false; 1 -> true; else -> reject("bad boolean") }
    fun bytes(): ByteArray { val n = u32(); need(n); return ByteArray(n).also { buf.get(it) } }
    fun str(): String {
        val data = bytes()
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
        } catch (_: CharacterCodingException) {
            reject("malformed UTF-8")
        }
    }
    fun tag(name: String) { if (str() != "pennywise-household/v1/$name") reject("wrong tag") }
    fun end() { if (buf.hasRemaining()) reject("trailing bytes") }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** Uids are ordered by their UTF-8 bytes, unsigned. */
internal val UidOrder: Comparator<String> = Comparator { a, b ->
    val x = a.toByteArray(Charsets.UTF_8)
    val y = b.toByteArray(Charsets.UTF_8)
    for (i in 0 until minOf(x.size, y.size)) {
        val c = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
        if (c != 0) return@Comparator c
    }
    x.size - y.size
}
