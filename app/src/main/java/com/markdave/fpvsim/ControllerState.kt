package com.markdave.fpvsim

import android.content.Context

/** Latest stick/IMU values, written by the USB thread or touch sticks, read by the GL thread. */
object ControllerState {
    @Volatile var throttle = 0f      // 0..1  (trigger)
    @Volatile var pitchDeg = 0f      // wrist pitch, + = nose up
    @Volatile var rollDeg = 0f       // wrist roll,  + = bank right
    @Volatile var joyX = 0f          // -1..1 strafe (+ = right)
    @Volatile var joyY = 0f          // -1..1 altitude (+ = up)
    @Volatile var usbActive = false  // true while USB packets are arriving
    @Volatile var lastUsbPacketMs = 0L
}

/** Values the GL thread publishes for the OSD. */
object Telemetry {
    @Volatile var speedKmh = 0f
    @Volatile var altitudeM = 0f
    @Volatile var throttlePct = 0f
    @Volatile var pitchDeg = 0f
    @Volatile var rollDeg = 0f
    @Volatile var proximityM = 99f
    @Volatile var gapsCleared = 0
    @Volatile var streak = 0
    @Volatile var bestStreak = 0
    @Volatile var fps = 0
    @Volatile var targetM = 99f      // distance to the nearest chase target (cars), 99 = none
    @Volatile var orbitText = ""     // Death Star: your orbit's low and high points while in space
}

/** Byte offsets, scales and IMU zero point for the HID packet. Saved in SharedPreferences. */
class ByteMap(context: Context) {
    private val prefs = context.getSharedPreferences("byte_map", Context.MODE_PRIVATE)

    var trigger = prefs.getInt("trigger", 8)
    var pitch = prefs.getInt("pitch", 2)       // Int16 LE starts here
    var roll = prefs.getInt("roll", 4)         // Int16 LE starts here
    var joyX = prefs.getInt("joyX", 10)
    var joyY = prefs.getInt("joyY", 11)
    var imuDegPerCount = prefs.getFloat("imuScale", 90f / 32767f)
    var invertPitch = prefs.getBoolean("invPitch", false)
    var invertRoll = prefs.getBoolean("invRoll", false)
    var pitchZero = prefs.getInt("pitchZero", 0)
    var rollZero = prefs.getInt("rollZero", 0)

    fun save() {
        prefs.edit()
            .putInt("trigger", trigger).putInt("pitch", pitch).putInt("roll", roll)
            .putInt("joyX", joyX).putInt("joyY", joyY)
            .putFloat("imuScale", imuDegPerCount)
            .putBoolean("invPitch", invertPitch).putBoolean("invRoll", invertRoll)
            .putInt("pitchZero", pitchZero).putInt("rollZero", rollZero)
            .apply()
    }

    fun u8(b: ByteArray, i: Int): Int = if (i in b.indices) b[i].toInt() and 0xFF else 0
    fun s8(b: ByteArray, i: Int): Int = if (i in b.indices) b[i].toInt() else 0
    fun s16le(b: ByteArray, i: Int): Int =
        if (i + 1 < b.size) ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toShort().toInt() else 0

    /** Decode one packet into ControllerState. */
    fun apply(b: ByteArray) {
        ControllerState.throttle = u8(b, trigger) / 255f
        val p = (s16le(b, pitch) - pitchZero) * imuDegPerCount
        val r = (s16le(b, roll) - rollZero) * imuDegPerCount
        ControllerState.pitchDeg = if (invertPitch) -p else p
        ControllerState.rollDeg = if (invertRoll) -r else r
        ControllerState.joyX = (s8(b, joyX) / 127f).coerceIn(-1f, 1f)
        ControllerState.joyY = (s8(b, joyY) / 127f).coerceIn(-1f, 1f)
    }

    /** "Zero / Level": the current wrist position becomes level. */
    fun zeroFrom(b: ByteArray) {
        pitchZero = s16le(b, pitch)
        rollZero = s16le(b, roll)
        save()
    }
}
