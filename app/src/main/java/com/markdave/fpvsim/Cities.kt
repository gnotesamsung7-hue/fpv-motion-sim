package com.markdave.fpvsim

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real places built from OpenStreetMap with the osm-city-builder skill (models/city/osm_city.py):
 * buildings at their mapped heights, roads, parks, water and trees, plus box colliders.
 * File: assets/<name>.fpvsim.bin (format FPVC v2, see osm_city.py write_fpvsim). Map data © OpenStreetMap contributors (ODbL).
 */
object CityModels {
    class City(val mesh: FloatArray, val colliders: List<Aabb>, val info: String)

    @Volatile var qcCircle: City? = null; private set
    @Volatile var qcShrine: City? = null; private set     // Blender model: Quezon Memorial Shrine, plaza and QC sign
    @Volatile var qcCityHall: City? = null; private set   // our model: Quezon City Hall (models/city/make_qc_cityhall.py)
    @Volatile var qcTrees: City? = null; private set      // Quezon City trees, full (near the camera)
    @Volatile var qcTreesFar: City? = null; private set   // the same trees, simple (far tiles)
    @Volatile var qcPark: City? = null; private set       // our models: lampposts, hedges, lights, stalls, plaza (make_qc_park.py)

    // Death Star stage (models/deathstar): the station from Mark's STL, 1 km across, and its surface radius map;
    // ships from his STL files at real size, nose toward -Z, centred (make_ships.py)
    @Volatile var deathStar: City? = null; private set
    @Volatile var deathStarR: RadiusMap? = null; private set
    @Volatile var deathStarBand: RadiusMap? = null; private set     // fine map of the trench band
    @Volatile var ships: Map<String, City> = emptyMap(); private set
    val SHIP_NAMES = listOf("falcon", "xwing", "tie", "delorean")

    fun load(read: (String) -> ByteArray) {
        qcCircle = try { parse(read("qc_circle.fpvsim.bin")) } catch (_: Exception) { null }
        qcShrine = try { parse(read("qc_shrine.fpvsim.bin")) } catch (_: Exception) { null }
        qcCityHall = try { parse(read("qc_cityhall.fpvsim.bin")) } catch (_: Exception) { null }
        qcPark = try { parse(read("qc_park.fpvsim.bin")) } catch (_: Exception) { null }
        qcTrees = try { parse(read("qc_circle_trees.fpvsim.bin")) } catch (_: Exception) { null }
        qcTreesFar = try { parse(read("qc_circle_trees_far.fpvsim.bin")) } catch (_: Exception) { null }
        deathStar = try { parse(read("deathstar.fpvsim.bin")) } catch (_: Exception) { null }
        deathStarR = try { radiusMap(read("deathstar_r.bin")) } catch (_: Exception) { null }
        deathStarBand = try { radiusMap(read("deathstar_band.bin")) } catch (_: Exception) { null }
        val sh = HashMap<String, City>()
        for (n in SHIP_NAMES) try { sh[n] = parse(read("ship_$n.fpvsim.bin")) } catch (_: Exception) {}
        ships = sh
    }

    fun radiusMap(bytes: ByteArray): RadiusMap {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.get().toInt() == 'F'.code && b.get().toInt() == 'P'.code && b.get().toInt() == 'V'.code) { "not a radius map" }
        val kind = b.get().toInt()      // 'R' whole sphere, 'B' band with its first latitude
        require(kind == 'R'.code || kind == 'B'.code) { "not a radius map" }
        val cols = b.short.toInt() and 0xFFFF; val rows = b.short.toInt() and 0xFFFF; val step = b.float
        val lat0 = if (kind == 'B'.code) b.float else -90f
        val r = ShortArray(cols * rows); b.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(r)
        return RadiusMap(cols, rows, step, r, lat0)
    }

    /** A road's centre line saved by osm_city.py --paths (driving direction for one-way roads), and its lane count. */
    fun path(c: City, name: String): Pair<List<FloatArray>, Int>? {
        val i = c.info.indexOf("\"$name\":{"); if (i < 0) return null
        val obj = c.info.substring(i, c.info.indexOf("]]}", i) + 3)
        val lanes = Regex("\"lanes\":(\\d+)").find(obj)?.groupValues?.get(1)?.toInt() ?: 2
        val nums = Regex("-?\\d+(\\.\\d+)?").findAll(obj.substring(obj.indexOf("\"points\""))).map { it.value.toFloat() }.toList()
        return List(nums.size / 2) { floatArrayOf(nums[it * 2], nums[it * 2 + 1]) } to lanes
    }

    /** Triangles per object in a file of same-sized objects (the trees files), from its info; 0 if not given. */
    fun groupTris(c: City): Int = Regex("\"group_tris\":(\\d+)").find(c.info)?.groupValues?.get(1)?.toInt() ?: 0

    /** Copy of a model's vertices and colliders moved to (dx, dz) on the ground. */
    fun placed(c: City, dx: Float, dz: Float): City {
        val m = c.mesh.copyOf()
        for (i in m.indices step 10) { m[i] += dx; m[i + 2] += dz }
        return City(m, c.colliders.map { Aabb(it.minX + dx, it.minY, it.minZ + dz, it.maxX + dx, it.maxY, it.maxZ + dz) }, c.info)
    }

    fun parse(bytes: ByteArray): City {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.get().toInt() == 'F'.code && b.get().toInt() == 'P'.code && b.get().toInt() == 'V'.code && b.get().toInt() == 'C'.code) { "not a city file" }
        require(b.int == 2) { "unknown city file version" }
        val nv = b.int; val nc = b.int; val nj = b.int
        val mesh = FloatArray(nv * 10)
        for (i in 0 until nv) {
            val o = i * 10
            mesh[o] = b.float; mesh[o + 1] = b.float; mesh[o + 2] = b.float
            mesh[o + 3] = b.get() / 127f; mesh[o + 4] = b.get() / 127f; mesh[o + 5] = b.get() / 127f
            mesh[o + 6] = (b.get().toInt() and 255) / 255f; mesh[o + 7] = (b.get().toInt() and 255) / 255f; mesh[o + 8] = (b.get().toInt() and 255) / 255f
            mesh[o + 9] = (b.get().toInt() and 255).toFloat(); b.get()
        }
        val cols = ArrayList<Aabb>(nc)
        repeat(nc) { cols.add(Aabb(b.float, b.float, b.float, b.float, b.float, b.float)) }
        val js = ByteArray(nj); b.get(js)
        return City(mesh, cols, String(js, Charsets.UTF_8))
    }
}
