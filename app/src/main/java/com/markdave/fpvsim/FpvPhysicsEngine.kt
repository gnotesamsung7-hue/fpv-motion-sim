package com.markdave.fpvsim

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Axis-aligned box used for collisions and gap trigger zones. */
class Aabb(
    var minX: Float, var minY: Float, var minZ: Float,
    var maxX: Float, var maxY: Float, var maxZ: Float,
) {
    fun contains(x: Float, y: Float, z: Float) =
        x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    fun set(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        minX = x0; minY = y0; minZ = z0; maxX = x1; maxY = y1; maxZ = z1
    }

    fun center(axis: Int) = when (axis) { 0 -> (minX + maxX) / 2; 1 -> (minY + maxY) / 2; else -> (minZ + maxZ) / 2 }

    /** Axis along which the box is thinnest (the usual "fly-through" direction of a gap). */
    fun thinAxis(): Int {
        val dx = maxX - minX; val dy = maxY - minY; val dz = maxZ - minZ
        return if (dx <= dy && dx <= dz) 0 else if (dz <= dy) 2 else 1
    }

    companion object {
        /** Box standing on (cx, y, cz) with size sx * sy * sz. */
        fun of(cx: Float, y: Float, cz: Float, sx: Float, sy: Float, sz: Float) =
            Aabb(cx - sx / 2, y, cz - sz / 2, cx + sx / 2, y + sy, cz + sz / 2)
    }
}

/**
 * Surface radius of a big round body (the Death Star) on a latitude/longitude grid, from make_deathstar.py.
 * Row j = latitude -90 + j * step, column i = longitude i * step, longitude = atan2(z, x); values in decimetres.
 */
class RadiusMap(val cols: Int, val rows: Int, val step: Float, private val r: ShortArray) {
    val max: Float = r.maxOf { it.toInt() and 0xFFFF } / 10f
    private fun at(i: Int, j: Int) = (r[j.coerceIn(0, rows - 1) * cols + Math.floorMod(i, cols)].toInt() and 0xFFFF) / 10f

    /** Surface radius toward the unit direction (ux, uy, uz). */
    fun radius(ux: Float, uy: Float, uz: Float): Float {
        val lat = Math.toDegrees(asin(uy.coerceIn(-1f, 1f)).toDouble()).toFloat()
        var lon = Math.toDegrees(atan2(uz, ux).toDouble()).toFloat()
        if (lon < 0f) lon += 360f
        val fj = (lat + 90f) / step; val fi = lon / step
        val j = floor(fj).toInt(); val i = floor(fi).toInt(); val tj = fj - j; val ti = fi - i
        return (at(i, j) * (1 - ti) + at(i + 1, j) * ti) * (1 - tj) + (at(i, j + 1) * (1 - ti) + at(i + 1, j + 1) * ti) * tj
    }
}

/**
 * A round station centred at (cx, cy, cz), solid out to its surface (trench and dish included),
 * except inside [hole] (the tunnel, which has its own box walls). Only the outer [skin] metres push you out,
 * so the rooms deep inside are free.
 */
class StationShell(val cx: Float, val cy: Float, val cz: Float, val map: RadiusMap, val hole: Aabb, val skin: Float = 40f) {
    private val n = FloatArray(3)

    /** Surface normal at direction u with surface radius rs (from the slope of the radius map). */
    fun normal(ux: Float, uy: Float, uz: Float, rs: Float): FloatArray {
        val h = sqrt(ux * ux + uz * uz)
        val ex: Float; val ez: Float
        if (h > 1e-4f) { ex = -uz / h; ez = ux / h } else { ex = 1f; ez = 0f }         // east
        val nx = -uy * ux / max(h, 1e-4f); val nz = -uy * uz / max(h, 1e-4f); val ny = h  // north
        val d = 0.005f
        fun rAt(ax: Float, ay: Float, az: Float): Float { val l = sqrt(ax * ax + ay * ay + az * az); return map.radius(ax / l, ay / l, az / l) }
        val ge = (rAt(ux + ex * d, uy, uz + ez * d) - rs) / (d * rs)
        val gn = (rAt(ux + nx * d, uy + ny * d, uz + nz * d) - rs) / (d * rs)
        var ox = ux - ge * ex - gn * nx; var oy = uy - gn * ny; var oz = uz - ge * ez - gn * nz
        val l = sqrt(ox * ox + oy * oy + oz * oz); ox /= l; oy /= l; oz /= l
        n[0] = ox; n[1] = oy; n[2] = oz
        return n
    }
}

