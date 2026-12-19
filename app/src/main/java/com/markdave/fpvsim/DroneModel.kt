package com.markdave.fpvsim

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Drone models: the DJI Neo / Avata 3D scans from the GabrielFPV portfolio (assets/neo.json, assets/avata.json)
 * and the modelled DJI Avata 360 (assets/avata360.json).
 * Each file holds the body and 4 propellers as base64 binary STL, plus each prop's hub and spin direction.
 * The Avata 360 file also has coloured parts ("parts") and a twisting camera gimbal (parts with pg=1, pivot "gc").
 * Same conversion as the website: Z-up scan -> Y-up, centered, 1 unit across, nose toward -Z.
 */
class DroneModel(
    val body: FloatArray, val bodyEdges: FloatArray, val props: List<Prop>,
    val gimbal: Prop? = null,   // twists about X through (px, py, pz); null for the scans
) {
    class Prop(val tris: FloatArray, val edges: FloatArray, val px: Float, val py: Float, val pz: Float, val dir: Int)

    companion object {
        private const val BODY_COLOR = 0xB4BCC2
        private const val EDGE_COLOR = 0xFFFFFF   // tinted at draw time (green in levels, cyan on the title screen)

        private class Part(val pts: FloatArray, val color: Int, val emit: Float, val gimbal: Boolean)

        /** [edgeCos]: outline where faces meet at more than this angle (cosine); 35° for the drones. */
        fun parse(json: String, edgeCos: Float = 0.819f): DroneModel {
            val stls = Regex("\"stl\"\\s*:\\s*\"([^\"]+)\"").findAll(json).map { it.groupValues[1] }.toList()
            val centers = Regex("\"c\"\\s*:\\s*\\[([^\\]]+)]").findAll(json).map { m ->
                m.groupValues[1].split(",").map { it.trim().toFloat() }
            }.toList()
            val dirs = Regex("\"dir\"\\s*:\\s*(-?\\d+)").findAll(json).map { it.groupValues[1].toInt() }.toList()
            require(stls.isNotEmpty()) { "no STL in model file" }
            val mainColor = Regex("\"color\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toInt() ?: BODY_COLOR
            val parts = Regex("\"pstl\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"pcol\"\\s*:\\s*(\\d+)\\s*,\\s*\"pemit\"\\s*:\\s*([\\d.]+)\\s*,\\s*\"pg\"\\s*:\\s*(\\d)")
                .findAll(json).map { m ->
                    Part(stl(m.groupValues[1]), m.groupValues[2].toInt(), m.groupValues[3].toFloat(), m.groupValues[4] == "1")
                }.toList()
            val gc = Regex("\"gc\"\\s*:\\s*\\[([^\\]]+)]").find(json)?.groupValues?.get(1)?.split(",")?.map { it.trim().toFloat() }

            val bodyRaw = stl(stls[0])
            // Bounding box of the body and its parts (after Z-up -> Y-up) sets the center and the scale.
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
            for (a in listOf(bodyRaw) + parts.map { it.pts }) for (i in a.indices step 3) {
                val x = a[i]; val y = a[i + 1]; val z = a[i + 2]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
            val mx = (minX + maxX) / 2; val my = (minY + maxY) / 2; val mz = (minZ + maxZ) / 2
            val k = 1f / max(maxX - minX, maxZ - minZ)
            fun fit(a: FloatArray, ox: Float = 0f, oy: Float = 0f, oz: Float = 0f): FloatArray {
                val out = FloatArray(a.size)
                for (i in a.indices step 3) {
                    out[i] = (a[i] - mx) * k - ox; out[i + 1] = (a[i + 1] - my) * k - oy; out[i + 2] = (a[i + 2] - mz) * k - oz
                }
                return out
            }
            // pivot: scan (x, y, z) -> (x, z, -y), then centered and scaled like the body
            fun pivot(c: List<Float>) = floatArrayOf((c[0] - mx) * k, (c[2] - my) * k, (-c[1] - mz) * k)
            val body = fit(bodyRaw)
            val props = ArrayList<Prop>()
            for (p in 1 until stls.size) {
                val c = centers.getOrNull(p - 1) ?: continue
                val (px, py, pz) = pivot(c).toList()
                val pts = fit(stl(stls[p]), px, py, pz)
                props.add(Prop(triangles(pts, mainColor, 0f), edges(pts, EDGE_COLOR, edgeCos), px, py, pz, dirs.getOrElse(p - 1) { 1 }))
            }
            val bodyTris = ArrayList<FloatArray>().apply { add(triangles(body, mainColor, 0f)) }
            val bodyEdges = ArrayList<FloatArray>().apply { add(edges(body, EDGE_COLOR, edgeCos)) }
            for (part in parts.filter { !it.gimbal }) {
                val pts = fit(part.pts)
                bodyTris.add(triangles(pts, part.color, part.emit)); bodyEdges.add(edges(pts, EDGE_COLOR, edgeCos))
            }
            var gimbal: Prop? = null
            val gParts = parts.filter { it.gimbal }
            if (gParts.isNotEmpty() && gc != null) {
                val (gx, gy, gz) = pivot(gc).toList()
                val tris = ArrayList<FloatArray>(); val lines = ArrayList<FloatArray>()
                for (part in gParts) {
                    val pts = fit(part.pts, gx, gy, gz)
                    tris.add(triangles(pts, part.color, part.emit)); lines.add(edges(pts, EDGE_COLOR, edgeCos))
                }
                gimbal = Prop(join(tris), join(lines), gx, gy, gz, 0)
            }
            return DroneModel(join(bodyTris), join(bodyEdges), props, gimbal)
        }

        private fun join(list: List<FloatArray>): FloatArray {
            val out = FloatArray(list.sumOf { it.size })
            var o = 0
            for (a in list) { System.arraycopy(a, 0, out, o, a.size); o += a.size }
            return out
        }

        /** Binary STL (base64) -> xyz triangle positions, converted Z-up -> Y-up: (x, y, z) -> (x, z, -y). */
        fun stl(b64: String): FloatArray {
            val bytes = Base64.getDecoder().decode(b64)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val n = bb.getInt(80)
            require(84 + n * 50 == bytes.size) { "not a binary STL" }
            val out = FloatArray(n * 9)
            for (i in 0 until n) for (v in 0 until 3) {
                val o = 84 + i * 50 + 12 + v * 12
                val x = bb.getFloat(o); val y = bb.getFloat(o + 4); val z = bb.getFloat(o + 8)
                out[i * 9 + v * 3] = x; out[i * 9 + v * 3 + 1] = z; out[i * 9 + v * 3 + 2] = -y
            }
            return out
        }

        /** Positions -> renderer vertices (pos, face normal, color, emissive). */
        private fun triangles(p: FloatArray, color: Int, emit: Float): FloatArray {
            val r = ((color shr 16) and 255) / 255f; val g = ((color shr 8) and 255) / 255f; val b = (color and 255) / 255f
            val out = FloatArray(p.size / 3 * 10)
            var o = 0
            for (t in p.indices step 9) {
                val ux = p[t + 3] - p[t]; val uy = p[t + 4] - p[t + 1]; val uz = p[t + 5] - p[t + 2]
                val vx = p[t + 6] - p[t]; val vy = p[t + 7] - p[t + 1]; val vz = p[t + 8] - p[t + 2]
                var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
                val l = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-12f); nx /= l; ny /= l; nz /= l
                for (v in 0 until 3) {
                    out[o++] = p[t + v * 3]; out[o++] = p[t + v * 3 + 1]; out[o++] = p[t + v * 3 + 2]
                    out[o++] = nx; out[o++] = ny; out[o++] = nz
                    out[o++] = r; out[o++] = g; out[o++] = b; out[o++] = emit
                }
            }
            return out
        }

        /** Outline lines where neighbouring faces meet at more than 35° (like three.js EdgesGeometry). */
        private fun edges(p: FloatArray, color: Int, cos35: Float): FloatArray {
            val q = 1e-4f
            fun key(i: Int): Long {
                val x = Math.round(p[i] / q).toLong(); val y = Math.round(p[i + 1] / q).toLong(); val z = Math.round(p[i + 2] / q).toLong()
                return (x * 73856093L) xor (y * 19349663L) xor (z * 83492791L)
            }
            val nTri = p.size / 9
            val normals = FloatArray(nTri * 3)
            val keys = LongArray(nTri * 3)
            for (t in 0 until nTri) {
                val b = t * 9
                val ux = p[b + 3] - p[b]; val uy = p[b + 4] - p[b + 1]; val uz = p[b + 5] - p[b + 2]
                val vx = p[b + 6] - p[b]; val vy = p[b + 7] - p[b + 1]; val vz = p[b + 8] - p[b + 2]
                var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
                val l = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-12f)
                normals[t * 3] = nx / l; normals[t * 3 + 1] = ny / l; normals[t * 3 + 2] = nz / l
                for (v in 0 until 3) keys[t * 3 + v] = key(b + v * 3)
            }
            // edge (vertex keys, order-independent) -> first triangle that used it, or -2 once matched
            val first = HashMap<Pair<Long, Long>, Int>(nTri * 2)
            val lines = ArrayList<Int>()   // pairs of (triangle, edge index)
            for (t in 0 until nTri) for (e in 0 until 3) {
                val a = keys[t * 3 + e]; val c = keys[t * 3 + (e + 1) % 3]
                val ek = if (a < c) a to c else c to a
                val prev = first[ek]
                if (prev == null) { first[ek] = t * 3 + e; continue }
                if (prev < 0) continue
                val pt = prev / 3
                val d = normals[t * 3] * normals[pt * 3] + normals[t * 3 + 1] * normals[pt * 3 + 1] + normals[t * 3 + 2] * normals[pt * 3 + 2]
                if (d < cos35) lines.add(prev)
                first[ek] = -2
            }
            for (v in first.values) if (v >= 0) lines.add(v)   // open (boundary) edges
            val r = ((color shr 16) and 255) / 255f; val g = ((color shr 8) and 255) / 255f; val b = (color and 255) / 255f
            val out = FloatArray(lines.size * 20)
            var o = 0
            for (te in lines) {
                val t = te / 3; val e = te % 3
                for (v in intArrayOf(e, (e + 1) % 3)) {
                    val i = t * 9 + v * 3
                    out[o++] = p[i]; out[o++] = p[i + 1]; out[o++] = p[i + 2]
                    out[o++] = 0f; out[o++] = 1f; out[o++] = 0f
                    out[o++] = r; out[o++] = g; out[o++] = b; out[o++] = 1f
                }
            }
            return out
        }
    }
}
