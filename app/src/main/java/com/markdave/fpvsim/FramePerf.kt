package com.markdave.fpvsim

import java.util.Arrays

/**
 * Frame-time numbers for the performance overlay (phone: Settings > Performance overlay; laptop: F3).
 * Records how long each frame took (screen to screen), how much of it was the CPU (flight + traffic, then
 * drawing commands), and how much 3D was sent to the graphics chip. Frame time minus CPU time is roughly the
 * graphics chip and waiting for the screen. Allocation-free while flying.
 */
object FramePerf {
    private val intervals = FloatArray(240)            // last 240 frame times (ms)
    private val sorted = FloatArray(240)
    private var count = 0; private var idx = 0
    private val hitchAt = LongArray(128); private var hitchIdx = 0   // when frames over 33 ms happened
    private var simNs = 0L; private var drawNs = 0L; private var frames = 0
    private var lastReport = 0L
    var verts = 0; var draws = 0                       // counted by GpuMesh.draw, reset every frame
    private var lastVerts = 0; private var lastDraws = 0
    @Volatile var text = ""; private set               // two lines, refreshed twice a second

    /** Call once per frame with the time since the last frame. */
    fun frame(intervalNs: Long, nowNs: Long) {
        if (intervalNs <= 0L) return
        val ms = intervalNs / 1e6f
        intervals[idx] = ms; idx = (idx + 1) % intervals.size; if (count < intervals.size) count++
        if (ms > 33.4f) { hitchAt[hitchIdx] = nowNs; hitchIdx = (hitchIdx + 1) % hitchAt.size }
        lastVerts = verts; lastDraws = draws; verts = 0; draws = 0
        frames++
        if (nowNs - lastReport < 500_000_000L) return
        lastReport = nowNs
        System.arraycopy(intervals, 0, sorted, 0, count); Arrays.sort(sorted, 0, count)
        var sum = 0f; for (i in 0 until count) sum += sorted[i]
        val avg = sum / count; val p95 = sorted[((count - 1) * 0.95f).toInt()]; val max = sorted[count - 1]
        var hitches = 0; for (t in hitchAt) if (t != 0L && nowNs - t < 10_000_000_000L) hitches++
        val sim = simNs / 1e6f / frames; val draw = drawNs / 1e6f / frames
        simNs = 0L; drawNs = 0L; frames = 0
        text = "FRAME %.1f ms  p95 %.1f  max %.0f  hitches %d/10s\nCPU flight %.2f ms  draw %.2f ms  · %dk verts  %d draws"
            .format(avg, p95, max, hitches, sim, draw, lastVerts / 1000, lastDraws)
    }

    fun addSim(ns: Long) { simNs += ns }
    fun addDraw(ns: Long) { drawNs += ns }
}