/** A gap the pilot should fly through. Cleared = entered and left out the other side without clipping. */
class GapZone(val box: Aabb, val label: String, val axis: Int = box.thinAxis()) {
    var inside = false
    var entrySide = 0f
    var clipsAtEntry = 0
}

enum class RateMode(
    val label: String,
    val maxSpeedKmh: Float,
    val smoothing: Float,   // input low-pass time constant (s)
    val response: Float,    // velocity response (1/s): lower = more inertia
    val yawGain: Float,     // deg/s of yaw per degree of wrist roll
    val climb: Float,       // m/s at full joystick
    val strafe: Float,      // m/s at full joystick
) {
    CINE("Cine", 25f, 0.35f, 1.0f, 0.9f, 1.5f, 2.0f),
    NORMAL("Normal", 55f, 0.15f, 1.8f, 1.5f, 3.0f, 4.0f),
    SPORT("Sport", 100f, 0.06f, 2.8f, 2.4f, 5.0f, 6.0f),
}

interface FlightEvents {
    fun onGapCleared(label: String)
    fun onGapMissed(label: String)
    fun onClip()
}

/**
 * DJI "point-to-fly" style kinematics:
 *  - wrist roll banks the camera and yaws the drone (more yaw with more speed)
 *  - wrist pitch sets the climb/dive angle of the flight direction
 *  - trigger pushes forward along the camera direction, with inertia and drag
 *  - mini joystick: altitude (Y) and sideways crab/strafe (X)
 */
class FpvPhysicsEngine {
    var x = 0f; var y = 1.5f; var z = 0f
    var yaw = 0f          // radians, + = turned right
    var camPitch = 0f     // radians
    var camRoll = 0f      // radians, + = banked right
    var vx = 0f; var vy = 0f; var vz = 0f
    var mode = RateMode.NORMAL
    var kind = DroneKind.AVATA      // which drone: its top speed, reaction and size
    val radius get() = kind.radius  // prop-guard hitbox
    var clipCount = 0
    var nearestObstacle = 99f
    var ceiling = 120f                  // most levels; open-sky levels raise it
    var shell: StationShell? = null     // the Death Star surface, when flying there

    private var sThr = 0f; private var sPitch = 0f; private var sRoll = 0f; private var sJx = 0f; private var sJy = 0f
    private var lastClipTime = -10f
    private var simTime = 0f

    fun reset(sx: Float, sy: Float, sz: Float, syaw: Float) {
        x = sx; y = sy; z = sz; yaw = syaw
        vx = 0f; vy = 0f; vz = 0f; camPitch = 0f; camRoll = 0f
        sThr = 0f; sPitch = 0f; sRoll = 0f; sJx = 0f; sJy = 0f
    }

    val speed get() = sqrt(vx * vx + vy * vy + vz * vz)

    fun forward(out: FloatArray) {
        val cp = cos(camPitch)
        out[0] = sin(yaw) * cp; out[1] = sin(camPitch); out[2] = -cos(yaw) * cp
    }

    private fun deadzone(v: Float, dz: Float) = if (abs(v) < dz) 0f else (v - dz * Math.signum(v)) / (1f - dz)

