package com.markdave.fpvsim

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reads the DJI RC Motion 3 (or any USB HID / input-endpoint device) over USB OTG.
 *
 * Prefers a HID interface (class 3) with an interrupt IN endpoint. If the controller exposes no HID
 * interface (some DJI controllers show up as a vendor/serial device instead), it falls back to the
 * first interface that has any interrupt or bulk IN endpoint, so the byte inspector can still show data.
 */
class DjiUsbHidManager(
    private val context: Context,
    private val byteMap: ByteMap,
    private val onStatus: (String, Boolean) -> Unit,   // text, connected
) {
    companion object {
        const val DJI_VENDOR_ID = 0x2CA3
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val actionPermission = context.packageName + ".USB_PERMISSION"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var readJob: Job? = null
    private var connection: UsbDeviceConnection? = null
    private var claimed: UsbInterface? = null
    private var device: UsbDevice? = null

    /** Last raw packet (copy), for the hex inspector. */
    @Volatile var lastPacket = ByteArray(0)
    @Volatile var packetsPerSecond = 0
    val isConnected get() = connection != null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val dev = deviceFrom(intent)
            when (intent.action) {
                actionPermission -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && dev != null) open(dev)
                    else onStatus("USB permission denied", false)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (dev != null) onDeviceAttached(dev)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (dev != null && dev.deviceName == device?.deviceName) {
                    close()
                    onStatus("Controller unplugged", false)
                }
            }
        }
    }

    fun register() {
        val f = IntentFilter().apply {
            addAction(actionPermission)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, f)
    }

    fun unregister() {
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
    }

    fun shutdown() {
        close()
        scope.cancel()
    }

    @Suppress("DEPRECATION")
    fun deviceFrom(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    /** All attached USB devices, DJI first. */
    fun listDevices(): List<UsbDevice> =
        usbManager.deviceList.values.sortedByDescending { it.vendorId == DJI_VENDOR_ID }

    fun describe(d: UsbDevice): String {
        val classes = (0 until d.interfaceCount).joinToString(",") { classLabel(d.getInterface(it).interfaceClass) }
        val name = d.productName ?: d.deviceName
        return "%s  VID %04X  PID %04X  [%s]".format(name, d.vendorId, d.productId, classes)
    }

    private fun classLabel(c: Int) = when (c) {
        UsbConstants.USB_CLASS_HID -> "HID"
        UsbConstants.USB_CLASS_CDC_DATA, UsbConstants.USB_CLASS_COMM -> "Serial"
        UsbConstants.USB_CLASS_VENDOR_SPEC -> "Vendor"
        UsbConstants.USB_CLASS_MASS_STORAGE -> "Storage"
        else -> "Class$c"
    }

    /** Auto-connect when a DJI controller is plugged in (also called from the activity's USB intent). */
    fun onDeviceAttached(d: UsbDevice) {
        if (connection != null) return
        if (d.vendorId == DJI_VENDOR_ID) connect(d)
        else onStatus("USB device found - tap Connect OTG", false)
    }

    /** Connect to the DJI controller if present, else the only device. Returns false if a choice is needed. */
    fun autoConnect(): Boolean {
        val all = listDevices()
        val dji = all.firstOrNull { it.vendorId == DJI_VENDOR_ID }
        return when {
            dji != null -> { connect(dji); true }
            all.size == 1 -> { connect(all[0]); true }
            all.isEmpty() -> { onStatus("No USB device. Plug in the OTG cable.", false); true }
            else -> false
        }
    }

    /** Auto-reconnect on resume, only to a DJI device we already have permission for (never re-prompts). */
    fun reconnectIfPermitted() {
        if (connection != null) return
        listDevices().firstOrNull { it.vendorId == DJI_VENDOR_ID && usbManager.hasPermission(it) }?.let { open(it) }
    }

    fun connect(d: UsbDevice) {
        if (usbManager.hasPermission(d)) { open(d); return }
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0, Intent(actionPermission).setPackage(context.packageName), flags)
        onStatus("Asking USB permission…", false)
        usbManager.requestPermission(d, pi)
    }

    private fun findInput(d: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        var fallback: Pair<UsbInterface, UsbEndpoint>? = null
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.direction != UsbConstants.USB_DIR_IN) continue
                val isInt = ep.type == UsbConstants.USB_ENDPOINT_XFER_INT
                val isBulk = ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK
                if (itf.interfaceClass == UsbConstants.USB_CLASS_HID && isInt) return itf to ep
                if (fallback == null && (isInt || isBulk)) fallback = itf to ep
            }
        }
        return fallback
    }

    private fun open(d: UsbDevice) {
        close()
        val found = findInput(d)
        if (found == null) { onStatus("No input endpoint on this device", false); return }
        val (itf, ep) = found
        val conn = usbManager.openDevice(d)
        if (conn == null) { onStatus("Could not open USB device", false); return }
        if (!conn.claimInterface(itf, true)) {
            conn.close(); onStatus("Could not claim USB interface", false); return
        }
        connection = conn; claimed = itf; device = d
        onStatus("Connected: " + (d.productName ?: "USB %04X:%04X".format(d.vendorId, d.productId)), true)
        startReading(conn, ep)
    }

    private fun startReading(conn: UsbDeviceConnection, ep: UsbEndpoint) {
        readJob?.cancel()
        readJob = scope.launch {
            val buf = ByteArray(maxOf(ep.maxPacketSize, 64))
            var count = 0
            var windowStart = System.currentTimeMillis()
            var failures = 0
            while (isActive) {
                val n = conn.bulkTransfer(ep, buf, buf.size, 100)
                if (n > 0) {
                    failures = 0
                    val packet = buf.copyOf(n)
                    lastPacket = packet
                    byteMap.apply(packet)
                    ControllerState.usbActive = true
                    ControllerState.lastUsbPacketMs = System.currentTimeMillis()
                    count++
                } else if (n < 0) {
                    // Timeouts also return -1; only give up after a long run of failures with the device gone.
                    failures++
                    if (failures > 50 && device?.let { d -> usbManager.deviceList.values.none { it.deviceName == d.deviceName } } == true) break
                    delay(5)
                }
                val now = System.currentTimeMillis()
                if (now - windowStart >= 1000) {
                    packetsPerSecond = count; count = 0; windowStart = now
                    if (now - ControllerState.lastUsbPacketMs > 1000) ControllerState.usbActive = false
                }
            }
            ControllerState.usbActive = false
        }
    }

    fun close() {
        readJob?.cancel(); readJob = null
        val c = connection
        if (c != null) {
            claimed?.let { try { c.releaseInterface(it) } catch (_: Exception) {} }
            c.close()
        }
        connection = null; claimed = null; device = null
        ControllerState.usbActive = false
        packetsPerSecond = 0
    }
}
