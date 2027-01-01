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
import kotlin.math.abs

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
        if (node.isVisibleToUser) {
            val txt = node.text?.toString()?.trim()
            if (!txt.isNullOrBlank()) {
                out.add(txt)
            }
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
            "like" -> clickBestVisibleMatching(
                keywords = listOf("like", "लाइक", "thumb up", "heart"),
                rejectKeywords = listOf("liked", "unlike", "likes", "dislike", "comment"),
                targetYFrac = 0.56f,
                targetXFrac = 0.90f
            ) || doubleTapCenter()
            "follow" -> clickBestVisibleMatching(
                keywords = listOf("follow", "फॉलो"),
                rejectKeywords = listOf("following", "followers", "follows you", "unfollow", "फ़ॉलोइंग", "फ़ॉलोअर्स", "फ़ॉलो कर रहे"),
                targetYFrac = 0.78f,
                targetXFrac = 0.45f
            )
            "subscribe" -> clickBestVisibleMatching(
                keywords = listOf("subscribe", "सब्सक्राइब"),
                rejectKeywords = listOf("subscribed", "unsubscribe", "subscribers", "सब्सक्राइब्ड"),
                targetYFrac = 0.72f,
                targetXFrac = 0.50f
            )
            "play_video", "pause_video" -> clickBestVisibleMatching(
                keywords = listOf("play", "pause", "चलाएं", "रोकें"),
                rejectKeywords = listOf("playlist", "replay", "autoplay"),
                targetYFrac = 0.50f,
                targetXFrac = 0.50f
            ) || tapCenter()
            "seek_forward" -> doubleTapAt(0.78f, 0.45f)
            "seek_backward" -> doubleTapAt(0.22f, 0.45f)
            "fullscreen" -> clickBestVisibleMatching(
                keywords = listOf("full screen", "fullscreen", "enter fullscreen", "फुल स्क्रीन"),
                rejectKeywords = listOf("exit"),
                targetYFrac = 0.40f,
                targetXFrac = 0.85f
            )
            "install_app" -> clickBestVisibleMatching(
                keywords = listOf("install", "इंस्टॉल", "download", "get"),
                rejectKeywords = listOf("installed", "uninstall"),
                targetYFrac = 0.35f,
                targetXFrac = 0.50f
            )
            else -> false
        }
    }

    fun sendMessageInApp(pkg: String, recipient: String, message: String, phone: String): Boolean {
        val targetPkg = pkg.ifBlank { "com.whatsapp" }
        val cleanPhone = phone.replace(Regex("[^0-9]"), "")
        val cleanMsg = message.trim()
        val cleanName = recipient.trim()

        // 1) Direct WhatsApp / WA Business chat when phone number is saved (ZERO searching!)
        if (cleanPhone.isNotBlank() && (targetPkg == "com.whatsapp" || targetPkg == "com.whatsapp.w4b")) {
            return try {
                val encoded = URLEncoder.encode(cleanMsg, "UTF-8")
                val url = "https://api.whatsapp.com/send?phone=$cleanPhone&text=$encoded"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    setPackage(targetPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                handler.postDelayed({ clickSendButton(targetPkg) }, 1200L)
                handler.postDelayed({ clickSendButton(targetPkg) }, 2100L)
                true
            } catch (_: Exception) {
                false
            }
        }

        // 2) Try clicking the visible chat directly if WhatsApp is already open on screen (no search!)
        return try {
            val isWa = targetPkg == "com.whatsapp" || targetPkg == "com.whatsapp.w4b"
            val currentRoot = rootInActiveWindow
            val alreadyInTarget = currentRoot?.packageName?.toString() == targetPkg

            if (!alreadyInTarget) {
                val launch = packageManager.getLaunchIntentForPackage(targetPkg) ?: return false
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
            }

            val startDelay = if (alreadyInTarget) 180L else 1200L
            handler.postDelayed({
                val root = rootInActiveWindow ?: return@postDelayed

                // First: if chat input box is ALREADY open for this recipient (or no name given), send right away!
                val existingChatInput = findMessageInputNode(root, targetPkg)
                if (existingChatInput != null && (cleanName.isBlank() || hasVisibleHeaderMatch(root, cleanName))) {
                    typeAndSend(existingChatInput, cleanMsg, targetPkg)
                    return@postDelayed
                }

                // Second: if contact row is already visible on the Chats list, tap it directly WITHOUT searching!
                if (cleanName.isNotBlank() && clickContactResultRow(root, cleanName, 0)) {
                    handler.postDelayed({
                        val chatRoot = rootInActiveWindow ?: return@postDelayed
                        val msgInput = findMessageInputNode(chatRoot, targetPkg)
                        if (msgInput != null) {
                            typeAndSend(msgInput, cleanMsg, targetPkg)
                        }
                    }, 850L)
                    return@postDelayed
                }

                // Third: only if contact is NOT visible on screen, search -> skip EditText -> tap row BELOW search bar -> Send!
                if (isWa) {
                    clickSearchButton(root, targetPkg)
                } else {
                    clickBestVisibleMatching(listOf("search", "खोजें", "new chat", "message"), emptyList(), 0.12f, 0.80f)
                }

                handler.postDelayed({
                    val searchRoot = rootInActiveWindow ?: return@postDelayed
                    val searchInput = findTopEditableNode(searchRoot)
                    if (searchInput != null && cleanName.isNotBlank()) {
                        val searchBounds = Rect()
                        searchInput.getBoundsInScreen(searchBounds)
                        val searchBottom = if (searchBounds.bottom > 0) searchBounds.bottom else (resources.displayMetrics.heightPixels * 0.18f).toInt()
                        setNodeText(searchInput, cleanName)

                        handler.postDelayed({
                            val resRoot = rootInActiveWindow ?: return@postDelayed
                            val openedChat = clickContactResultRow(resRoot, cleanName, searchBottom)
                            if (openedChat) {
                                handler.postDelayed({
                                    val chatRoot = rootInActiveWindow ?: return@postDelayed
                                    val msgInput = findMessageInputNode(chatRoot, targetPkg)
                                    if (msgInput != null && cleanMsg.isNotBlank()) {
                                        typeAndSend(msgInput, cleanMsg, targetPkg)
                                    }
                                }, 850L)
                            }
                        }, 900L)
                    }
                }, 650L)
            }, startDelay)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun typeAndSend(msgInput: AccessibilityNodeInfo, cleanMsg: String, targetPkg: String) {
        if (cleanMsg.isBlank()) return
        setNodeText(msgInput, cleanMsg)
        handler.postDelayed({ clickSendButton(targetPkg) }, 450L)
        handler.postDelayed({ clickSendButton(targetPkg) }, 1100L)
    }

    private fun clickSearchButton(root: AccessibilityNodeInfo, targetPkg: String): Boolean {
        val idCandidates = listOf("$targetPkg:id/menuitem_search", "$targetPkg:id/search_src_text", "$targetPkg:id/fab")
        for (id in idCandidates) {
            try {
                val found = root.findAccessibilityNodeInfosByViewId(id)
                for (n in found) {
                    if (n != null && n.isVisibleToUser && performNodeClick(n)) {
                        return true
                    }
                }
            } catch (_: Exception) {}
        }
        return clickBestVisibleMatching(listOf("search", "खोजें", "new chat"), listOf("meta ai"), 0.12f, 0.80f)
    }

    private fun clickSendButton(targetPkg: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val idCandidates = listOf("$targetPkg:id/send", "com.whatsapp:id/send", "com.whatsapp.w4b:id/send")
        for (id in idCandidates) {
            try {
                val found = root.findAccessibilityNodeInfosByViewId(id)
                for (n in found) {
                    if (n != null && n.isVisibleToUser && performNodeClick(n)) {
                        return true
                    }
                }
            } catch (_: Exception) {}
        }
        return clickBestVisibleMatching(
            keywords = listOf("send", "भेजें", "submit"),
            rejectKeywords = listOf("voice", "audio", "camera", "attach", "emoji"),
            targetYFrac = 0.88f,
            targetXFrac = 0.90f
        )
    }

    private fun findMessageInputNode(root: AccessibilityNodeInfo, targetPkg: String): AccessibilityNodeInfo? {
        val idCandidates = listOf("$targetPkg:id/entry", "com.whatsapp:id/entry", "com.whatsapp.w4b:id/entry")
        for (id in idCandidates) {
            try {
                val found = root.findAccessibilityNodeInfosByViewId(id)
                for (n in found) {
                    if (n != null && n.isVisibleToUser && n.isEditable) {
                        return n
                    }
                }
            } catch (_: Exception) {}
        }
        // Fallback: editable box located in the bottom half of screen (never the top search bar!)
        val dm = resources.displayMetrics
        val minY = (dm.heightPixels * 0.45f).toInt()
        val editables = mutableListOf<AccessibilityNodeInfo>()
        collectEditables(root, editables, 0)
        return editables.firstOrNull { node ->
            val r = Rect()
            node.getBoundsInScreen(r)
            node.isVisibleToUser && r.top >= minY
        }
    }

    private fun findTopEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val editables = mutableListOf<AccessibilityNodeInfo>()
        collectEditables(root, editables, 0)
        val dm = resources.displayMetrics
        return editables
            .filter { it.isVisibleToUser }
            .minByOrNull { node ->
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.top >= 0) r.top else dm.heightPixels
            }
    }

    private fun collectEditables(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (node == null || depth > 22) return
        if (node.isEditable) out.add(node)
        for (i in 0 until node.childCount) {
            collectEditables(node.getChild(i), out, depth + 1)
        }
    }

    private fun hasVisibleHeaderMatch(root: AccessibilityNodeInfo, cleanName: String): Boolean {
        val dm = resources.displayMetrics
        val maxHeaderY = (dm.heightPixels * 0.20f).toInt()
        val q = cleanName.lowercase()
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleCandidates(root, listOf(q), emptyList(), false, maxHeaderY, matches, 0)
        return matches.any { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            r.top >= 0 && r.bottom <= maxHeaderY
        }
    }

    private fun clickContactResultRow(root: AccessibilityNodeInfo, cleanName: String, minTopY: Int): Boolean {
        val q = cleanName.lowercase()
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleCandidates(root, listOf(q), emptyList(), false, Int.MAX_VALUE, candidates, 0)
        val dm = resources.displayMetrics
        val filtered = candidates.filter { n ->
            if (n.isEditable) return@filter false
            val viewId = (n.viewIdResourceName ?: "").lowercase()
            if (viewId.contains("search_src_text") || viewId.contains("search_input")) return@filter false
            val r = Rect()
            n.getBoundsInScreen(r)
            r.width() > 20 && r.height() > 16 && r.top >= minTopY && r.bottom <= dm.heightPixels
        }
        val best = filtered.minByOrNull { n ->
            val txt = (n.text?.toString() ?: "").trim().lowercase()
            val desc = (n.contentDescription?.toString() ?: "").trim().lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            val exactPenalty = if (txt == q || desc == q) 0 else 5000
            exactPenalty + r.top
        } ?: return false

        return performNodeClick(best)
    }

    private fun clickBestVisibleMatching(
        keywords: List<String>,
        rejectKeywords: List<String>,
        targetYFrac: Float,
        targetXFrac: Float
    ): Boolean {
        val root = rootInActiveWindow ?: return false
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val targetX = screenW * targetXFrac
        val targetY = screenH * targetYFrac

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectVisibleCandidates(root, keywords, rejectKeywords, true, screenH, candidates, 0)
        if (candidates.isEmpty()) return false

        val best = candidates.minByOrNull { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            val txt = (n.text?.toString() ?: "").trim().lowercase()
            val desc = (n.contentDescription?.toString() ?: "").trim().lowercase()
            val isExact = keywords.any { k ->
                val kl = k.lowercase()
                txt == kl || desc == kl
            }
            val exactPenalty = if (isExact) 0f else 1200f
            val dy = abs(r.exactCenterY() - targetY)
            val dx = abs(r.exactCenterX() - targetX) * 0.35f
            exactPenalty + dy + dx
        } ?: return false

        return performNodeClick(best)
    }

    private fun collectVisibleCandidates(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        rejectKeywords: List<String>,
        enforceViewport: Boolean,
        maxBottomY: Int,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > 24 || out.size >= 40) return
        val dm = resources.displayMetrics
        val r = Rect()
        node.getBoundsInScreen(r)
        val onScreen = node.isVisibleToUser &&
            r.width() > 14 &&
            r.height() > 14 &&
            r.left >= 0 &&
            r.right <= dm.widthPixels + 10 &&
            r.bottom > 0 &&
            r.bottom <= maxBottomY &&
            (!enforceViewport || (r.top >= (dm.heightPixels * 0.08f).toInt() && r.bottom <= (dm.heightPixels * 0.96f).toInt()))

        if (onScreen) {
            val txt = (node.text?.toString() ?: "").trim().lowercase()
            val desc = (node.contentDescription?.toString() ?: "").trim().lowercase()
            val combined = "$txt $desc".trim()
            if (combined.isNotBlank()) {
                val rejected = rejectKeywords.any { rk ->
                    val rkl = rk.lowercase()
                    rkl.isNotBlank() && (txt == rkl || desc == rkl || combined.contains(rkl))
                }
                if (!rejected) {
                    val matched = keywords.any { kw ->
                        val kl = kw.lowercase()
                        kl.isNotBlank() && (txt == kl || desc == kl || txt.contains(kl) || desc.contains(kl))
                    }
                    if (matched) {
                        out.add(node)
                    }
                }
            }
        }
        for (i in 0 until node.childCount) {
            collectVisibleCandidates(node.getChild(i), keywords, rejectKeywords, enforceViewport, maxBottomY, out, depth + 1)
        }
    }

    private fun performNodeClick(target: AccessibilityNodeInfo): Boolean {
        var curr: AccessibilityNodeInfo? = target
        var steps = 0
        while (curr != null && steps < 6) {
            if (curr.isClickable && curr.isEnabled) {
                return curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            curr = curr.parent
            steps++
        }
        val bounds = Rect()
        target.getBoundsInScreen(bounds)
        return tapCoordinates(bounds.exactCenterX(), bounds.exactCenterY())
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
