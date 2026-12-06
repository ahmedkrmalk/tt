package com.wardiyati.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

class AlarmService : Service() {
    companion object {
        const val ACTION_START_ALERT = "com.wardiyati.pro.START_ALERT"
        const val ACTION_STOP_ALERT = "com.wardiyati.pro.STOP_ALERT"
        private const val NOTIF_ID_UNIFIED = 7001
        private const val MAX_ALERT_DURATION_MS = 120_000L
    }

    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val handler = Handler(Looper.getMainLooper())
    private val synthRunning = AtomicBoolean(false)
    private var lastTriggerId: String? = null
    private var lastTriggerAt: Long = 0L

    private val hardStopRunnable = Runnable {
        stopCurrentAlertAndService()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALERT) {
            stopCurrentAlertAndService()
            return START_NOT_STICKY
        }

        val alertId = intent?.getStringExtra("alert_id") ?: "default_alert"
        val title = intent?.getStringExtra("alert_title") ?: "تنبيه الورديات برو"
        val kind = intent?.getStringExtra("alert_kind") ?: "shift"
        val mode = intent?.getStringExtra("alert_mode") ?: "both"

        val now = System.currentTimeMillis()
        if (alertId == lastTriggerId && (now - lastTriggerAt) < 4_000L) {
            return START_NOT_STICKY
        }
        lastTriggerId = alertId
        lastTriggerAt = now

        // Strictly clear any previous sound/vibration/timer before starting new alert (zero overlap)
        handler.removeCallbacks(hardStopRunnable)
        stopMediaAndVibrationOnly()

