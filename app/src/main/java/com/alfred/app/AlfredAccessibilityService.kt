package com.alfred.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AlfredAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AlfredAccessibilityService? = null

        fun isConnected(): Boolean = instance != null
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Light no-op prevents crashes and Vivo battery killer warnings
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun runAction(action: String): Boolean {
        return try {
            when (action.lowercase()) {
                "like" -> clickByKeywords(listOf("like", "heart", "पसंद", "लाइक")) || doubleTapCenter()
                "follow" -> clickByKeywords(listOf("follow", "फॉलो"))
                "subscribe" -> clickByKeywords(listOf("subscribe", "सब्सक्राइब"))
                "install_app" -> clickByKeywords(listOf("install", "download", "इंस्टॉल", "डाउनलोड"))
                "play_video", "pause_video" -> clickByKeywords(listOf("play", "pause", "चलाएं", "रोकें")) || tapCenter()
                "next_video", "scroll_down" -> swipeVertical(fromRatio = 0.80f, toRatio = 0.20f)
                "scroll_up" -> swipeVertical(fromRatio = 0.25f, toRatio = 0.82f)
                "seek_forward" -> doubleTapSide(rightSide = true)
                "seek_backward" -> doubleTapSide(rightSide = false)
                "fullscreen" -> clickByKeywords(listOf("full screen", "fullscreen", "enter full", "exit full"))
                "go_back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "lock_screen" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                    } else {
                        false
                    }
                }
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun clickText(label: String): Boolean {
        val clean = label.trim().lowercase()
        if (clean.isEmpty()) return false
        return clickByKeywords(listOf(clean))
    }

    fun readScreenText(): String {
        return try {
            val root = rootInActiveWindow ?: return ""
            val parts = mutableListOf<String>()
            collectText(root, parts, 0)
            parts.distinct().joinToString(". ").take(400)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 14 || out.size >= 40) return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty() && t.length > 1) out.add(t)
        for (i in 0 until node.childCount) {
            collectText(node.getChild(i), out, depth + 1)
        }
    }

    fun autoSearchInApp(query: String): Boolean {
        val clean = query.trim()
        if (clean.isEmpty()) return false
        return try {
            handler.postDelayed({
                try {
                    val root = rootInActiveWindow ?: return@postDelayed
                    val searchBtn = findNodeByKeywords(root, listOf("search", "खोजें", "सर्च"))
                    searchBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    handler.postDelayed({
                        try {
                            val inputRoot = rootInActiveWindow ?: return@postDelayed
                            val edit = findEditableNode(inputRoot) ?: return@postDelayed
                            val args = Bundle()
                            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clean)
                            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        } catch (_: Throwable) {
                        }
                    }, 550)
                } catch (_: Throwable) {
                }
            }, 600)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun sendAutoMessage(pkg: String, recipient: String, message: String, phone: String): Boolean {
        return try {
            val targetPkg = pkg.ifBlank { "com.whatsapp" }
            val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg) ?: return false
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)

            handler.postDelayed({
                try {
                    val root = rootInActiveWindow ?: return@postDelayed
                    val searchBtn = findNodeByKeywords(root, listOf("search", "सर्च", "direct", "messages", "chats"))
                    searchBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    handler.postDelayed({
                        try {
                            val r1 = rootInActiveWindow ?: return@postDelayed
                            val edit = findEditableNode(r1) ?: return@postDelayed
                            val nameArgs = Bundle()
                            nameArgs.putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                recipient.ifBlank { phone }
                            )
                            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, nameArgs)

                            handler.postDelayed({
                                try {
                                    val r2 = rootInActiveWindow ?: return@postDelayed
                                    val match = findNodeByKeywords(r2, listOf(recipient.lowercase()))
                                    if (match != null) {
                                        clickNodeOrParent(match)
                                        handler.postDelayed({
                                            try {
                                                val r3 = rootInActiveWindow ?: return@postDelayed
                                                val msgBox = findEditableNode(r3) ?: return@postDelayed
                                                val msgArgs = Bundle()
                                                msgArgs.putCharSequence(
                                                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                                    message
                                                )
                                                msgBox.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, msgArgs)
                                                handler.postDelayed({
                                                    try {
                                                        val r4 = rootInActiveWindow ?: return@postDelayed
                                                        val sendBtn = findNodeByKeywords(r4, listOf("send", "भेजें"))
                                                        if (sendBtn != null) clickNodeOrParent(sendBtn)
                                                    } catch (_: Throwable) {
                                                    }
                                                }, 450)
                                            } catch (_: Throwable) {
                                            }
                                        }, 750)
                                    }
                                } catch (_: Throwable) {
                                }
                            }, 950)
                        } catch (_: Throwable) {
                        }
                    }, 550)
                } catch (_: Throwable) {
                }
            }, 900)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun clickByKeywords(keywords: List<String>): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val target = findNodeByKeywords(root, keywords) ?: return false
            clickNodeOrParent(target)
        } catch (_: Throwable) {
            false
        }
    }

    private fun findNodeByKeywords(node: AccessibilityNodeInfo?, keywords: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = (node.text?.toString() ?: "").lowercase()
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        for (kw in keywords) {
            val k = kw.lowercase()
            if (text == k || desc == k || (text.contains(k) && text.length < 36) || (desc.contains(k) && desc.length < 36)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByKeywords(node.getChild(i), keywords)
            if (found != null) return found
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isEnabled) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var steps = 0
        while (cur != null && steps < 5) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            steps++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return if (!rect.isEmpty) tapAt(rect.centerX().toFloat(), rect.centerY().toFloat()) else false
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 60)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }

    private fun tapCenter(): Boolean {
        val dm = resources.displayMetrics
        return tapAt(dm.widthPixels * 0.5f, dm.heightPixels * 0.48f)
    }

    private fun doubleTapCenter(): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val y = dm.heightPixels * 0.48f
        val first = tapAt(x, y)
        handler.postDelayed({ tapAt(x, y) }, 110)
        return first
    }

    private fun doubleTapSide(rightSide: Boolean): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * (if (rightSide) 0.78f else 0.22f)
        val y = dm.heightPixels * 0.35f
        val first = tapAt(x, y)
        handler.postDelayed({ tapAt(x, y) }, 100)
        return first
    }

    private fun swipeVertical(fromRatio: Float, toRatio: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val dm = resources.displayMetrics
            val x = dm.widthPixels * 0.5f
            val path = Path().apply {
                moveTo(x, dm.heightPixels * fromRatio)
                lineTo(x, dm.heightPixels * toRatio)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, 220)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }
}
