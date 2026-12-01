package com.markdave.fpvsim

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/** Latest values from a second phone used as the controller. */
object RemoteInput {
    @Volatile var throttle = 0f
    @Volatile var pitchDeg = 0f
    @Volatile var rollDeg = 0f
    @Volatile var joyX = 0f
    @Volatile var joyY = 0f
    @Volatile var active = false
    @Volatile var hz = 0
}

/**
 * Simulator side of the phone controller. Broadcasts a beacon once a second so the controller phone can
 * find this phone, then receives ~60 control packets per second (UDP port 47801, local network only).
 */
class RemoteControllerLink(
    private val onReset: () -> Unit,
    private val onEvent: (String) -> Unit,
) {
    companion object {
        const val PORT = 47801
        const val MAGIC_PAD = 0x46504331   // "FPC1" controller -> sim
        const val MAGIC_SIM = 0x46505331   // "FPS1" sim -> controller (beacon)
        const val PAD_PACKET_SIZE = 26

        fun localIps(): List<String> {
            val out = ArrayList<String>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.inetAddresses) if (a is Inet4Address) a.hostAddress?.let { out.add(it) }
                }
            } catch (_: Exception) {}
            return out
        }

        fun broadcastAddresses(): List<InetAddress> {
            val out = ArrayList<InetAddress>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) ia.broadcast?.let { out.add(it) }
                }
            } catch (_: Exception) {}
            out.add(InetAddress.getByName("255.255.255.255"))
            return out
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: DatagramSocket? = null
    @Volatile private var padAddr: InetAddress? = null
    @Volatile private var lastPacketMs = 0L
    private var lastReset = -1

    fun start() {
        scope.launch {
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true; broadcast = true; soTimeout = 300
                    bind(InetSocketAddress(PORT))
                }
            } catch (e: Exception) {
                onEvent("Phone controller port busy: ${e.message}"); return@launch
            }
            launch { receiveLoop() }
            beaconLoop()
        }
    }

    fun stop() {
        scope.cancel()
        socket?.close(); socket = null
        RemoteInput.active = false
    }

    private suspend fun beaconLoop() {
        val beacon = ByteBuffer.allocate(5).putInt(MAGIC_SIM).put(4).array()
        while (scope.isActive) {
            val s = socket ?: break
            try {
                padAddr?.let { s.send(DatagramPacket(beacon, beacon.size, it, PORT)) }
                for (b in broadcastAddresses()) s.send(DatagramPacket(beacon, beacon.size, b, PORT))
            } catch (_: Exception) {}
            delay(1000)
            val now = System.currentTimeMillis()
            if (RemoteInput.active && now - lastPacketMs > 1000) {
                RemoteInput.active = false
                onEvent("Phone controller disconnected")
            }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(64)
        var packets = 0
        var windowStart = System.currentTimeMillis()
        while (scope.isActive) {
            val s = socket ?: break
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            if (p.length < PAD_PACKET_SIZE) continue
            val bb = ByteBuffer.wrap(buf, 0, p.length)
            if (bb.int != MAGIC_PAD || bb.get().toInt() != 3) continue
            RemoteInput.throttle = bb.float.coerceIn(-1f, 1f)   // negative = backward (Vol-)
            RemoteInput.pitchDeg = bb.float
            RemoteInput.rollDeg = bb.float
            RemoteInput.joyX = bb.float.coerceIn(-1f, 1f)
            RemoteInput.joyY = bb.float.coerceIn(-1f, 1f)
            val reset = bb.get().toInt()
            if (lastReset >= 0 && reset != lastReset) onReset()
            lastReset = reset
            padAddr = p.address
            lastPacketMs = System.currentTimeMillis()
            if (!RemoteInput.active) {
                RemoteInput.active = true
                onEvent("Phone controller connected")
            }
            packets++
            val now = System.currentTimeMillis()
            if (now - windowStart >= 1000) { RemoteInput.hz = packets; packets = 0; windowStart = now }
        }
    }
}
