package com.alfred.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat

class AlfredMicService : Service() {

    companion object {
        private const val CHANNEL_ID = "alfred_mic_channel"
        private const val NOTIF_ID = 1001
        private val WAKE_WORDS = listOf(
            "hey alfred", "hay alfred", "hi alfred", "ok alfred", "okay alfred",
            "hello alfred", "hey alf", "ok alf",
            "हे अल्फ्रेड", "है अल्फ्रेड", "हाय अल्फ्रेड", "ओके अल्फ्रेड",
            "हे अल्फ़्रेड", "ओके अल्फ़्रेड", "हाय अल्फ़्रेड", "हेलो अल्फ्रेड"
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isRunning = false
    private var lastWakeTime = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action.orEmpty()
        if (action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try {
                startForeground(NOTIF_ID, notif)
            } catch (_: Exception) {}
        }

        acquireWakeLock()
        isRunning = true
        handler.postDelayed({ startListeningLoop() }, 350)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alfred:hotword_lock")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "ALFRED Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Listens for Hey ALFRED / OK ALFRED in background"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ALFRED सुन रहा है")
            .setContentText("बोलें: Hey ALFRED या OK ALFRED")
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startListeningLoop() {
        if (!isRunning) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            handler.postDelayed({ startListeningLoop() }, 4000)
            return
        }

        destroyRecognizer()
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    handleSpeechBundle(partialResults)
                }

                override fun onResults(results: Bundle?) {
                    handleSpeechBundle(results)
                    if (isRunning) {
                        handler.postDelayed({ startListeningLoop() }, 600)
                    }
                }

                override fun onError(error: Int) {
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1600L
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 5000L
                        else -> 900L
                    }
                    if (isRunning) {
                        handler.postDelayed({ startListeningLoop() }, delay)
                    }
                }
            })

            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            sr.startListening(recIntent)
        } catch (_: Exception) {
            handler.postDelayed({ startListeningLoop() }, 2000)
        }
    }

    private fun handleSpeechBundle(bundle: Bundle?) {
        val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        for (phrase in list) {
            val clean = phrase.lowercase().trim()
            if (WAKE_WORDS.any { clean.contains(it) }) {
                triggerWakeAlfred()
                break
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerWakeAlfred() {
        val now = System.currentTimeMillis()
        if (now - lastWakeTime < 4500L) return
        lastWakeTime = now

        // Wake the screen when locked
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val screenLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "alfred:screen_wake"
            )
            screenLock.acquire(4000L)
        } catch (_: Exception) {}

        // Bring ALFRED to front
        try {
            val launch = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(launch)
        } catch (_: Exception) {}

        // Pause hotword briefly so ALFRED WebView mic can listen without conflict
        destroyRecognizer()
        if (isRunning) {
            handler.postDelayed({ startListeningLoop() }, 6000L)
        }
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {}
        recognizer = null
    }
}
