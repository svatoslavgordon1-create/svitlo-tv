package io.github.svatoslavgordon1create.svitlotv

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlin.math.pow

/** Plays the AI-picked mood on the sticks in the background (~30 frames per second). */
class MoodService : Service() {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var wake: PowerManager.WakeLock? = null
    private var start = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopAll(); return START_NOT_STICKY }
        val m = current ?: run { stopSelf(); return START_NOT_STICKY }

        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Світло за настроєм", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, MoodService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle("Світло ТВ: ${m.name}")
            .setContentText(m.explanation)
            .setOngoing(true).setContentIntent(open).addAction(0, "Зупинити", stop).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIF_ID, n)

        Sticks.init(this)
        if (Sticks.readyCount() == 0 && Sticks.hasSaved()) Sticks.connectSaved()
        if (wake == null) wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "svitlo:mood").apply { setReferenceCounted(false); acquire() }

        start = SystemClock.elapsedRealtime()   // a new scenario starts from its beginning
        if (thread == null) {
            val t = HandlerThread("svitlo-mood").also { it.start() }
            thread = t
            handler = Handler(t.looper)
            handler?.post(frame)
        }
        running = true
        return START_STICKY
    }

    private val frame = object : Runnable {
        override fun run() {
            val m = current
            if (m != null) {
                val t = (SystemClock.elapsedRealtime() - start) / 1000.0
                val k = Settings.brightness / 100f
                for (i in 0..1) {
                    val c = ScenarioEngine.color(m, i, t)
                    Sticks.setColor(i, g(c[0] * k), g(c[1] * k), g(c[2] * k))
                }
            }
            handler?.postDelayed(this, 33)
        }
    }

    private fun g(v: Float): Int = (255.0 * (v.coerceIn(0f, 255f) / 255.0).pow(1.8)).toInt()

    private fun stopAll() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely(); thread = null; handler = null
        wake?.let { if (it.isHeld) it.release() }; wake = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "mood"
        private const val NOTIF_ID = 8
        @Volatile var current: Scenario? = null
        @Volatile var running = false
    }
}
