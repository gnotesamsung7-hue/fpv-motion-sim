package com.markdave.fpvsim

import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Cuts a level's triangles into square tiles (by each triangle's middle) so the renderer can skip tiles the
 * camera can't see and draw the rest front to back. Triangles keep their order inside a tile, and a tile's box
 * is measured from its real corners, so nothing visible is ever skipped.
 */
class MeshChunk(val key: Long, val data: FloatArray, val box: FloatArray)      // box: minX minY minZ maxX maxY maxZ

object MeshChunks {
    const val CELL = 100f
    const val SMALL = 30_000                 // fewer vertices than this: one tile (not worth cutting)

    fun key(x: Float, z: Float): Long = (floor(x / CELL).toLong() shl 32) xor (floor(z / CELL).toLong() and 0xffffffffL)

    fun split(data: FloatArray, force: Boolean = false): List<MeshChunk> {
        val fpv = LowPolyMeshBuilder.FLOATS_PER_VERTEX; val tri = fpv * 3
        val ntri = data.size / tri
        if (ntri == 0) return emptyList()
        if (!force && data.size / fpv < SMALL) return listOf(MeshChunk(0L, data, boxOf(data, 0, data.size)))
        val keys = LongArray(ntri)
        val counts = HashMap<Long, Int>()
        for (t in 0 until ntri) {
            val o = t * tri
            val cx = (data[o] + data[o + fpv] + data[o + 2 * fpv]) / 3f; val cz = (data[o + 2] + data[o + fpv + 2] + data[o + 2 * fpv + 2]) / 3f
            val k = key(cx, cz); keys[t] = k; counts[k] = (counts[k] ?: 0) + 1
        }
        val arrays = HashMap<Long, FloatArray>(); val fill = HashMap<Long, Int>()
        for ((k, c) in counts) { arrays[k] = FloatArray(c * tri); fill[k] = 0 }
        for (t in 0 until ntri) {
            val k = keys[t]; val p = fill[k]!!
            System.arraycopy(data, t * tri, arrays[k]!!, p, tri); fill[k] = p + tri
        }
        return arrays.entries.sortedBy { it.key }.map { (k, a) -> MeshChunk(k, a, boxOf(a, 0, a.size)) }
    }

    /**
     * Two versions of the same objects (near and far trees), each object a fixed number of triangles, in the
     * same order in both. Each object goes to the tile of its middle in BOTH versions, so a tile swaps whole
     * trees. Returns null if the two don't pair up (then they're cut separately).
     */
    fun splitPaired(near: FloatArray, nearTris: Int, far: FloatArray, farTris: Int): Pair<List<MeshChunk>, List<MeshChunk>>? {
        val fpv = LowPolyMeshBuilder.FLOATS_PER_VERTEX
        val ng = nearTris * 3 * fpv; val fg = farTris * 3 * fpv
        if (nearTris < 1 || farTris < 1 || near.size % ng != 0 || far.size % fg != 0 || near.size / ng != far.size / fg) return null
        val count = near.size / ng
        val keys = LongArray(count) { g ->
            var sx = 0.0; var sz = 0.0; var o = g * ng
            while (o < (g + 1) * ng) { sx += near[o]; sz += near[o + 2]; o += fpv }
            val nv = nearTris * 3
            key((sx / nv).toFloat(), (sz / nv).toFloat())
        }
        fun cut(a: FloatArray, g: Int): List<MeshChunk> {
            val counts = HashMap<Long, Int>(); for (k in keys) counts[k] = (counts[k] ?: 0) + 1
            val arrays = HashMap<Long, FloatArray>(); val fill = HashMap<Long, Int>()
            for ((k, c) in counts) { arrays[k] = FloatArray(c * g); fill[k] = 0 }
            for (i in 0 until count) { val k = keys[i]; val p = fill[k]!!; System.arraycopy(a, i * g, arrays[k]!!, p, g); fill[k] = p + g }
            return arrays.entries.sortedBy { it.key }.map { (k, d) -> MeshChunk(k, d, boxOf(d, 0, d.size)) }
        }
        return cut(near, ng) to cut(far, fg)
    }