        val unifiedNotif = buildUnifiedNotification(title, kind)
        startForeground(NOTIF_ID_UNIFIED, unifiedNotif)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID_UNIFIED, unifiedNotif)

        val isNotifyOnly = (mode == "notify" || kind == "prePrayer")
        val playSound = !isNotifyOnly && (mode == "both" || mode == "sound" || kind == "adhan" || kind == "salawat" || kind == "break" || kind == "shift")
        val playVibrate = !isNotifyOnly && (mode == "both" || mode == "vibrate")

        if (playVibrate) {
            startVibrationCycle()
        }

        if (playSound) {
            requestExclusiveAudioFocus()
            playDedicatedSound(kind)
        }

        handler.postDelayed(hardStopRunnable, MAX_ALERT_DURATION_MS)
        return START_NOT_STICKY
    }

    private fun requestExclusiveAudioFocus() {
        try {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseAudioFocus() {
        try {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    private fun playDedicatedSound(kind: String) {
        when (kind) {
            "salawat" -> {
                val resId = findRawRes("salawat")
                if (resId != 0 && startMediaPlayer(resId, AudioAttributes.USAGE_NOTIFICATION, loop = false)) {
                    return
                }
                playPatternTone(listOf(523.25 to 260, 659.25 to 260, 783.99 to 420), loop = false)
            }
            "adhan" -> {
                val resId = findRawRes("adhan")
                if (resId != 0 && startMediaPlayer(resId, AudioAttributes.USAGE_ALARM, loop = false)) {
                    return
                }
                playPatternTone(listOf(440.0 to 320, 554.37 to 320, 659.25 to 450, 587.33 to 380), loop = false)
            }
            "break" -> {
                val resId = findRawRes("break_tone")
                if (resId != 0 && startMediaPlayer(resId, AudioAttributes.USAGE_ALARM, loop = true)) {
                    return
                }
                playPatternTone(listOf(659.25 to 200, 880.0 to 200, 659.25 to 200, 0.0 to 450), loop = true)
            }
            else -> {
                val resId = findRawRes("shift_tone")
                if (resId != 0 && startMediaPlayer(resId, AudioAttributes.USAGE_ALARM, loop = true)) {
                    return
                }
                playPatternTone(listOf(783.99 to 220, 987.77 to 220, 783.99 to 220, 0.0 to 500), loop = true)
            }
        }
    }

    private fun findRawRes(name: String): Int {
        return try {
            resources.getIdentifier(name, "raw", packageName)
        } catch (_: Exception) {
            0
        }
    }

    private fun startMediaPlayer(resId: Int, usage: Int, loop: Boolean): Boolean {
        return try {
            val mp = MediaPlayer.create(this, resId) ?: return false
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.isLooping = loop
            mp.setOnCompletionListener {
                if (!loop) {
                    stopCurrentAlertAndService()
                }
            }
            mp.start()
            mediaPlayer = mp
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun playPatternTone(notes: List<Pair<Double, Int>>, loop: Boolean) {
        synthRunning.set(true)
        Thread {
            try {
                val sampleRate = 22050
                do {
                    for ((freq, ms) in notes) {
                        if (!synthRunning.get()) break
                        val nSamples = (sampleRate * ms / 1000.0).toInt().coerceAtLeast(1)
                        val pcm = ShortArray(nSamples)
                        for (i in 0 until nSamples) {
                            val env = (1.0 - (i.toDouble() / nSamples)).coerceIn(0.0, 1.0)
                            val valSample = if (freq > 0.0) {
                                sin(2.0 * PI * freq * i / sampleRate) * env * 0.32
                            } else {
                                0.0
                            }
                            pcm[i] = (valSample * Short.MAX_VALUE).toInt().toShort()
                        }
                        val track = AudioTrack.Builder()
                            .setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ALARM)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                    .build()
                            )
                            .setAudioFormat(
                                AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(sampleRate)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build()
                            )
                            .setBufferSizeInBytes(pcm.size * 2)
                            .setTransferMode(AudioTrack.MODE_STATIC)
                            .build()
                        track.write(pcm, 0, pcm.size)
                        track.play()
                        Thread.sleep(ms.toLong())
                        track.stop()
                        track.release()
                    }
                } while (loop && synthRunning.get())
            } catch (_: Exception) {
            } finally {
                if (!loop && synthRunning.get()) {
                    handler.post { stopCurrentAlertAndService() }
                }
            }
        }.start()
    }

    private fun startVibrationCycle() {
        try {
            val pattern = longArrayOf(0, 450, 300, 450, 900)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern, 0)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun stopMediaAndVibrationOnly() {
        synthRunning.set(false)
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        releaseAudioFocus()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.cancel()
            } else {
                @Suppress("DEPRECATION")
                val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                vib.cancel()
            }
        } catch (_: Exception) {
        }
    }

    private fun stopCurrentAlertAndService() {
        handler.removeCallbacks(hardStopRunnable)
        stopMediaAndVibrationOnly()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun buildUnifiedNotification(title: String, kind: String): Notification {
        val channelId = if (kind == "adhan" || kind == "salawat" || kind == "prePrayer") {
            getString(R.string.chan_prayer_id)
        } else {
            getString(R.string.chan_alarm_id)
        }

        val stopIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_STOP_ALERT
        }
        val stopPi = PendingIntent.getService(
            this,
            901,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            902,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val ongoing = (kind == "shift" || kind == "break")
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "إيقاف التنبيه", stopPi)
            .build()
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val alarmCh = NotificationChannel(
            getString(R.string.chan_alarm_id),
            getString(R.string.chan_alarm_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableVibration(true)
        }

        val prayerCh = NotificationChannel(
            getString(R.string.chan_prayer_id),
            getString(R.string.chan_prayer_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableVibration(true)
        }

        val svcCh = NotificationChannel(
            getString(R.string.chan_service_id),
            getString(R.string.chan_service_name),
            NotificationManager.IMPORTANCE_LOW
        )

        nm.createNotificationChannels(listOf(alarmCh, prayerCh, svcCh))
    }

    override fun onDestroy() {
        handler.removeCallbacks(hardStopRunnable)
        stopMediaAndVibrationOnly()
        super.onDestroy()
    }
}
