package com.markdave.fpvsim

/**
 * The chase cars, made from Mark's STL files (models/cars/make_chase_cars.py):
 * a sports car, an Asia Towner and a Daihatsu Hijet; plus a Suzuki Every modelled from his pictures (models/cars/make_every.py).
 * Real size, wheels on the ground, front toward -Z.
 * Loaded once at start; the chase levels fall back to the simple box cars if they are missing.
 */
object CarModels {
    class Car(val name: String, val tris: FloatArray, val edges: FloatArray, val length: Float, val height: Float)

    val NAMES = listOf("sportscar", "towner", "hijet", "every")    // the holo chase uses the first three
    @Volatile var cars: Map<String, Car> = emptyMap(); private set
    @Volatile var tried = false; private set

    /** [read] returns the text of an asset file, e.g. "towner.json". */
    fun load(read: (String) -> String) {
        val out = HashMap<String, Car>()
        for (n in NAMES) {
            try {
                val json = read("$n.json")
                val len = Regex("\"len\"\\s*:\\s*([\\d.]+)").find(json)?.groupValues?.get(1)?.toFloat() ?: 4f
                val m = DroneModel.parse(json, edgeCos = 0.643f)   // outline only at sharp (50°+) creases
                var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                for (i in m.body.indices step 10) { minY = minOf(minY, m.body[i + 1]); maxY = maxOf(maxY, m.body[i + 1]) }
                fun place(a: FloatArray, stride: Int) = a.copyOf().also {
                    for (i in it.indices step stride) { it[i] *= len; it[i + 1] = (it[i + 1] - minY) * len; it[i + 2] *= len }
                }
                out[n] = Car(n, place(m.body, LowPolyMeshBuilder.FLOATS_PER_VERTEX), place(m.bodyEdges, LowPolyMeshBuilder.FLOATS_PER_VERTEX),
                    len, (maxY - minY) * len)
            } catch (_: Exception) {}
        }
        cars = out
        tried = true
    }

    /** Neon copy for the holo level: dark green body, lights keep their glow, outline in neon green. */
    fun holo(c: Car, fill: Int, line: Int): Pair<FloatArray, FloatArray> {
        fun rgb(v: Int) = floatArrayOf((v shr 16 and 255) / 255f, (v shr 8 and 255) / 255f, (v and 255) / 255f)
        val f = rgb(fill); val l = rgb(line)
        val tris = c.tris.copyOf()
        for (i in tris.indices step 10) if (tris[i + 9] < 0.5f) { tris[i + 6] = f[0]; tris[i + 7] = f[1]; tris[i + 8] = f[2] }
        val edges = c.edges.copyOf()
        for (i in edges.indices step 10) { edges[i + 6] = l[0]; edges[i + 7] = l[1]; edges[i + 8] = l[2] }
        return tris to edges
    }
}