    fun boxOf(a: FloatArray, from: Int, to: Int): FloatArray {
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        var o = from
        while (o < to) {
            for (i in 0..2) { if (a[o + i] < b[i]) b[i] = a[o + i]; if (a[o + i] > b[3 + i]) b[3 + i] = a[o + i] }
            o += LowPolyMeshBuilder.FLOATS_PER_VERTEX
        }
        return b
    }

    /** Biggest distance of any vertex from the mesh's own origin (for culling moving objects). */
    fun radius(a: FloatArray): Float {
        var r = 0f; var o = 0
        while (o < a.size) { val d = a[o] * a[o] + a[o + 1] * a[o + 1] + a[o + 2] * a[o + 2]; if (d > r) r = d; o += LowPolyMeshBuilder.FLOATS_PER_VERTEX }
        return sqrt(r)
    }
}

/** The camera's view as six planes (from the view-projection matrix), for "can the camera see this box?". */
class Frustum {
    private val p = FloatArray(24)

    fun set(m: FloatArray) {      // column-major 4x4 (android.opengl.Matrix)
        fun row(i: Int, j: Int) = m[j * 4 + i]
        var k = 0
        for (s in 0 until 6) {
            val axis = s / 2; val sign = if (s % 2 == 0) 1f else -1f
            for (j in 0..3) p[k + j] = row(3, j) + sign * row(axis, j)
            val l = sqrt(p[k] * p[k] + p[k + 1] * p[k + 1] + p[k + 2] * p[k + 2])
            for (j in 0..3) p[k + j] /= l
            k += 4
        }
    }

    fun box(b: FloatArray): Boolean {
        for (s in 0 until 6) {
            val o = s * 4
            val x = if (p[o] >= 0) b[3] else b[0]; val y = if (p[o + 1] >= 0) b[4] else b[1]; val z = if (p[o + 2] >= 0) b[5] else b[2]
            if (p[o] * x + p[o + 1] * y + p[o + 2] * z + p[o + 3] < 0f) return false
        }
        return true
    }

    fun sphere(x: Float, y: Float, z: Float, r: Float): Boolean {
        for (s in 0 until 6) { val o = s * 4; if (p[o] * x + p[o + 1] * y + p[o + 2] * z + p[o + 3] < -r) return false }
        return true
    }
}

/**
 * A level's static 3D on the graphics chip, cut into tiles. Each frame: skip tiles outside the view, draw the
 * rest nearest first (so hidden pixels are rejected early), building walls separately (they need the window
 * shader, everything else gets the lighter one), and far tiles of trees with the simple far trees.
 */
class WorldTiles {
    private class Tile(val box: FloatArray, val rest: GpuMesh?, val walls: GpuMesh?)
    private class LodTile(val box: FloatArray, val near: GpuMesh?, val far: GpuMesh?) { var useFar = false }

    private var tiles: List<Tile> = emptyList()
    private var lods: List<LodTile> = emptyList()
    private var order = IntArray(0); private var dist = FloatArray(0); private var n = 0
    private var lodOrder = IntArray(0); private var lodDist = FloatArray(0); private var ln = 0

    val hasWalls get() = tiles.any { it.walls != null }
    var swapDist = LOD_DIST                   // the smoke test sets it huge to compare against all-near trees

