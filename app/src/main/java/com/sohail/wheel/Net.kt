package com.sohail.wheel

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sends the wheel state to the PC over UDP.
 *
 * No shared WiFi router is needed: any network between phone and PC works —
 * USB tethering (cable), the phone's hotspot, or the same WiFi.
 * Until the PC answers, packets go to every broadcast address the phone has;
 * once the PC replies "ACK", packets go straight to the PC.
 */
class Net(private val ctx: Context) {

    companion object {
        const val PC_PORT = 5555
        const val PHONE_PORT = 5556
    }

    @Volatile var steer = 0f
    @Volatile var gas = 0f
    @Volatile var brake = 0f
    @Volatile var buttons = 0
    @Volatile var manualIp = ""

    @Volatile var pcAddr: InetAddress? = null
    @Volatile var lastAck = 0L

    /** Called (on a background thread) with the game's rumble: big, small motor 0..255. */
    @Volatile var onRumble: ((Int, Int) -> Unit)? = null

    @Volatile private var running = false
    @Volatile private var gen = 0
    private var sock: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private var broadcasts: List<InetAddress> = emptyList()
    private var lastScan = 0L

    val connected: Boolean get() = System.currentTimeMillis() - lastAck < 3000

    fun start() {
        if (running) return
        running = true
        gen++
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            lock = wm.createMulticastLock("wheel").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        val g = gen
        Thread({ run(g) }, "wheel-net").start()
    }

    fun stop() {
        running = false
        try { sock?.close() } catch (_: Exception) {}
        sock = null
        try { lock?.release() } catch (_: Exception) {}
        lock = null
    }

    private fun run(g: Int) {
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(PHONE_PORT))
            }
        } catch (e: Exception) {
            running = false
            return
        }
        sock = s
        Thread({ receive(s, g) }, "wheel-recv").start()

        val buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        var lastBroadcast = 0L
        while (running && gen == g) {
            val now = System.currentTimeMillis()
            buf.clear()
            buf.put('W'.code.toByte()); buf.put('H'.code.toByte())
            buf.put('L'.code.toByte()); buf.put('1'.code.toByte())
            buf.putFloat(steer)
            buf.putFloat(gas)
            buf.putFloat(brake)
            buf.putInt(buttons)
            val data = buf.array()

            try {
                val manual = manualIp.trim()
                if (manual.isNotEmpty()) {
                    val a = InetAddress.getByName(manual)
                    s.send(DatagramPacket(data, data.size, a, PC_PORT))
                    if (connected) pcAddr = a
                } else {
                    val pc = pcAddr
                    // Keep talking straight to the last known PC; a few lost
                    // replies must not drop the connection.
                    if (pc != null) {
                        try { s.send(DatagramPacket(data, data.size, pc, PC_PORT)) } catch (_: Exception) {}
                    }
                    if ((pc == null || now - lastAck > 2000) && now - lastBroadcast > 100) {
                        // PC not found (or silent for a while): also shout on every network.
                        lastBroadcast = now
                        for (b in broadcastAddrs(now)) {
                            try { s.send(DatagramPacket(data, data.size, b, PC_PORT)) } catch (_: Exception) {}
                        }
                    }
                }
            } catch (_: Exception) {
            }
            try { Thread.sleep(8) } catch (_: InterruptedException) {}
        }
        try { s.close() } catch (_: Exception) {}
    }

    private fun receive(s: DatagramSocket, g: Int) {
        val buf = ByteArray(64)
        val p = DatagramPacket(buf, buf.size)
        while (running && gen == g) {
            try {
                p.setData(buf, 0, buf.size)
                s.soTimeout = 500
                s.receive(p)
                val n = p.length
                if (n >= 3 && buf[0] == 'A'.code.toByte() && buf[1] == 'C'.code.toByte() && buf[2] == 'K'.code.toByte()) {
                    pcAddr = p.address
                    lastAck = System.currentTimeMillis()
                } else if (n >= 5 && buf[0] == 'R'.code.toByte() && buf[1] == 'U'.code.toByte() && buf[2] == 'M'.code.toByte()) {
                    onRumble?.invoke(buf[3].toInt() and 0xFF, buf[4].toInt() and 0xFF)
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (!running || gen != g) return
                try { Thread.sleep(50) } catch (_: InterruptedException) {}
            }
        }
    }

    private fun broadcastAddrs(now: Long): List<InetAddress> {
        if (now - lastScan < 2000 && broadcasts.isNotEmpty()) return broadcasts
        lastScan = now
        val out = ArrayList<InetAddress>()
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                try {
                    if (!ni.isUp || ni.isLoopback) continue
                } catch (_: Exception) { continue }
                for (ia in ni.interfaceAddresses) {
                    val b = ia.broadcast ?: continue
                    if (!out.contains(b)) out.add(b)
                }
            }
        } catch (_: Exception) {
        }
        try {
            val all = InetAddress.getByName("255.255.255.255")
            if (!out.contains(all)) out.add(all)
        } catch (_: Exception) {}
        broadcasts = out
        return out
    }
}
