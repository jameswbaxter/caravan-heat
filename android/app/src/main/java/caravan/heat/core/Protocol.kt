package caravan.heat.core

data class HeaterStatus(val on: Boolean, val step: Int, val mode: Int, val level: Int, val volts: Double, val fault: Int)

data class Reading(val temp: Double, val humidity: Double, val battery: Int)

data class Command(val cmd: Int, val data: Int)

/** Legacy generation 1: plain AA55 requests and 20-byte AA66 replies. See docs/specifications/airheater-ble-protocol.md. */
object Protocol {
    const val STATUS = 1
    const val MODE = 2
    const val POWER = 3
    const val LEVEL = 4
    const val STEP_HEATING = 3

    fun frame(c: Command, passkey: Int): ByteArray {
        val b = intArrayOf(0xAA, 0x55, passkey / 100, passkey % 100, c.cmd, c.data and 0xFF, (c.data shr 8) and 0xFF, 0)
        b[7] = (2..6).sumOf { b[it] } and 0xFF
        return ByteArray(8) { b[it].toByte() }
    }

    /** The reply to command [cmd], or null if this isn't one. The checksum leaves out the echoed command at byte 2. */
    fun status(d: ByteArray, cmd: Int = STATUS): HeaterStatus? {
        fun u(i: Int) = d[i].toInt() and 0xFF
        if (d.size != 20 || u(0) != 0xAA || u(1) != 0x66 || u(2) != cmd) return null
        if (u(19) != (3..18).sumOf { u(it) } and 0xFF) return null
        return HeaterStatus(u(3) != 0, u(5), u(8), u(9), (u(12) * 256 + u(11)) / 10.0, u(17))
    }

    const val GOVEE_COMPANY = 0xEC88

    fun govee(d: ByteArray): Reading? {
        if (d.size < 5) return null
        fun u(i: Int) = d[i].toInt() and 0xFF
        val raw = (u(1) shl 16) or (u(2) shl 8) or u(3)
        val v = raw and 0x7FFFFF
        val temp = (v / 1000) / 10.0 * if (raw and 0x800000 != 0) -1 else 1
        if (temp !in -30.0..70.0) return null
        return Reading(temp, (v % 1000) / 10.0, u(4))
    }
}