    fun build(solid: FloatArray, lodNear: FloatArray, lodFar: FloatArray, nearTris: Int = 0, farTris: Int = 0) {
        release()
        tiles = MeshChunks.split(solid).map { c ->
            val (rest, walls) = splitWalls(c.data)
            Tile(c.box, if (rest.isNotEmpty()) GpuMesh(rest) else null, if (walls.isNotEmpty()) GpuMesh(walls) else null)
        }
        if (lodNear.isNotEmpty()) {
            val paired = MeshChunks.splitPaired(lodNear, nearTris, lodFar, farTris)
            val near = paired?.first ?: MeshChunks.split(lodNear, force = true)
            val far = (paired?.second ?: MeshChunks.split(lodFar, force = true)).associateBy { it.key }
            val nearKeys = near.map { it.key }.toSet()
            lods = near.map { c ->
                val f = far[c.key]
                val box = c.box.copyOf()
                if (f != null) for (i in 0..2) { box[i] = minOf(box[i], f.box[i]); box[3 + i] = maxOf(box[3 + i], f.box[3 + i]) }
                LodTile(box, GpuMesh(c.data), f?.let { GpuMesh(it.data) })
            } + far.values.filter { it.key !in nearKeys }.map { LodTile(it.box, null, GpuMesh(it.data)) }
        }
        order = IntArray(tiles.size); dist = FloatArray(tiles.size)
        lodOrder = IntArray(lods.size); lodDist = FloatArray(lods.size)
    }

    /** The GL context is gone (its buffers with it): drop the tiles without deleting anything. */
    fun forget() { tiles = emptyList(); lods = emptyList(); n = 0; ln = 0 }

    fun release() {
        tiles.forEach { it.rest?.release(); it.walls?.release() }; lods.forEach { it.near?.release(); it.far?.release() }
        tiles = emptyList(); lods = emptyList()
    }

    /** Pick the visible tiles for this view, nearest first. */
    fun prepare(fr: Frustum, ex: Float, ey: Float, ez: Float) {
        n = 0
        for (i in tiles.indices) { val b = tiles[i].box; if (!fr.box(b)) continue; insert(order, dist, n++, i, gap(b, ex, ey, ez)) }
        ln = 0
        for (i in lods.indices) {
            val t = lods[i]; if (!fr.box(t.box)) continue
            val d = gap(t.box, ex, ey, ez)
            if (t.useFar && d < swapDist - 10f) t.useFar = false else if (!t.useFar && d > swapDist + 10f) t.useFar = true
            insert(lodOrder, lodDist, ln++, i, d)
        }
    }

    fun drawMain(draw: (GpuMesh) -> Unit) {
        for (k in 0 until n) tiles[order[k]].rest?.let(draw)
        for (k in 0 until ln) { val t = lods[lodOrder[k]]; (if (t.useFar && t.far != null) t.far else t.near)?.let(draw) }
    }

    fun drawWalls(draw: (GpuMesh) -> Unit) { for (k in 0 until n) tiles[order[k]].walls?.let(draw) }

    private fun insert(ord: IntArray, ds: FloatArray, at: Int, idx: Int, d: Float) {
        var j = at
        while (j > 0 && ds[j - 1] > d) { ord[j] = ord[j - 1]; ds[j] = ds[j - 1]; j-- }
        ord[j] = idx; ds[j] = d
    }

    private fun gap(b: FloatArray, x: Float, y: Float, z: Float): Float {
        val dx = maxOf(b[0] - x, 0f, x - b[3]); val dy = maxOf(b[1] - y, 0f, y - b[4]); val dz = maxOf(b[2] - z, 0f, z - b[5])
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun splitWalls(d: FloatArray): Pair<FloatArray, FloatArray> {
        val fpv = LowPolyMeshBuilder.FLOATS_PER_VERTEX; val tri = fpv * 3
        var w = 0; var o = 0
        while (o < d.size) { if (d[o + 9] in 1.5f..2.5f) w++; o += tri }
        if (w == 0) return d to FloatArray(0)
        val walls = FloatArray(w * tri); val rest = FloatArray(d.size - w * tri); var wi = 0; var ri = 0; o = 0
        while (o < d.size) {
            if (d[o + 9] in 1.5f..2.5f) { System.arraycopy(d, o, walls, wi, tri); wi += tri } else { System.arraycopy(d, o, rest, ri, tri); ri += tri }
            o += tri
        }
        return rest to walls
    }

    companion object { const val LOD_DIST = 200f }      // tiles of trees farther than this (metres) use the far trees
}