    fun step(
        dtIn: Float, throttle: Float, pitchDeg: Float, rollDeg: Float, joyX: Float, joyY: Float,
        colliders: List<Aabb>, gaps: List<GapZone>, events: FlightEvents, floorY: Float = 0f,
    ) {
        val dt = min(dtIn, 0.05f)
        simTime += dt
        val a = 1f - exp(-dt / mode.smoothing)
        sThr += (throttle - sThr) * a
        sPitch += (pitchDeg.coerceIn(-60f, 60f) - sPitch) * a
        sRoll += (rollDeg.coerceIn(-60f, 60f) - sRoll) * a
        sJx += (deadzone(joyX, 0.08f) - sJx) * a
        sJy += (deadzone(joyY, 0.08f) - sJy) * a

        val maxV = mode.maxSpeedKmh / 3.6f * kind.speedMul
        val roll = deadzone(sRoll / 60f, 0.04f) * 60f
        val speedFactor = 0.35f + 0.65f * min(speed / maxV, 1f)
        yaw += Math.toRadians((roll * mode.yawGain * speedFactor).toDouble()).toFloat() * dt
        camPitch = Math.toRadians((deadzone(sPitch / 60f, 0.03f) * 60f * 0.9f).toDouble()).toFloat()
        camRoll = Math.toRadians((roll * 0.5f).toDouble()).toFloat()

        // Desired velocity: forward thrust + strafe + climb. First-order lag gives inertia and drag.
        val f = FloatArray(3); forward(f)
        val rx = cos(yaw); val rz = sin(yaw)
        val thrust = sThr * maxV
        val dvx = f[0] * thrust + rx * sJx * mode.strafe * kind.speedMul
        val dvy = f[1] * thrust + sJy * mode.climb * kind.speedMul
        val dvz = f[2] * thrust + rz * sJx * mode.strafe * kind.speedMul
        val k = 1f - exp(-dt * mode.response * kind.agility)
        vx += (dvx - vx) * k; vy += (dvy - vy) * k; vz += (dvz - vz) * k

        // Move in small sub-steps so fast flight cannot tunnel through thin walls.
        val dist = speed * dt
        val steps = max(1, min(10, ceil(dist / (radius * 0.8f)).toInt()))
        val sdt = dt / steps
        val px = x; val py = y; val pz = z
        repeat(steps) {
            x += vx * sdt; y += vy * sdt; z += vz * sdt
            collide(colliders, events, floorY)
        }
        nearestObstacle = nearest(colliders)
        updateGaps(px, py, pz, gaps, events)
    }

    /** Autopilot: put the drone on its path (no collisions, no gate scoring); controls start fresh after. */
    fun follow(px: Float, py: Float, pz: Float, pYaw: Float, pitch: Float, roll: Float, pvx: Float, pvy: Float, pvz: Float) {
        x = px; y = py; z = pz; yaw = pYaw; camPitch = pitch; camRoll = roll
        vx = pvx; vy = pvy; vz = pvz
        sThr = 0f; sPitch = 0f; sRoll = 0f; sJx = 0f; sJy = 0f
        nearestObstacle = 99f
    }

    private fun clip(events: FlightEvents) {
        if (simTime - lastClipTime > 0.35f) {
            clipCount++
            lastClipTime = simTime
            events.onClip()
        }
    }

    private fun collide(colliders: List<Aabb>, events: FlightEvents, floorY: Float) {
        // Ground / water floor
        if (y < floorY + radius) {
            val hard = vy < -1.5f
            y = floorY + radius
            if (vy < 0) vy = -vy * 0.2f
            vx *= 0.9f; vz *= 0.9f
            if (hard) clip(events)
        }
        if (y > ceiling) { y = ceiling; if (vy > 0) vy = 0f }
        shell?.let { collideShell(it, events) }
        for (b in colliders) {
            if (x < b.minX - radius || x > b.maxX + radius || y < b.minY - radius || y > b.maxY + radius ||
                z < b.minZ - radius || z > b.maxZ + radius) continue
            val cx = x.coerceIn(b.minX, b.maxX); val cy = y.coerceIn(b.minY, b.maxY); val cz = z.coerceIn(b.minZ, b.maxZ)
            var nx = x - cx; var ny = y - cy; var nz = z - cz
            val d = sqrt(nx * nx + ny * ny + nz * nz)
            if (d >= radius) continue
            var push: Float
            if (d > 1e-5f) {
                nx /= d; ny /= d; nz /= d; push = radius - d
            } else {
                // Center inside the box: push out along the shallowest face.
                val opts = floatArrayOf(x - b.minX, b.maxX - x, y - b.minY, b.maxY - y, z - b.minZ, b.maxZ - z)
                var best = 0
                for (i in 1 until 6) if (opts[i] < opts[best]) best = i
                nx = 0f; ny = 0f; nz = 0f
                when (best) { 0 -> nx = -1f; 1 -> nx = 1f; 2 -> ny = -1f; 3 -> ny = 1f; 4 -> nz = -1f; else -> nz = 1f }
                push = opts[best] + radius
            }
            x += nx * push; y += ny * push; z += nz * push
            // Gentle prop-guard bounce: reflect the normal part, damp the rest.
            val vn = vx * nx + vy * ny + vz * nz
            if (vn < 0) {
                vx -= 1.3f * vn * nx; vy -= 1.3f * vn * ny; vz -= 1.3f * vn * nz
                vx *= 0.7f; vy *= 0.7f; vz *= 0.7f
                clip(events)
            }
        }
    }

