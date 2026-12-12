package com.markdave.fpvsim

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records the clean FPV camera feed (3D view, no OSD) to an MP4 at 1280x720 / 30 fps.
 * The scene is rendered a second time into the MediaRecorder's input surface on the GL thread.
 * Saved to Movies/Gabriel FPV Sim (Android 10+) or the app's Movies folder (Android 8-9).
 * All methods must be called on the GL thread.
 */
class FlightRecorder(private val context: Context) {
    val width = 1280
    val height = 720

    private var recorder: MediaRecorder? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var file: File? = null
    private var lastFrameNs = 0L
    private var frames = 0

    val isRecording get() = recorder != null

    /** Returns null on success, or an error message. */
    fun start(): String? {
        if (recorder != null) return null
        display = EGL14.eglGetCurrentDisplay()
        eglContext = EGL14.eglGetCurrentContext()
        if (eglContext == EGL14.EGL_NO_CONTEXT) return "No GL context"
        val id = IntArray(1)
        EGL14.eglQueryContext(display, eglContext, EGL14.EGL_CONFIG_ID, id, 0)
        val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, num, 0)
        val config = configs[0] ?: return "No EGL config for recording"

        val name = "FPVSim_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(width, height)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(10_000_000)
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Gabriel FPV Sim")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val u = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Cannot create video file")
                uri = u
                val fd = context.contentResolver.openFileDescriptor(u, "rw") ?: throw IllegalStateException("Cannot open video file")
                pfd = fd
                rec.setOutputFile(fd.fileDescriptor)
            } else {
                val dir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: context.filesDir
                val f = File(dir, name); file = f
                rec.setOutputFile(f.absolutePath)
            }
            rec.prepare()
            surface = EGL14.eglCreateWindowSurface(display, config, rec.surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (surface == EGL14.EGL_NO_SURFACE) throw IllegalStateException("Cannot create encoder surface")
            rec.start()
        } catch (e: Exception) {
            rec.release()
            cleanup(false)
            return "Recording failed: ${e.message}"
        }
        recorder = rec
        frames = 0
        lastFrameNs = 0L
        return null
    }

    /** Render one frame into the video (throttled to ~30 fps). render(width, height) draws the scene. */
    fun drawFrame(render: (Int, Int) -> Unit) {
        if (recorder == null) return
        val now = System.nanoTime()
        if (now - lastFrameNs < 32_000_000L) return
        lastFrameNs = now
        val prevDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val prevRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) return
        render(width, height)
        EGLExt.eglPresentationTimeANDROID(display, surface, now)
        EGL14.eglSwapBuffers(display, surface)
        frames++
        EGL14.eglMakeCurrent(display, prevDraw, prevRead, eglContext)
    }

    /** Stops and saves. Returns a message for the user. */
    fun stop(): String {
        val rec = recorder ?: return "Not recording"
        recorder = null
        var ok = frames > 0
        try { rec.stop() } catch (e: RuntimeException) { ok = false }
        rec.release()
        return cleanup(ok)
    }

    private fun cleanup(ok: Boolean): String {
        if (surface != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(display, surface); surface = EGL14.EGL_NO_SURFACE }
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        val msg: String
        val u = uri
        if (u != null) {
            if (ok) {
                context.contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                msg = "Saved to Movies/Gabriel FPV Sim"
            } else {
                context.contentResolver.delete(u, null, null)
                msg = "Recording was too short - nothing saved"
            }
        } else {
            val f = file
            msg = if (ok && f != null) "Saved: ${f.absolutePath}" else { f?.delete(); "Recording was too short - nothing saved" }
        }
        uri = null; file = null
        return msg
    }
}
