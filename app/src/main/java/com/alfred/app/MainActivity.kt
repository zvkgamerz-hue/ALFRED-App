package com.alfred.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Base64
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private val APP_URL = "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app"

    private lateinit var webView: WebView
    private var mediaPlayer: MediaPlayer? = null
    private var activeTempWav: File? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val audioLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isForeground: Boolean = true

    @Volatile
    private var speechAllowed: Boolean = false

    private val REQUIRED_PERMS = mutableListOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.CALL_PHONE
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNeededPermissions()

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true

        // पुराना कैश्ड वेब कोड हटाकर हमेशा नया वर्शन लोड करें
        webView.clearCache(true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url.isNullOrBlank()) return false
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (_: Exception) {
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    request.grant(request.resources)
                }
            }
        }

        webView.addJavascriptInterface(AlfredBridge(), "Android")
        webView.loadUrl(APP_URL)
    }

    private fun requestNeededPermissions() {
        val missing = REQUIRED_PERMS.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        webView.resumeTimers()
        webView.evaluateJavascript("window.__alfredOnAppResume && window.__alfredOnAppResume();", null)
    }

    override fun onPause() {
        isForeground = false
        super.onPause()
        // Vivo WebView बैकग्राउंड में JS टाइमर रोकता है — super.onPause() के तुरंत बाद दोबारा चालू रखें
        webView.resumeTimers()
        mainHandler.postDelayed({ webView.resumeTimers() }, 250L)
    }

    override fun onDestroy() {
        stopPlaybackInternal()
        super.onDestroy()
    }

    private fun acquirePlayWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alfred:tts_lock")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(25_000L)
            }
        } catch (_: Exception) {}
    }

    private fun releasePlayWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
    }

    private fun requestDuckAudioFocus(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {}
    }

    private fun abandonAudioFocus(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
    }

    private fun stopPlaybackInternal() {
        synchronized(audioLock) {
            try {
                mediaPlayer?.setOnPreparedListener(null)
                mediaPlayer?.setOnCompletionListener(null)
                mediaPlayer?.setOnErrorListener(null)
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.stop()
                }
            } catch (_: Exception) {}
            try {
                mediaPlayer?.release()
            } catch (_: Exception) {}
            mediaPlayer = null
            try {
                activeTempWav?.delete()
            } catch (_: Exception) {}
            activeTempWav = null
        }
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        abandonAudioFocus(am)
        releasePlayWakeLock()
    }

    private fun notifyNativeAudioDone() {
        runOnUiThread {
            webView.evaluateJavascript(
                "window.__alfredOnNativeAudioDone && window.__alfredOnNativeAudioDone();",
                null
            )
        }
    }

    inner class AlfredBridge {

        @JavascriptInterface
        fun isAppInForeground(): Boolean = isForeground

        @JavascriptInterface
        fun setSpeechAllowed(allowed: Boolean) {
            speechAllowed = allowed
            if (!allowed) {
                stopPlaybackInternal()
                notifyNativeAudioDone()
            }
        }

        @JavascriptInterface
        fun setBackgroundMic(enabled: Boolean) {
            speechAllowed = enabled
            val svcIntent = Intent(this@MainActivity, AlfredMicService::class.java)
            if (enabled) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(svcIntent)
                    } else {
                        startService(svcIntent)
                    }
                } catch (_: Exception) {}
            } else {
                stopPlaybackInternal()
                notifyNativeAudioDone()
                try {
                    stopService(svcIntent)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun stopNativeAudio() {
            stopPlaybackInternal()
        }

        @JavascriptInterface
        fun playBase64Wav(base64Wav: String): Boolean {
            // माइक बंद है तो बैकग्राउंड में बिल्कुल नहीं बोलेगा
            if (!speechAllowed || base64Wav.isBlank()) {
                return false
            }
            return try {
                stopPlaybackInternal()
                acquirePlayWakeLock()

                val bytes = Base64.decode(base64Wav, Base64.DEFAULT)
                val tempFile = File(cacheDir, "alfred_reply_${System.currentTimeMillis()}.wav")
                FileOutputStream(tempFile).use { it.write(bytes) }

                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                requestDuckAudioFocus(am)

                val mp = MediaPlayer()
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                mp.setAudioAttributes(attrs)
                mp.setWakeMode(this@MainActivity, PowerManager.PARTIAL_WAKE_LOCK)
                mp.setVolume(1.0f, 1.0f)

                // absolutePath + JavaBridge बैकग्राउंड थ्रेड पर सीधा prepare() — Vivo पर कभी चुप नहीं होगा
                mp.setDataSource(tempFile.absolutePath)
                mp.prepare()

                if (!speechAllowed) {
                    mp.release()
                    tempFile.delete()
                    abandonAudioFocus(am)
                    releasePlayWakeLock()
                    return false
                }

                mp.setOnCompletionListener {
                    stopPlaybackInternal()
                    notifyNativeAudioDone()
                }
                mp.setOnErrorListener { _, _, _ ->
                    stopPlaybackInternal()
                    notifyNativeAudioDone()
                    true
                }

                synchronized(audioLock) {
                    activeTempWav = tempFile
                    mediaPlayer = mp
                }
                mp.start()
                true
            } catch (_: Exception) {
                stopPlaybackInternal()
                notifyNativeAudioDone()
                false
            }
        }

        @JavascriptInterface
        fun openApp(appName: String, url: String, pkg: String) {
            try {
                if (pkg.isNotBlank()) {
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                }
                if (url.isNotBlank()) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun openAppSmart(appName: String, pkg: String, deepLink: String, webUrl: String, query: String) {
            try {
                if (deepLink.isNotBlank()) {
                    try {
                        val dlIntent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink))
                        if (pkg.isNotBlank()) dlIntent.setPackage(pkg)
                        dlIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(dlIntent)
                        return
                    } catch (_: Exception) {}
                }
                if (pkg.isNotBlank()) {
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                }
                if (webUrl.isNotBlank()) {
                    val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl))
                    viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(viewIntent)
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun isAppInstalled(pkg: String): Boolean {
            return try {
                packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun isAccessibilityEnabled(): Boolean {
            return AlfredAccessibilityService.instance != null
        }

        @JavascriptInterface
        fun openAccessibilitySettings() {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun performAction(action: String, extra: String): Boolean {
            val svc = AlfredAccessibilityService.instance ?: return false
            return svc.performCommand(action)
        }

        @JavascriptInterface
        fun sendMessage(appName: String, pkg: String, recipient: String, message: String, phone: String): Boolean {
            val svc = AlfredAccessibilityService.instance ?: return false
            return svc.sendMessageInApp(pkg, recipient, message, phone)
        }

        @JavascriptInterface
        fun readScreenText(): String {
            return AlfredAccessibilityService.instance?.readVisibleScreenText() ?: ""
        }

        @JavascriptInterface
        fun setAlarm(hour: Int, minute: Int, label: String) {
            try {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "ALFRED Alarm" })
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun dismissAlarm() {
            try {
                val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun setReminder(text: String, timeMs: Long) {
            try {
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(this@MainActivity, AlfredReminderReceiver::class.java).apply {
                    putExtra("reminder_text", text)
                }
                val reqCode = (timeMs % Int.MAX_VALUE).toInt()
                val pi = PendingIntent.getBroadcast(
                    this@MainActivity,
                    reqCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timeMs, pi)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun makeCall(phone: String, name: String) {
            try {
                val clean = phone.replace(Regex("[^0-9+]"), "")
                if (clean.isBlank()) return
                val action = if (ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.CALL_PHONE
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    Intent.ACTION_CALL
                } else {
                    Intent.ACTION_DIAL
                }
                val intent = Intent(action, Uri.parse("tel:$clean"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun callByName(name: String) {}

        @JavascriptInterface
        fun callAction(action: String): Boolean {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            return try {
                when (action) {
                    "speaker" -> {
                        am.isSpeakerphoneOn = true
                        true
                    }
                    "answer", "end" -> {
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK))
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HEADSETHOOK))
                        true
                    }
                    else -> false
                }
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun setFlashlight(turnOn: Boolean) {
            try {
                val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = cm.cameraIdList.firstOrNull() ?: return
                cm.setTorchMode(camId, turnOn)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun setHotspot(enable: Boolean) {
            try {
                val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun lockScreen() {
            AlfredAccessibilityService.instance?.lockDevice()
        }

        @JavascriptInterface
        fun bringToFront() {
            try {
                val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun getBatteryLevel(): Int {
            return try {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            } catch (_: Exception) {
                -1
            }
        }

        @JavascriptInterface
        fun getNetworkStatus(): String {
            return try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val net = cm.activeNetwork ?: return "offline"
                val caps = cm.getNetworkCapabilities(net) ?: return "offline"
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                    else -> "online"
                }
            } catch (_: Exception) {
                "unknown"
            }
        }

        @JavascriptInterface
        fun adjustVolume(direction: String): Boolean {
            return try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = if (direction == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