    private fun collideShell(s: StationShell, events: FlightEvents) {
        val dx = x - s.cx; val dy = y - s.cy; val dz = z - s.cz
        val d = sqrt(dx * dx + dy * dy + dz * dz)
        if (d > s.map.max + radius || d < 1f || s.hole.contains(x, y, z)) return
        val ux = dx / d; val uy = dy / d; val uz = dz / d
        val rs = s.map.radius(ux, uy, uz)
        val pen = rs + radius - d
        if (pen <= 0f || pen > s.skin) return
        val n = s.normal(ux, uy, uz, rs)
        val push = pen * max(n[0] * ux + n[1] * uy + n[2] * uz, 0.2f)   // a wall leans: push less than the radial depth
        x += n[0] * push; y += n[1] * push; z += n[2] * push
        val vn = vx * n[0] + vy * n[1] + vz * n[2]
        if (vn < 0) {
            vx -= 1.3f * vn * n[0]; vy -= 1.3f * vn * n[1]; vz -= 1.3f * vn * n[2]
            vx *= 0.7f; vy *= 0.7f; vz *= 0.7f
            clip(events)
        }
    }

    private fun nearest(colliders: List<Aabb>): Float {
        var best = 99f
        shell?.let { s ->
            val dx = x - s.cx; val dy = y - s.cy; val dz = z - s.cz
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d > 1f && d < s.map.max + 99f && !s.hole.contains(x, y, z)) {
                val gap = d - s.map.radius(dx / d, dy / d, dz / d) - radius
                if (gap > -s.skin) best = min(best, max(gap, 0f))
            }
        }
        for (b in colliders) {
            val dx = max(max(b.minX - x, 0f), x - b.maxX)
            val dy = max(max(b.minY - y, 0f), y - b.maxY)
            val dz = max(max(b.minZ - z, 0f), z - b.maxZ)
            if (dx > best || dy > best || dz > best) continue
            val d = sqrt(dx * dx + dy * dy + dz * dz) - radius
            if (d < best) best = d
        }
        return max(best, 0f)
    }

    private fun axisVal(axis: Int, ax: Float, ay: Float, az: Float) = when (axis) { 0 -> ax; 1 -> ay; else -> az }

    private fun updateGaps(px: Float, py: Float, pz: Float, gaps: List<GapZone>, events: FlightEvents) {
        for (g in gaps) {
            val inNow = g.box.contains(x, y, z)
            if (inNow && !g.inside) {
                g.inside = true
                g.clipsAtEntry = clipCount
                g.entrySide = Math.signum(axisVal(g.axis, px, py, pz) - g.box.center(g.axis))
            } else if (!inNow && g.inside) {
                g.inside = false
                val exitSide = Math.signum(axisVal(g.axis, x, y, z) - g.box.center(g.axis))
                if (exitSide != 0f && exitSide != g.entrySide) {
                    if (clipCount == g.clipsAtEntry) events.onGapCleared(g.label) else events.onGapMissed(g.label)
                }
            }
        }
    }
}
