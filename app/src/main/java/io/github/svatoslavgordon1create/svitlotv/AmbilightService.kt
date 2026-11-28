package io.github.svatoslavgordon1create.svitlotv

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Watches the TV picture (MediaProjection, tiny 96×54 copy) and paints the sticks:
 * left stick = left edge of the picture, right stick = right edge.
 * "4DX": a sudden jump in brightness (explosion, lightning, flash) gives a hard white-hot flash.
 */
class AmbilightService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var wake: PowerManager.WakeLock? = null

    private val cur = Array(2) { FloatArray(3) }   // smoothed colour per stick
    private var avgLuma = 0f                       // slow average brightness of the picture
    private var flash = 0f                         // 4DX flash strength, decays
    private var lastFrame = 0L
    private var darkSince = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopAll(); return START_NOT_STICKY }
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }

        // Android 10+ requires the foreground notification before the capture starts
        val n = notification("Ambilight працює")
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIF_ID, n)

        Settings.load(this)
        Sticks.init(this)
        if (Sticks.readyCount() == 0 && Sticks.hasSaved()) Sticks.connectSaved()
        startCapture(code, data)
        running = true
        return START_NOT_STICKY
    }

    private fun startCapture(code: Int, data: Intent) {
        stopCapture()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return }
        projection = mp
        val t = HandlerThread("svitlo-capture").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { h.post { stopAll() } }
        }, h)

        val w = 96
        val hgt = 54
        val r = ImageReader.newInstance(w, hgt, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ ir ->
            val img = try { ir.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try { onFrame(img) } catch (_: Exception) {} finally { img.close() }
        }, h)
        display = mp.createVirtualDisplay("svitlo-ambilight", w, hgt, 60,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (wake == null) wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:tv").apply {
            setReferenceCounted(false); acquire()
        }
    }

    private fun onFrame(img: android.media.Image) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrame < 28) return          // ~35 updates per second is plenty
        val dt = if (lastFrame == 0L) 0.03f else min(0.2f, (now - lastFrame) / 1000f)
        lastFrame = now

        val plane = img.planes[0]
        val buf = plane.buffer
        val ps = plane.pixelStride
        val rs = plane.rowStride
        val w = img.width
        val h = img.height
        val edgeW = max(4, w * Settings.edge / 100)

        val acc = Array(2) { DoubleArray(4) }
        var lumaSum = 0.0
        for (y in 0 until h) {
            val row = y * rs
            for (x in 0 until w) {
                val o = row + x * ps
                val r = buf.get(o).toInt() and 255
                val g = buf.get(o + 1).toInt() and 255
                val b = buf.get(o + 2).toInt() and 255
                val l = 0.299 * r + 0.587 * g + 0.114 * b
                lumaSum += l
                val side = when { x < edgeW -> 0; x >= w - edgeW -> 1; else -> -1 }
                if (side >= 0) {
                    // bright and saturated pixels matter more than grey ones
                    val sat = (max(r, max(g, b)) - min(r, min(g, b))).toDouble()
                    val weight = 1.0 + l / 64.0 + sat / 48.0
                    val a = acc[side]
                    a[0] += r * weight; a[1] += g * weight; a[2] += b * weight; a[3] += weight
                }
            }
        }
        val luma = (lumaSum / (w * h)).toFloat()

        // protected video (Netflix etc.) arrives as pure black: say so in the notification
        if (luma < 1.5f) {
            if (darkSince == 0L) darkSince = now
            else if (now - darkSince > 6000 && now - darkSince < 6100) updateNotification("Екран чорний: можливо, цей сервіс захищений від захоплення")
        } else if (darkSince != 0L) {
            if (now - darkSince > 6000) updateNotification("Ambilight працює")
            darkSince = 0L
        }

        // 4DX: a sudden jump above the recent average = flash
        if (Settings.fx4d > 0) {
            val jump = luma - avgLuma
            val threshold = if (Settings.fx4d == 2) 28f else 42f
            if (jump > threshold && luma > 70f) flash = min(1f, flash + (jump - threshold) / 60f + 0.55f)
        }
        avgLuma += (luma - avgLuma) * min(1f, dt * 2.5f)
        flash = max(0f, flash - dt * (if (Settings.fx4d == 2) 2.2f else 3.2f))

        val satBoost = when (Settings.saturation) { 0 -> 1.15f; 2 -> 2.0f; else -> 1.6f }
        val follow = when (Settings.smoothing) { 0 -> 0.75f; 2 -> 0.18f; else -> 0.4f }
        val bright = Settings.brightness / 100f

        for (side in 0..1) {
            val a = acc[side]
            var r = (a[0] / a[3]).toFloat()
            var g = (a[1] / a[3]).toFloat()
            var b = (a[2] / a[3]).toFloat()
            val m = (r + g + b) / 3f
            r = clamp(m + (r - m) * satBoost); g = clamp(m + (g - m) * satBoost); b = clamp(m + (b - m) * satBoost)
            if (max(r, max(g, b)) < 10f) { r = 0f; g = 0f; b = 0f }   // dark scenes switch the sticks off

            // fast attack, smooth release: bright moments react at once, fades stay soft
            val c = cur[side]
            val target = floatArrayOf(r, g, b)
            for (k in 0..2) {
                val f = if (target[k] > c[k]) min(1f, follow * 1.8f) else follow
                c[k] += (target[k] - c[k]) * f
            }
            var outR = c[0]; var outG = c[1]; var outB = c[2]
            if (flash > 0f) {   // white-hot flash, slightly warm
                outR += (255f - outR) * flash; outG += (235f - outG) * flash; outB += (200f - outB) * flash
            }
            val k = if (flash > 0f) max(bright, flash) else bright
            Sticks.setColor(side, gamma(outR * k), gamma(outG * k), gamma(outB * k))
        }
    }

    private fun clamp(v: Float) = min(255f, max(0f, v))
    private fun gamma(v: Float) = (255.0 * (clamp(v) / 255.0).pow(1.6)).toInt()

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ambilight", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, AmbilightService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Світло ТВ")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Зупинити", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
        status = text
    }

    private fun stopCapture() {
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        display = null; reader = null; projection = null
        thread?.quitSafely(); thread = null
    }

    private fun stopAll() {
        running = false
        stopCapture()
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        stopCapture()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "ambilight"
        private const val NOTIF_ID = 7
        @Volatile var running = false
        @Volatile var status = ""
    }
}
