package com.markdave.fpvsim

import android.content.Context
import android.net.wifi.WifiManager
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

/**
 * Local Wi-Fi co-op for two phones (same Wi-Fi, or one phone's hotspot). No internet needed.
 * The host broadcasts its drone pose + scenario + scene clock; the friend finds it automatically,
 * follows the host's scenario and clock (so cars, gates and lights move in sync) and sends its pose back.
 */
class CoopLink(
    context: Context,
    val isHost: Boolean,
    private val onEvent: (String) -> Unit,
    private val onHostScene: (scenario: Int, tier: Int) -> Unit,
) {
    companion object {
        const val PORT = 47800
        private const val MAGIC = 0x46505631 // "FPV1"
    }

    @Volatile var peerX = 0f; @Volatile var peerY = 0f; @Volatile var peerZ = 0f; @Volatile var peerYaw = 0f
    @Volatile private var peerLastMs = 0L
    @Volatile private var peerAddr: InetAddress? = null
    @Volatile private var hostTime = 0f
    @Volatile private var hostTimeAtMs = 0L
    private var lastHostScene = -1; private var lastHostTier = -1

    // Local pose, written by the GL thread
    @Volatile private var lx = 0f; @Volatile private var ly = 0f; @Volatile private var lz = 0f; @Volatile private var lyaw = 0f
    @Volatile private var lt = 0f; @Volatile private var lscen = 0; @Volatile private var ltier = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: DatagramSocket? = null
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var lock: WifiManager.MulticastLock? = null
    private var wasConnected = false

    fun start(manualHostIp: String? = null) {
        lock = wifi.createMulticastLock("fpvsim-coop").apply { setReferenceCounted(false); acquire() }
        scope.launch {
            try {
                val s = DatagramSocket(null)
                s.reuseAddress = true
                s.broadcast = true
                s.soTimeout = 500
                s.bind(InetSocketAddress(PORT))
                socket = s
            } catch (e: Exception) {
                onEvent("Co-op error: ${e.message}"); return@launch
            }
            if (!manualHostIp.isNullOrBlank()) {
                try { peerAddr = InetAddress.getByName(manualHostIp.trim()) } catch (_: Exception) { onEvent("Bad IP address") }
            }
            onEvent(if (isHost) "Hosting on ${localIps().joinToString()}" else "Looking for host…")
            launch { receiveLoop() }
            sendLoop()
        }
    }

    fun stop() {
        scope.cancel()
        socket?.close(); socket = null
        try { lock?.release() } catch (_: Exception) {}
    }

    fun peerFresh() = System.currentTimeMillis() - peerLastMs < 2000
    fun followHostClock() = !isHost && peerFresh()
    fun hostSceneTime() = hostTime + (System.currentTimeMillis() - hostTimeAtMs) / 1000f

    fun publishLocal(x: Float, y: Float, z: Float, yaw: Float, t: Float, scenario: Int, tier: Int) {
        lx = x; ly = y; lz = z; lyaw = yaw; lt = t; lscen = scenario; ltier = tier
    }

    private fun packet(type: Int): ByteArray =
        ByteBuffer.allocate(37).putInt(MAGIC).put(type.toByte())
            .putFloat(lx).putFloat(ly).putFloat(lz).putFloat(lyaw).putFloat(lt)
            .putInt(lscen).putInt(ltier).array()

    private suspend fun sendLoop() {
        var lastBeacon = 0L
        while (scope.isActive) {
            val s = socket ?: break
            val now = System.currentTimeMillis()
            try {
                val target = peerAddr
                if (isHost) {
                    if (target != null) send(s, packet(1), target)
                    if (now - lastBeacon > 1000) {
                        lastBeacon = now
                        for (b in broadcastAddresses()) send(s, packet(1), b)
                    }
                } else if (target != null) {
                    send(s, packet(2), target)
                }
            } catch (_: Exception) {}
            val fresh = peerFresh()
            if (fresh != wasConnected) {
                wasConnected = fresh
                onEvent(if (fresh) "Friend connected" else "Friend disconnected")
            }
            delay(50)
        }
    }

    private fun send(s: DatagramSocket, data: ByteArray, to: InetAddress) =
        s.send(DatagramPacket(data, data.size, to, PORT))

    private fun receiveLoop() {
        val buf = ByteArray(64)
        val own = localIps().toSet()
        while (scope.isActive) {
            val s = socket ?: break
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            if (p.length < 37) continue
            val from = p.address.hostAddress ?: continue
            if (from in own) continue
            val bb = ByteBuffer.wrap(buf, 0, p.length)
            if (bb.int != MAGIC) continue
            val type = bb.get().toInt()
            val x = bb.float; val y = bb.float; val z = bb.float; val yaw = bb.float; val t = bb.float
            val scen = bb.int; val tier = bb.int
            if (isHost && type == 2) {
                peerAddr = p.address
            } else if (!isHost && type == 1) {
                if (peerAddr == null) peerAddr = p.address
                hostTime = t; hostTimeAtMs = System.currentTimeMillis()
                if (scen != lastHostScene || tier != lastHostTier) {
                    lastHostScene = scen; lastHostTier = tier
                    onHostScene(scen, tier)
                }
            } else continue
            peerX = x; peerY = y; peerZ = z; peerYaw = yaw
            peerLastMs = System.currentTimeMillis()
        }
    }

    private fun broadcastAddresses(): List<InetAddress> {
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
}
