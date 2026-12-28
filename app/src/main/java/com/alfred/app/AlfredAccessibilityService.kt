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
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrBlank()) {
            out.add(txt)
        }
        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out, depth + 1)
        }
    }

    fun performCommand(action: String): Boolean {
        val act = action.lowercase().trim()
        return when (act) {
            "go_back", "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "next_video", "scroll_down" -> swipeVertical(0.78f, 0.22f)
            "scroll_up" -> swipeVertical(0.28f, 0.80f)
            "like" -> clickFirstMatching(listOf("like", "लाइक", "thumb up", "heart")) || doubleTapCenter()
            "follow" -> clickFirstMatching(listOf("follow", "फॉलो"))
            "subscribe" -> clickFirstMatching(listOf("subscribe", "सब्सक्राइब"))
            "play_video", "pause_video" -> clickFirstMatching(listOf("play", "pause", "चलाएं", "रोकें")) || tapCenter()
            "seek_forward" -> doubleTapAt(0.78f, 0.45f)
            "seek_backward" -> doubleTapAt(0.22f, 0.45f)
            "fullscreen" -> clickFirstMatching(listOf("full screen", "fullscreen", "enter fullscreen", "फुल स्क्रीन"))
            "install_app" -> clickFirstMatching(listOf("install", "इंस्टॉल", "download", "get"))
            else -> false
        }
    }

    fun sendMessageInApp(pkg: String, recipient: String, message: String, phone: String): Boolean {
        val targetPkg = pkg.ifBlank { "com.whatsapp" }
        val cleanPhone = phone.replace(Regex("[^0-9]"), "")
        val cleanMsg = message.trim()
        val cleanName = recipient.trim()

        // Direct WhatsApp / WA Business shortcut when phone number is saved
        if (cleanPhone.isNotBlank() && (targetPkg == "com.whatsapp" || targetPkg == "com.whatsapp.w4b")) {
            return try {
                val encoded = URLEncoder.encode(cleanMsg, "UTF-8")
                val url = "https://api.whatsapp.com/send?phone=$cleanPhone&text=$encoded"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    setPackage(targetPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                handler.postDelayed({ clickSendButton() }, 1400L)
                handler.postDelayed({ clickSendButton() }, 2400L)
                true
            } catch (_: Exception) {
                false
            }
        }

        // General flow: open app, search contact name, open chat, type message, tap Send
        return try {
            val launch = packageManager.getLaunchIntentForPackage(targetPkg) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)

            handler.postDelayed({
                clickFirstMatching(listOf("search", "खोजें", "new chat", "message"))
                handler.postDelayed({
                    val searchInput = findEditableNode(rootInActiveWindow)
                    if (searchInput != null && cleanName.isNotBlank()) {
                        setNodeText(searchInput, cleanName)
                        handler.postDelayed({
                            clickFirstMatching(listOf(cleanName))
                            handler.postDelayed({
                                val msgInput = findEditableNode(rootInActiveWindow)
                                if (msgInput != null && cleanMsg.isNotBlank()) {
                                    setNodeText(msgInput, cleanMsg)
                                    handler.postDelayed({ clickSendButton() }, 600L)
                                }
                            }, 900L)
                        }, 1000L)
                    }
                }, 700L)
            }, 1300L)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun clickSendButton(): Boolean {
        return clickFirstMatching(listOf("send", "भेजें", "submit"))
    }

    private fun clickFirstMatching(keywords: List<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findMatchingNode(root, keywords, 0) ?: return false
        var curr: AccessibilityNodeInfo? = target
        var steps = 0
        while (curr != null && steps < 6) {
            if (curr.isClickable) {
                return curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            curr = curr.parent
            steps++
        }
        val bounds = Rect()
        target.getBoundsInScreen(bounds)
        return tapCoordinates(bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 22) return null
        val txt = (node.text?.toString() ?: "").lowercase()
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        for (kw in keywords) {
            val k = kw.lowercase()
            if (k.isNotBlank() && (txt == k || desc == k || txt.contains(k) || desc.contains(k))) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findMatchingNode(node.getChild(i), keywords, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun swipeVertical(startFrac: Float, endFrac: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val path = Path().apply {
            moveTo(x, dm.heightPixels * startFrac)
            lineTo(x, dm.heightPixels * endFrac)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun tapCenter(): Boolean {
        val dm = resources.displayMetrics
        return tapCoordinates(dm.widthPixels * 0.5f, dm.heightPixels * 0.45f)
    }

    private fun doubleTapCenter(): Boolean = doubleTapAt(0.5f, 0.45f)

    private fun doubleTapAt(xFrac: Float, yFrac: Float): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * xFrac
        val y = dm.heightPixels * yFrac
        val first = tapCoordinates(x, y)
        handler.postDelayed({ tapCoordinates(x, y) }, 120L)
        return first
    }

    private fun tapCoordinates(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
