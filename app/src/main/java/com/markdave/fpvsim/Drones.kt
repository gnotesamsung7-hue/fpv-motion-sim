package com.markdave.fpvsim

import kotlin.math.max

/**
 * The drones you can fly. Speeds are relative to the Avata (from DJI's published top speeds):
 * Neo 12 m/s in Sport vs Avata 2 16 m/s; Avata 360 18 m/s but heavier (455 g), so a bit more inertia.
 * The four ships (Death Star stage files, Mark's STLs) fly at their real size: [size] is their length,
 * [radius] a hitbox that fits their body; they are faster and slower to turn than the drones.
 * The DeLorean tops out at 141 km/h in Sport: 88 mph.
 */
enum class DroneKind(
    val key: String,          // model file assets/<key>.json
    val label: String,
    val size: Float,          // how big it is drawn in Behind view
    val radius: Float,        // prop-guard hitbox (m)
    val speedMul: Float,      // top speed vs the Avata
    val agility: Float,       // how fast it reacts vs the Avata
) {
    NEO("neo", "DJI Neo", 0.32f, 0.11f, 0.75f, 1.25f),
    AVATA("avata", "DJI Avata", 0.36f, 0.15f, 1.0f, 1.0f),
    AVATA360("avata360", "DJI Avata 360", 0.40f, 0.17f, 1.05f, 0.85f),
    FALCON("falcon", "Millennium Falcon", 34.75f, 12.0f, 3.0f, 0.45f),
    XWING("xwing", "X-wing", 13.4f, 5.0f, 3.5f, 0.8f),
    TIE("tie", "TIE fighter", 7.24f, 3.3f, 3.5f, 0.95f),
    DELOREAN("delorean", "DeLorean", 4.3f, 1.3f, 1.41f, 0.9f);

    /** Scans and model: the Neo's nose is +Z, the Avata and Avata 360 face -Z. */
    val noseSign get() = if (this == NEO) -1f else 1f

    /** A ship (real-size model from assets/ship_<key>.fpvsim.bin), not a DJI drone. */
    val isShip get() = ordinal >= FALCON.ordinal

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key }
        val DRONES get() = values().filter { !it.isShip }     // the title-screen hologram shows these
    }
}

/**
 * The flight path of a 360 flight (Avata 360 in 360 mode): pose and level clock at ~30 samples a second,
 * up to 3 minutes. A 360 camera films every direction, so the view can be chosen afterwards (Reframe).
 */
class FlightLog {
    companion object {
        const val F = 7                 // t, x, y, z, yaw, camPitch, sceneTime
        const val MAX_SECONDS = 180f
        const val STEP = 1f / 30f
    }

    private var data = FloatArray(F * 1024)
    var count = 0; private set
    val duration get() = if (count == 0) 0f else data[(count - 1) * F]
    private var t = 0f

    fun clear() { count = 0; t = 0f }

    /** Adds one sample if enough time passed; stops at 3 minutes (the oldest part is kept). */
    fun add(dt: Float, x: Float, y: Float, z: Float, yaw: Float, camPitch: Float, sceneTime: Float) {
        t += dt
        if (count > 0 && t - data[(count - 1) * F] < STEP * 0.9f) return
        if (t > MAX_SECONDS) return
        if ((count + 1) * F > data.size) data = data.copyOf(data.size * 2)
        val o = count * F
        data[o] = t; data[o + 1] = x; data[o + 2] = y; data[o + 3] = z; data[o + 4] = yaw; data[o + 5] = camPitch; data[o + 6] = sceneTime
        count++
    }

    /** Pose at time [time] (seconds from the start), blended between samples. out = x, y, z, yaw, camPitch, sceneTime, speed. */
    fun sample(time: Float, out: FloatArray) {
        if (count == 0) return
        var lo = 0; var hi = count - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (data[m * F] <= time) lo = m else hi = m }
        val a = lo * F; val b = hi * F
        val span = max(data[b] - data[a], 1e-4f)
        val k = ((time - data[a]) / span).coerceIn(0f, 1f)
        for (i in 1 until F) {
            var va = data[a + i]; val vb = data[b + i]
            if (i == 4) {   // yaw: take the short way round
                var d = vb - va
                while (d > Math.PI) d -= (2 * Math.PI).toFloat()
                while (d < -Math.PI) d += (2 * Math.PI).toFloat()
                va += d * k
                out[i - 1] = va
            } else out[i - 1] = va + (vb - va) * k
        }
        val dx = data[b + 1] - data[a + 1]; val dy = data[b + 2] - data[a + 2]; val dz = data[b + 3] - data[a + 3]
        out[6] = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) / span
    }
}
