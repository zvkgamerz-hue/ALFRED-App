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
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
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
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private val APP_URL = "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app"

    private lateinit var webView: KeepAliveWebView
    private var activeTrack: AudioTrack? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val audioLock = Any()
    private val playbackToken = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appHost: String by lazy {
        try { Uri.parse(APP_URL).host ?: "" } catch (_: Exception) { "" }
    }

    @Volatile
    private var isForeground: Boolean = true

    @Volatile
    private var speechAllowed: Boolean = false

    @Volatile
    private var keepMicAlive: Boolean = false

    private val REQUIRED_PERMS = mutableListOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.CALL_PHONE
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    // Keeps Chromium WebView AudioContext + mic stream alive when Home or Instagram opens
    private inner class KeepAliveWebView(context: Context) : WebView(context) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            if (keepMicAlive && visibility != View.VISIBLE) {
                super.onWindowVisibilityChanged(View.VISIBLE)
                return
            }
            super.onWindowVisibilityChanged(visibility)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNeededPermissions()

        webView = KeepAliveWebView(this)
        setContentView(webView)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleExternalUrl(url, request.hasGesture())
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url.isNullOrBlank()) return false
                return handleExternalUrl(url, false)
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
        val widgetUrl = intent?.getStringExtra("widget_target_url")
