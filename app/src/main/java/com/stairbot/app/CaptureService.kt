package com.stairbot.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager

/** 캡처된 한 프레임 (RGBA_8888). */
class Frame(
    val width: Int, val height: Int,
    private val buf: ByteArray, private val rowStride: Int, private val pixelStride: Int
) {
    fun rgb(x: Int, y: Int): Int {
        val i = y * rowStride + x * pixelStride
        val r = buf[i].toInt() and 0xff
        val g = buf[i + 1].toInt() and 0xff
        val b = buf[i + 2].toInt() and 0xff
        return (r shl 16) or (g shl 8) or b
    }
    fun inBounds(x: Int, y: Int) = x in 0 until width && y in 0 until height
}

/** MediaProjection으로 화면을 계속 받아 두는 포그라운드 서비스. */
class CaptureService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        @Volatile var instance: CaptureService? = null
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    private val lock = Object()
    private var pending: Image? = null
    @Volatile var seq = 0L
        private set
    private var bytes = ByteArray(0)
    private var lastFrame: Frame? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) {
            stopSelf(); return START_NOT_STICKY
        }
        if (projection == null) startProjection(code, data)
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("capture", "화면 캡처", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "capture")
            .setContentTitle("계단봇 화면 분석 중")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun startProjection(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return }
        projection = mp

        val ht = HandlerThread("capture").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { cleanup(); stopSelf() }
        }, handler)

        val (w, h, dpi) = screenSize()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = try { rd.acquireLatestImage() } catch (e: IllegalStateException) { null }
                ?: return@setOnImageAvailableListener
            synchronized(lock) {
                pending?.close()
                pending = img
                seq++
                lock.notifyAll()
            }
        }, handler)
        reader = r

        virtualDisplay = mp.createVirtualDisplay(
            "stairbot", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, handler
        )
        instance = this
    }

    private fun screenSize(): Triple<Int, Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dpi = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Triple(b.width(), b.height(), dpi)
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            Triple(m.widthPixels, m.heightPixels, dpi)
        }
    }

    /**
     * 가장 최신 프레임을 돌려준다.
     * afterSeq 보다 새로운 프레임이 올 때까지 최대 waitMs 동안 기다린다
     * (화면이 안 바뀌면 새 프레임이 안 오므로 그때는 마지막 프레임을 쓴다).
     */
    fun grab(afterSeq: Long = -1, waitMs: Long = 0): Frame? {
        synchronized(lock) {
            val deadline = SystemClock.uptimeMillis() + waitMs
            while (seq <= afterSeq) {
                val left = deadline - SystemClock.uptimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
            val img = pending
            if (img != null) {
                pending = null
                try {
                    val plane = img.planes[0]
                    val bb = plane.buffer
                    bb.rewind()
                    val size = bb.remaining()
                    if (bytes.size != size) bytes = ByteArray(size)
                    bb.get(bytes)
                    lastFrame = Frame(img.width, img.height, bytes, plane.rowStride, plane.pixelStride)
                } finally {
                    img.close()
                }
            }
            return lastFrame
        }
    }

    private fun cleanup() {
        instance = null
        virtualDisplay?.release(); virtualDisplay = null
        synchronized(lock) { pending?.close(); pending = null }
        reader?.close(); reader = null
        thread?.quitSafely(); thread = null
    }

    override fun onDestroy() {
        cleanup()
        projection?.stop(); projection = null
        super.onDestroy()
    }
}
