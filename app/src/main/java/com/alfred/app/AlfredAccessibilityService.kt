package com.alfred.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.net.URLEncoder

class AlfredAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AlfredAccessibilityService? = null
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Commands are executed on demand via MainActivity bridge
    }

    override fun onInterrupt() {}

    fun lockDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } catch (_: Exception) {}
        }
    }

    fun readVisibleScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val parts = mutableListOf<String>()
        collectTextNodes(root, parts, 0)
        return parts.joinToString(" ").take(1200).trim()
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 20 || out.size >= 80) return
        if (!node.isVisibleToUser) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrBlank()) {
            out.add(txt)
        }
        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out, depth + 1)
        }
    }

    fun performCommand(action: String, extra: String = ""): Boolean {
        val act = action.lowercase().trim()
        return when (act) {
            "go_back", "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "next_video", "scroll_down" -> swipeVertical(0.78f, 0.22f)
            "scroll_up" -> swipeVertical(0.28f, 0.80f)
            "like" -> likeActiveContent()
            "follow" -> followActiveAccount()
            "subscribe" -> clickVisibleMatching(
                includeKeywords = listOf("subscribe", "सब्सक्राइब"),
                rejectKeywords = listOf("subscribed", "unsubscribe", "subscribers", "सब्सक्राइब्ड", "सदस्य"),
                exactFirst = true
            )
            "play_video", "pause_video" -> clickVisibleMatching(
                includeKeywords = listOf("play", "pause", "चलाएं", "रोकें"),
                rejectKeywords = listOf("playlist", "google play", "play store")
            ) || tapCenter()
            "seek_forward" -> doubleTapAt(0.78f, 0.45f)
            "seek_backward" -> doubleTapAt(0.22f, 0.45f)
            "fullscreen" -> clickVisibleMatching(
                includeKeywords = listOf("full screen", "fullscreen", "enter fullscreen", "फुल स्क्रीन"),
                rejectKeywords = listOf("exit")
            )
            "install_app" -> clickVisibleMatching(
                includeKeywords = listOf("install", "इंस्टॉल", "download", "get"),
                rejectKeywords = listOf("uninstall", "installed", "अनइंस्टॉल")
            )
            "take_photo", "capture_photo", "click_photo", "shutter" -> takeCameraPhoto()
            "tap_text" -> tapTextOnScreen(extra)
            else -> false
        }
    }

    private fun screenWidth(): Int = resources.displayMetrics.widthPixels.coerceAtLeast(1)
    private fun screenHeight(): Int = resources.displayMetrics.heightPixels.coerceAtLeast(1)

    private fun isNodeOnScreen(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty || rect.width() < 8 || rect.height() < 8) return false
        val sw = screenWidth()
        val sh = screenHeight()
        val cx = rect.centerX()
        val cy = rect.centerY()
        if (cx !in 0..sw || cy !in 0..sh) return false
        if (rect.width() > (sw * 0.96f).toInt() && rect.height() > (sh * 0.85f).toInt()) return false
        return true
    }

    private fun labelOf(node: AccessibilityNodeInfo): String {
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        return "$t $d".trim().lowercase()
    }

    private fun clickNodeOrTap(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable && cur.isEnabled) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            cur = cur.parent
            hops++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            return tapPoint(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return false
    }

    private fun followActiveAccount(): Boolean {
        val reject = listOf(
            "following", "followers", "follower", "followed", "unfollow",
            "फ़ॉलोइंग", "फॉलोइंग", "फॉलोअर", "फ़ॉलोअर", "अन्फॉलो"
        )
        return clickVisibleMatching(
            includeKeywords = listOf("follow", "फॉलो", "फ़ॉलो"),
            rejectKeywords = reject,
            exactFirst = true
        )
    }

    private fun likeActiveContent(): Boolean {
        val reject = listOf("liked", "likes", "dislike", "unlike", "comment", "share", "कमेंट", "शेयर")
        val clicked = clickVisibleMatching(
            includeKeywords = listOf("like", "लाइक", "thumb up", "heart"),
            rejectKeywords = reject,
            exactFirst = false
        )
        return clicked || doubleTapCenter()
    }

    private fun tapTextOnScreen(extra: String): Boolean {
        val keywords = extra.split("|").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        if (keywords.isEmpty()) return false
        return clickVisibleMatching(includeKeywords = keywords, rejectKeywords = emptyList(), exactFirst = true)
    }

    private fun clickVisibleMatching(
        includeKeywords: List<String>,
        rejectKeywords: List<String>,
        exactFirst: Boolean = false
    ): Boolean {
        val root = rootInActiveWindow ?: return false
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleNodes(root, candidates, 0)

        val lowerInclude = includeKeywords.map { it.lowercase().trim() }.filter { it.isNotEmpty() }
        val lowerReject = rejectKeywords.map { it.lowercase().trim() }.filter { it.isNotEmpty() }

        if (exactFirst) {
            for (node in candidates) {
                val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if (lowerReject.any { txt.contains(it) || desc.contains(it) }) continue
                if (lowerInclude.any { txt == it || desc == it }) {
                    if (clickNodeOrTap(node)) return true
                }
            }
        }

        for (node in candidates) {
            val lbl = labelOf(node)
            if (lbl.isEmpty()) continue
            if (lowerReject.any { lbl.contains(it) }) continue
            if (lowerInclude.any { lbl.contains(it) }) {
                if (clickNodeOrTap(node)) return true
            }
        }
        return false
    }

    private fun collectVisibleNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > 25 || out.size >= 400) return
        if (isNodeOnScreen(node)) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectVisibleNodes(node.getChild(i), out, depth + 1)
        }
    }

    private fun takeCameraPhoto(): Boolean {
        if (tryClickCameraShutterNow()) return true
        handler.postDelayed({ tryClickCameraShutterNow() }, 700)
        handler.postDelayed({ tryClickCameraShutterNow() }, 1400)
        return true
    }

    private fun tryClickCameraShutterNow(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        val sw = screenWidth()
        val sh = screenHeight()

        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleNodes(root, nodes, 0)

        val idKeywords = listOf(
            "shutter_button", "camera_shutter", "normal_capture", "btn_take",
            "take_photo", "photo_button", "camera_button", "capture_button",
            "shutter", "capture"
        )
        val labelKeywords = listOf(
            "shutter", "take photo", "take picture", "capture", "click photo",
            "camera button", "snap", "photo", "फ़ोटो", "फोटो", "तस्वीर", "शटर"
        )
        val reject = listOf(
            "gallery", "thumbnail", "preview", "switch", "flip", "front", "rear",
            "flash", "timer", "settings", "video", "mode", "filter", "zoom",
            "beauty", "portrait", "night", "pro", "panorama", "slow", "hdr",
            "lens", "more", "ratio", "sticker", "effect", "retouch", "cancel", "close"
        )

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = -1

        for (node in nodes) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.centerY() < (sh * 0.55f).toInt()) continue

            val resId = node.viewIdResourceName?.lowercase().orEmpty()
            val lbl = labelOf(node)
            val combined = "$resId $lbl"

            if (reject.any { combined.contains(it) }) continue

            val idMatch = idKeywords.any { resId.contains(it) }
            val lblMatch = labelKeywords.any { lbl == it || lbl.contains(it) }
            if (!idMatch && !lblMatch) continue

            var score = 0
            if (idMatch) score += 50
            if (lblMatch) score += 30
            if (node.isClickable) score += 20
            val distFromCenter = kotlin.math.abs(rect.centerX() - sw / 2)
            if (distFromCenter < sw / 5) score += 25

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }

        if (bestNode != null && clickNodeOrTap(bestNode)) {
            return true
        }

        if (pkg.contains("camera") || pkg.contains("cam") || pkg.contains("photo")) {
            return tapAt(0.5f, 0.84f)
        }
        return false
    }

    fun sendMessageInApp(pkg: String, recipient: String, message: String, phone: String): Boolean {
        val targetPkg = pkg.ifBlank { "com.whatsapp" }
        val cleanPhone = phone.replace(Regex("[^0-9]"), "")
        val cleanMsg = message.trim()
        val cleanName = recipient.trim()

        if (cleanPhone.isNotBlank() && (targetPkg == "com.whatsapp" || targetPkg == "com.whatsapp.w4b")) {
            return try {
                val encoded = URLEncoder.encode(cleanMsg, "UTF-8")
                val url = "https://api.whatsapp.com/send?phone=$cleanPhone&text=$encoded"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    setPackage(targetPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                handler.postDelayed({ clickSendButton() }, 1600)
                handler.postDelayed({ clickSendButton() }, 2600)
                true
            } catch (_: Exception) {
                false
            }
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(launchIntent)
            } catch (_: Exception) {
                return false
            }
        } else {
            return false
        }

        if (cleanName.isBlank()) return true

        handler.postDelayed({
            clickVisibleMatching(
                includeKeywords = listOf("search", "खोजें", "ask meta ai or search"),
                rejectKeywords = emptyList()
            )
            handler.postDelayed({
                val typed = setTextInFirstEditable(cleanName)
                if (!typed) {
                    clickVisibleMatching(listOf("search", "खोजें"), emptyList())
                    handler.postDelayed({ setTextInFirstEditable(cleanName) }, 500)
                }
                handler.postDelayed({
                    clickContactResultBelowSearch(cleanName)
                    if (cleanMsg.isNotBlank()) {
                        handler.postDelayed({
                            if (setTextInMessageBox(cleanMsg)) {
                                handler.postDelayed({ clickSendButton() }, 650)
                                handler.postDelayed({ clickSendButton() }, 1400)
                            }
                        }, 1100)
                    }
                }, 1200)
            }, 650)
        }, 1200)

        return true
    }

    private fun clickContactResultBelowSearch(contactName: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleNodes(root, nodes, 0)

        var searchBottom = (screenHeight() * 0.14f).toInt()
        for (n in nodes) {
            if (n.className?.toString()?.contains("EditText", ignoreCase = true) == true) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.top < screenHeight() / 3 && r.bottom > searchBottom) {
                    searchBottom = r.bottom
                }
            }
        }

        val target = contactName.lowercase().trim()
        val firstWord = target.split(" ").firstOrNull().orEmpty()

        for (n in nodes) {
            if (n.className?.toString()?.contains("EditText", ignoreCase = true) == true) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < searchBottom) continue
            val lbl = labelOf(n)
            if (lbl.isEmpty()) continue
            if (lbl.contains("meta ai") || lbl.contains("ask meta")) continue
            if (lbl.contains(target) || (firstWord.length >= 2 && lbl.contains(firstWord))) {
                if (clickNodeOrTap(n)) return true
            }
        }
        return false
    }

    private fun setTextInFirstEditable(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleNodes(root, nodes, 0)
        val edit = nodes.firstOrNull {
            it.className?.toString()?.contains("EditText", ignoreCase = true) == true || it.isEditable
        } ?: return false
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun setTextInMessageBox(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleNodes(root, nodes, 0)
        val edits = nodes.filter {
            it.className?.toString()?.contains("EditText", ignoreCase = true) == true || it.isEditable
        }
        val box = edits.maxByOrNull {
            val r = Rect()
            it.getBoundsInScreen(r)
            r.bottom
        } ?: return false
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun clickSendButton(): Boolean {
        return clickVisibleMatching(
            includeKeywords = listOf("send", "भेजें"),
            rejectKeywords = listOf("send money", "send file")
        )
    }

    private fun swipeVertical(startYRatio: Float, endYRatio: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val w = screenWidth().toFloat()
        val h = screenHeight().toFloat()
        val path = Path().apply {
            moveTo(w * 0.5f, h * startYRatio)
            lineTo(w * 0.5f, h * endYRatio)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun tapCenter(): Boolean = tapAt(0.5f, 0.5f)

    private fun tapAt(xRatio: Float, yRatio: Float): Boolean {
        return tapPoint(screenWidth() * xRatio, screenHeight() * yRatio)
    }

    private fun tapPoint(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun doubleTapCenter(): Boolean = doubleTapAt(0.5f, 0.5f)

    private fun doubleTapAt(xRatio: Float, yRatio: Float): Boolean {
        if (!tapAt(xRatio, yRatio)) return false
        handler.postDelayed({ tapAt(xRatio, yRatio) }, 110)
        return true
    }
}