webView.loadUrl(if (!widgetUrl.isNullOrBlank()) widgetUrl else APP_URL)
    }

    private fun handleExternalUrl(url: String, hasGesture: Boolean): Boolean {
        if (url.isBlank()) return false
        return try {
            if (url.startsWith("intent:")) {
                val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (packageManager.resolveActivity(intent, 0) != null) {
                    startActivity(intent)
                } else {
                    val fallback = intent.getStringExtra("browser_fallback_url")
                    if (!fallback.isNullOrBlank()) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallback)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    }
                }
                return true
            }

            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                return true
            }

            // Never kick automatic redirects or AI Studio loading out to Chrome
            if (!hasGesture) {
                return false
            }

            val host = Uri.parse(url).host?.lowercase() ?: ""
            val isExternalAppHost =
                host.contains("youtube.com") ||
                host.contains("youtu.be") ||
                host.contains("instagram.com") ||
                host.contains("whatsapp.com") ||
                host.contains("wa.me") ||
                host.contains("facebook.com") ||
                host.contains("t.me") ||
                host.contains("telegram.me") ||
                host.contains("play.google.com") ||
                host.contains("spotify.com") ||
                host.contains("maps.google.com")

            if (isExternalAppHost || (appHost.isNotBlank() && !host.equals(appHost, ignoreCase = true) && !host.contains("run.app") && !host.contains("google.com") && !host.contains("ai.studio") && !host.contains("gstatic.com") && !host.contains("googleapis.com"))) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                return true
            }
            false
        } catch (_: Exception) {
            false
        }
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
        if (keepMicAlive) {
            webView.resumeTimers()
            mainHandler.postDelayed({ if (keepMicAlive) webView.resumeTimers() }, 200L)
            mainHandler.postDelayed({ if (keepMicAlive) webView.resumeTimers() }, 800L)
        }
    }

    override fun onStop() {
        super.onStop()
        if (keepMicAlive) {
            webView.resumeTimers()
            mainHandler.postDelayed({ if (keepMicAlive) webView.resumeTimers() }, 250L)
            mainHandler.postDelayed({ if (keepMicAlive) webView.resumeTimers() }, 1000L)
        }
    }

    override fun onDestroy() {
        keepMicAlive = false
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
        playbackToken.incrementAndGet()
        synchronized(audioLock) {
            val t = activeTrack
            activeTrack = null
            if (t != null) {
                try {
                    if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        t.pause()
                        t.flush()
                        t.stop()
                    }
                } catch (_: Exception) {}
                try {
                    t.release()
                } catch (_: Exception) {}
            }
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
        fun setWallpaperPersona(persona: String) {
            try {
                @JavascriptInterface
        fun setWallpaperVoiceLevel(level: Int, speaking: Int) {
            try {
                val prefs = getSharedPreferences("alfred_wallpaper", android.content.Context.MODE_PRIVATE)
                prefs.edit()
                    .putInt("voice_level", level.coerceIn(0, 100))
                    .putInt("voice_speaking", if (speaking != 0) 1 else 0)
                    .apply()
            } catch (_: Exception) {}
        }
                val prefs = getSharedPreferences("alfred_wallpaper", android.content.Context.MODE_PRIVATE)
                prefs.edit().putString("persona", persona).apply()
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun openLiveWallpaperPicker() {
            try {
                val intent = Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                    putExtra(
                        android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                        android.content.ComponentName(
                            this@MainActivity,
                            AlfredLiveWallpaperService::class.java
                        )
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Exception) {
                try {
                    startActivity(
                        Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Exception) {}
            }
        }
        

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
            keepMicAlive = enabled
            speechAllowed = enabled
            val svcIntent = Intent(this@MainActivity, AlfredMicService::class.java)
            if (enabled) {
                runOnUiThread {
                    webView.resumeTimers()
                }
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

        // Direct AudioTrack PCM playback — zero temp files, zero MediaPlayer hangs on Vivo
        @JavascriptInterface
        fun playBase64Wav(base64Wav: String): Boolean {
            if (!speechAllowed || base64Wav.isBlank()) {
                return false
            }
            return try {
                stopPlaybackInternal()
                val myToken = playbackToken.incrementAndGet()
                val bytes = Base64.decode(base64Wav, Base64.DEFAULT)
                val isWav = bytes.size > 44 &&
                    bytes[0] == 'R'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte()

                val sampleRate = if (isWav) {
                    val sr = (bytes[24].toInt() and 0xFF) or
                        ((bytes[25].toInt() and 0xFF) shl 8) or
                        ((bytes[26].toInt() and 0xFF) shl 16) or
                        ((bytes[27].toInt() and 0xFF) shl 24)
                    if (sr in 8000..48000) sr else 24000
                } else 24000

                val pcmOffset = if (isWav) 44 else 0
                val rawLen = bytes.size - pcmOffset
                val evenLen = rawLen - (rawLen % 2)
                if (evenLen <= 0) return false

                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                requestDuckAudioFocus(am)
                acquirePlayWakeLock()

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val track = AudioTrack(
                    attrs,
                    format,
                    minBuf,
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                track.setVolume(1.0f)
                synchronized(audioLock) {
                    activeTrack = track
                }
                track.play()

                Thread {
                    try {
                        var offset = pcmOffset
                        val end = pcmOffset + evenLen
                        val chunk = 4096
                        while (offset < end && speechAllowed && playbackToken.get() == myToken) {
                            val toWrite = minOf(chunk, end - offset)
                            val written = track.write(bytes, offset, toWrite)
                            if (written <= 0) break
                            offset += written
                        }
                        if (playbackToken.get() == myToken) {
                            Thread.sleep(160L)
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (playbackToken.get() == myToken) {
                            stopPlaybackInternal()
                            notifyNativeAudioDone()
                        }
                    }
                }.start()
                true
            } catch (_: Exception) {
                stopPlaybackInternal()
                notifyNativeAudioDone()
                false
            }
        }

        @JavascriptInterface
        fun openApp(appName: String, url: String, pkg: String) {
            if (url.startsWith("intent:")) {
                handleExternalUrl(url, true)
                return
            }
            if (pkg.isNotBlank()) {
                try {
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                } catch (_: Exception) {}
            }
            if (url.isNotBlank()) {
                handleExternalUrl(url, true)
            }
        }

        @JavascriptInterface
        fun openAppSmart(
            appName: String,
            webUrl: String,
            pkgsCsv: String,
            query: String,
            playStoreUrl: String,
            intentUri: String
        ) {
            val pkgs = pkgsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }

            if (intentUri.isNotBlank()) {
                try {
                    val intent = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (packageManager.resolveActivity(intent, 0) != null) {
                        startActivity(intent)
                        return
                    }
                } catch (_: Exception) {}
            }

            if (query.isNotBlank() && webUrl.isNotBlank()) {
                for (p in pkgs) {
                    try {
                        val searchIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).apply {
                            setPackage(p)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (packageManager.resolveActivity(searchIntent, 0) != null) {
                            startActivity(searchIntent)
                            return
                        }
                    } catch (_: Exception) {}
                }
                handleExternalUrl(webUrl, true)
                return
            }

            for (p in pkgs) {
                try {
                    val launch = packageManager.getLaunchIntentForPackage(p)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                } catch (_: Exception) {}
            }

            if (playStoreUrl.isNotBlank()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(playStoreUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    return
                } catch (_: Exception) {}
            }
            if (webUrl.isNotBlank()) {
                handleExternalUrl(webUrl, true)
            }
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
        fun isAccessibilityEnabled(): Boolean = AlfredAccessibilityService.instance != null

        @JavascriptInterface
        fun openAccessibilitySettings() {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun performAction(action: String, extra: String): Boolean {
            val svc = AlfredAccessibilityService.instance ?: return false
            return svc.performCommand(action)
        }

        @JavascriptInterface
        fun sendMessage(pkg: String, recipient: String, message: String, phone: String): Boolean {
            val svc = AlfredAccessibilityService.instance ?: return false
            return svc.sendMessageInApp(pkg, recipient, message, phone)
        }

        @JavascriptInterface
        fun readScreenText(): String = AlfredAccessibilityService.instance?.readVisibleScreenText() ?: ""

        @JavascriptInterface
        fun setAlarm(hour: Int, minute: Int, label: String) {
            try {
                startActivity(Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "ALFRED Alarm" })
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun dismissAlarm() {
            try {
                startActivity(Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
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
                ) Intent.ACTION_CALL else Intent.ACTION_DIAL
                startActivity(Intent(action, Uri.parse("tel:$clean")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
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
                startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun lockScreen() {
            AlfredAccessibilityService.instance?.lockDevice()
        }

        @JavascriptInterface
        fun bringToFront() {
            try {
                startActivity(Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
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
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val widgetUrl = intent.getStringExtra("widget_target_url")
        if (!widgetUrl.isNullOrBlank()) {
            webView.loadUrl(widgetUrl)
        }
    }
}
