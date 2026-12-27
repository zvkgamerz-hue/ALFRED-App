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
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Base64
import android.view.View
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
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val alfredUrl = "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app"

    @Volatile
    private var isAppVisible: Boolean = true

    @Volatile
    private var keepAliveInBackground: Boolean = true

    private var nativePlayer: MediaPlayer? = null

    private inner class KeepAliveWebView(context: Context) : WebView(context) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            if (keepAliveInBackground) {
                super.onWindowVisibilityChanged(View.VISIBLE)
            } else {
                super.onWindowVisibilityChanged(visibility)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = KeepAliveWebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.allowFileAccess = true

        webView.addJavascriptInterface(AlfredBridge(), "Android")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    try {
                        request?.grant(request.resources)
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if ((url.startsWith("http://") || url.startsWith("https://")) && url.contains("asia-east1.run.app")) {
                    return false
                }
                return try {
                    val intent = if (url.startsWith("intent:")) {
                        Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    } else {
                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }

        requestNeededPermissions()
        requestBatteryOptimizationExemption()
        if (hasMicPermission()) startMicService(true)

        webView.loadUrl(alfredUrl)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && hasMicPermission() && keepAliveInBackground) {
            startMicService(true)
        }
    }

    override fun onResume() {
        super.onResume()
        isAppVisible = true
        try {
            webView.onResume()
            webView.resumeTimers()
            webView.evaluateJavascript("if(window.__alfredOnAppResume) window.__alfredOnAppResume();", null)
        } catch (_: Throwable) {
        }
    }

    override fun onPause() {
        isAppVisible = false
        super.onPause()
    }

    override fun onDestroy() {
        try {
            nativePlayer?.release()
            nativePlayer = null
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startMicService(enable: Boolean) {
        if (enable && !hasMicPermission()) return
        try {
            val intent = Intent(this, AlfredMicService::class.java).apply {
                action = if (enable) AlfredMicService.ACTION_START else AlfredMicService.ACTION_STOP
            }
            if (enable) {
                ContextCompat.startForegroundService(this, intent)
            } else {
                startService(intent)
            }
        } catch (_: Throwable) {
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1001)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } catch (_: Throwable) {
        }
    }

    private fun openPlayStorePage(pkg: String, appName: String) {
        try {
            val marketUri = if (pkg.isNotBlank()) {
                "market://details?id=$pkg"
            } else {
                "market://search?q=${Uri.encode(appName)}&c=apps"
            }
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(marketUri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
        } catch (_: Throwable) {
            try {
                val webUri = if (pkg.isNotBlank()) {
                    "https://play.google.com/store/apps/details?id=$pkg"
                } else {
                    "https://play.google.com/store/search?q=${Uri.encode(appName)}&c=apps"
                }
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(webUri)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(i)
            } catch (_: Throwable) {
            }
        }
    }

    inner class AlfredBridge {

        @JavascriptInterface
        fun isAppInForeground(): Boolean = isAppVisible

        @JavascriptInterface
        fun setBackgroundMic(enabled: Boolean) {
            keepAliveInBackground = enabled
            startMicService(enabled)
        }

        @JavascriptInterface
        fun isAppInstalled(pkg: String): Boolean {
            if (pkg.isBlank()) return false
            return try {
                packageManager.getLaunchIntentForPackage(pkg) != null
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun playBase64Wav(base64Wav: String): Boolean {
            return try {
                val clean = base64Wav.substringAfter("base64,", base64Wav)
                val bytes = Base64.decode(clean, Base64.DEFAULT)
                val temp = File(cacheDir, "alfred_reply.wav")
                FileOutputStream(temp).use { it.write(bytes) }
                runOnUiThread {
                    try {
                        nativePlayer?.release()
                        nativePlayer = MediaPlayer().apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            setDataSource(temp.absolutePath)
                            setOnCompletionListener {
                                try {
                                    it.release()
                                    if (nativePlayer === it) nativePlayer = null
                                    webView.evaluateJavascript("if(window.__alfredOnNativeAudioDone) window.__alfredOnNativeAudioDone();", null)
                                } catch (_: Throwable) {
                                }
                            }
                            setOnErrorListener { mp, _, _ ->
                                try {
                                    mp.release()
                                    if (nativePlayer === mp) nativePlayer = null
                                    webView.evaluateJavascript("if(window.__alfredOnNativeAudioDone) window.__alfredOnNativeAudioDone();", null)
                                } catch (_: Throwable) {
                                }
                                true
                            }
                            prepare()
                            start()
                        }
                    } catch (_: Throwable) {
                        webView.evaluateJavascript("if(window.__alfredOnNativeAudioDone) window.__alfredOnNativeAudioDone();", null)
                    }
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun isAccessibilityEnabled(): Boolean = AlfredAccessibilityService.isConnected()

        @JavascriptInterface
        fun openAccessibilitySettings() {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun performAction(action: String, extra: String): Boolean {
            return AlfredAccessibilityService.instance?.runAction(action) ?: false
        }

        @JavascriptInterface
        fun clickText(label: String): Boolean {
            return AlfredAccessibilityService.instance?.clickText(label) ?: false
        }

        @JavascriptInterface
        fun readScreenText(): String {
            return AlfredAccessibilityService.instance?.readScreenText() ?: ""
        }

        @JavascriptInterface
        fun sendMessage(pkg: String, recipient: String, message: String, phone: String): Boolean {
            return AlfredAccessibilityService.instance?.sendAutoMessage(pkg, recipient, message, phone) ?: false
        }

        @JavascriptInterface
        fun openApp(appName: String, url: String, pkg: String) {
            openAppSmart(appName, url, pkg, "", "", "")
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
            try {
                if (intentUri.isNotBlank() && query.isBlank()) {
                    try {
                        val intent = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        return
                    } catch (_: Throwable) {
                    }
                }

                val pkgs = pkgsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                if (query.isNotBlank() && webUrl.isNotBlank()) {
                    val searchIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        startActivity(searchIntent)
                        return
                    } catch (_: Throwable) {
                    }
                }

                for (p in pkgs) {
                    val li = packageManager.getLaunchIntentForPackage(p)
                    if (li != null) {
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(li)
                        if (query.isNotBlank()) {
                            AlfredAccessibilityService.instance?.autoSearchInApp(query)
                        }
                        return
                    }
                }

                if (playStoreUrl.isNotBlank() || pkgs.isNotEmpty()) {
                    openPlayStorePage(pkgs.firstOrNull() ?: "", appName)
                    return
                }

                if (webUrl.isNotBlank()) {
                    val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(fallback)
                }
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun getBatteryLevel(): Int {
            return try {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            } catch (_: Throwable) {
                -1
            }
        }

        @JavascriptInterface
        fun getNetworkStatus(): String {
            return try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val network = cm.activeNetwork ?: return "offline"
                val caps = cm.getNetworkCapabilities(network) ?: return "offline"
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "online"
                }
            } catch (_: Throwable) {
                "unknown"
            }
        }

        @JavascriptInterface
        fun adjustVolume(direction: String): Boolean {
            return try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val flag = if (direction == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, flag, AudioManager.FLAG_SHOW_UI)
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun callAction(action: String): Boolean {
            return try {
                when (action) {
                    "answer" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                            tm.acceptRingingCall()
                            true
                        } else false
                    }
                    "end" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                            @Suppress("DEPRECATION")
                            tm.endCall()
                        } else false
                    }
                    "speaker" -> {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        @Suppress("DEPRECATION")
                        am.isSpeakerphoneOn = !am.isSpeakerphoneOn
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) {
                false
            }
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
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun dismissAlarm() {
            try {
                val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Throwable) {
                try {
                    val show = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(show)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun setReminder(text: String, timeMs: Double) {
            try {
                val triggerAt = timeMs.toLong()
                if (triggerAt <= System.currentTimeMillis()) return
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(this@MainActivity, AlfredReminderReceiver::class.java).apply {
                    putExtra("reminder_text", text)
                }
                val pi = PendingIntent.getBroadcast(
                    this@MainActivity,
                    (triggerAt and 0x7FFFFFFF).toInt(),
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun makeCall(phone: String, name: String) {
            try {
                val action = if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                    Intent.ACTION_CALL
                } else {
                    Intent.ACTION_DIAL
                }
                val intent = Intent(action, Uri.parse("tel:$phone")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun setFlashlight(on: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
            try {
                val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = cm.cameraIdList.firstOrNull() ?: return
                cm.setTorchMode(camId, on)
            } catch (_: Throwable) {
            }
        }

        @JavascriptInterface
        fun lockScreen() {
            AlfredAccessibilityService.instance?.runAction("lock_screen")
        }

        @JavascriptInterface
        fun bringToFront() {
            try {
                val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
                startActivity(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
