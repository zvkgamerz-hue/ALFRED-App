package com.alfred.app

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.MotionEvent
import android.view.SurfaceHolder
import kotlin.math.*

class AlfredLiveWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = AlfredEngine()

    inner class AlfredEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private val drawRunnable = Runnable { drawFrame() }
        private var visible = false
        private var width = 1080
        private var height = 2400
        private var time = 0f
        private var touchOffsetX = 0f
        private var touchOffsetY = 0f
        private var targetOffsetX = 0f
        private var targetOffsetY = 0f
        private var smoothVoice = 0f
        private var rippleRadius = 0f
        private var rippleAlpha = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.22f
        }

        private val particles = Array(120) { i ->
            FloatArray(4) { j ->
                when (j) {
                    0 -> (i * 137.5f) % 360f
                    1 -> 0.45f + (i % 13) * 0.095f
                    2 -> ((i % 11) - 5) * 0.26f
                    else -> 0.35f + (i % 7) * 0.14f
                }
            }
        }

        private fun readState(): Triple<Boolean, Float, Boolean> {
            return try {
                val prefs = getSharedPreferences("alfred_wallpaper", Context.MODE_PRIVATE)
                val villain = prefs.getString("persona", "alfred") == "villain"
                val level = prefs.getInt("voice_level", 0).coerceIn(0, 100) / 100f
                val speaking = prefs.getInt("voice_speaking", 0) == 1
                Triple(villain, level, speaking)
            } catch (_: Exception) {
                Triple(false, 0f, false)
            }
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (visible) handler.post(drawRunnable)
            else handler.removeCallbacks(drawRunnable)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w.coerceAtLeast(1)
            height = h.coerceAtLeast(1)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            visible = false
            handler.removeCallbacks(drawRunnable)
        }

        override fun onTouchEvent(event: MotionEvent) {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    rippleRadius = 0.12f
                    rippleAlpha = 1f
                    targetOffsetX = (event.x / width - 0.5f) * 0.9f
                    targetOffsetY = (event.y / height - 0.5f) * 0.7f
                }
                MotionEvent.ACTION_MOVE -> {
                    targetOffsetX = (event.x / width - 0.5f) * 0.9f
                    targetOffsetY = (event.y / height - 0.5f) * 0.7f
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    targetOffsetX = 0f
                    targetOffsetY = 0f
                }
            }
            super.onTouchEvent(event)
        }

        private fun project3D(
            x: Float, y: Float, z: Float,
            rotX: Float, rotY: Float,
            cx: Float, cy: Float, fov: Float
        ): FloatArray {
            val cosY = cos(rotY); val sinY = sin(rotY)
            val x1 = x * cosY - z * sinY
            val z1 = x * sinY + z * cosY
            val cosX = cos(rotX); val sinX = sin(rotX)
            val y2 = y * cosX - z1 * sinX
            val z2 = y * sinX + z1 * cosX
            val scale = fov / (fov + z2 + 3.4f)
            return floatArrayOf(cx + x1 * scale, cy + y2 * scale, scale)
        }

        private fun drawRing3D(
            canvas: Canvas, radius: Float,
            rotX: Float, rotY: Float, rotZ: Float,
            cx: Float, cy: Float, fov: Float,
            color: Int, strokeWidth: Float,
            segments: Int = 64, dashed: Boolean = false
        ) {
            linePaint.color = color
            linePaint.strokeWidth = strokeWidth
            val path = Path()
            val cosZ = cos(rotZ); val sinZ = sin(rotZ)
            var penDown = false
            for (i in 0..segments) {
                if (dashed && (i % 4 == 2 || i % 4 == 3)) {
                    penDown = false
                    continue
                }
                val a = (i.toFloat() / segments) * (Math.PI * 2.0).toFloat()
                val lx = cos(a) * radius
                val ly = sin(a) * radius
                val rx = lx * cosZ - ly * sinZ
                val ry = lx * sinZ + ly * cosZ
                val p = project3D(rx, ry, 0f, rotX, rotY, cx, cy, fov)
                if (!penDown) {
                    path.moveTo(p[0], p[1])
                    penDown = true
                } else {
                    path.lineTo(p[0], p[1])
                }
            }
            canvas.drawPath(path, linePaint)
        }

        private fun drawFrame() {
            if (!visible) return
            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas()
                if (canvas != null) render(canvas)
            } catch (_: Exception) {
            } finally {
                if (canvas != null) {
                    try { holder.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
                }
            }
            if (visible) handler.postDelayed(drawRunnable, 16L)
        }

        private fun render(canvas: Canvas) {
            val (villain, targetVoice, speaking) = readState()
            smoothVoice += (targetVoice - smoothVoice) * 0.22f
            val boost = smoothVoice + (if (speaking) 0.45f else 0f)
            val speed = 1f + boost * 1.45f
            time += 0.017f * speed

            touchOffsetX += (targetOffsetX - touchOffsetX) * 0.09f
            touchOffsetY += (targetOffsetY - touchOffsetY) * 0.09f

            if (rippleAlpha > 0f) {
                rippleRadius += 0.048f
                rippleAlpha = (rippleAlpha - 0.025f).coerceAtLeast(0f)
            }

            val rP = if (villain) 255 else 0
            val gP = if (villain) 24 else 235
            val bP = if (villain) 58 else 255
            val primary = Color.rgb(rP, gP, bP)

            val rS = if (villain) 255 else 56
            val gS = if (villain) 110 else 189
            val bS = if (villain) 20 else 248
            val secondary = Color.rgb(rS, gS, bS)

            val bgCenter = if (villain) Color.rgb(48, 4, 12) else Color.rgb(6, 30, 56)
            val bgEdge = if (villain) Color.rgb(4, 1, 2) else Color.rgb(2, 5, 14)

            val cx = width * 0.5f + touchOffsetX * width * 0.08f
            val cy = height * 0.45f + touchOffsetY * height * 0.06f
            val baseR = min(width, height) * 0.34f
            val fov = baseR * 3.15f
            val pulse = 1f + sin(time * 2.5f) * 0.04f + boost * 0.14f

            // Deep atmospheric backdrop
            bgPaint.shader = RadialGradient(
                cx, cy, max(width, height) * 0.78f,
                intArrayOf(bgCenter, bgEdge), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // 3D perspective floor grid
            linePaint.color = Color.argb(38, rP, gP, bP)
            linePaint.strokeWidth = 2f
            val horizonY = height * 0.70f
            for (gx in -5..5) {
                val topX = width * 0.5f + gx * (width * 0.06f)
                val botX = width * 0.5f + gx * (width * 0.25f)
                canvas.drawLine(topX, horizonY, botX, height.toFloat(), linePaint)
            }
            for (gy in 0..7) {
                val t = gy / 7f
                val y = horizonY + (height - horizonY) * (t * t)
                canvas.drawLine(0f, y, width.toFloat(), y, linePaint)
            }

            // Intense radial plasma glow
            bgPaint.shader = RadialGradient(
                cx, cy, baseR * 1.45f * pulse,
                intArrayOf(
                    Color.argb((125 + boost * 75).toInt().coerceAtMost(220), rP, gP, bP),
                    Color.argb(42, rS, gS, bS),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseR * 1.45f * pulse, bgPaint)
            bgPaint.shader = null

            val tiltX = touchOffsetY * 1.05f + sin(time * 0.38f) * 0.22f
            val tiltY = touchOffsetX * 1.05f + cos(time * 0.32f) * 0.24f

            // Outer rotating 48-tick compass ring (360° wheel frame)
            val tickCount = 48
            for (i in 0 until tickCount) {
                val a = (i.toFloat() / tickCount) * (Math.PI * 2.0).toFloat() + time * 0.24f
                val isMajor = i % 4 == 0
                val rIn = if (isMajor) 1.18f else 1.24f
                val rOut = 1.32f + (if (isMajor) boost * 0.08f else 0f)
                val p1 = project3D(cos(a) * rIn, sin(a) * rIn, 0f, tiltX * 0.6f, tiltY * 0.6f, cx, cy, fov)
                val p2 = project3D(cos(a) * rOut, sin(a) * rOut, 0f, tiltX * 0.6f, tiltY * 0.6f, cx, cy, fov)
                linePaint.color = Color.argb(if (isMajor) 230 else 115, rP, gP, bP)
                linePaint.strokeWidth = if (isMajor) 5.5f else 2.5f
                canvas.drawLine(p1[0], p1[1], p2[0], p2[1], linePaint)
            }

            // Heavy spinning Arc-Reactor segmented turbine wheel (12 3D blocks)
            val wheelBlocks = 12
            val wheelRot = -time * 0.62f
            for (i in 0 until wheelBlocks) {
                val a0 = (i.toFloat() / wheelBlocks) * (Math.PI * 2.0).toFloat() + wheelRot
                val a1 = a0 + 0.34f
                val rIn = 0.80f * pulse
                val rOut = 1.04f * pulse
                val p1 = project3D(cos(a0) * rIn, sin(a0) * rIn, 0.08f, tiltX, tiltY, cx, cy, fov)
                val p2 = project3D(cos(a0) * rOut, sin(a0) * rOut, 0.08f, tiltX, tiltY, cx, cy, fov)
                val p3 = project3D(cos(a1) * rOut, sin(a1) * rOut, 0.08f, tiltX, tiltY, cx, cy, fov)
                val p4 = project3D(cos(a1) * rIn, sin(a1) * rIn, 0.08f, tiltX, tiltY, cx, cy, fov)
                val blockPath = Path().apply {
                    moveTo(p1[0], p1[1]); lineTo(p2[0], p2[1])
                    lineTo(p3[0], p3[1]); lineTo(p4[0], p4[1]); close()
                }
                fillPaint.color = if (i % 2 == 0)
                    Color.argb((195 + boost * 55).toInt().coerceAtMost(250), rP, gP, bP)
                else
                    Color.argb(175, 22, 34, 48)
                canvas.drawPath(blockPath, fillPaint)
                linePaint.color = Color.argb(235, 255, 255, 255)
                linePaint.strokeWidth = 2.2f
                canvas.drawPath(blockPath, linePaint)
            }

            // Counter-rotating 24 inner turbine teeth / blades
            for (i in 0 until 24) {
                val a = (i.toFloat() / 24f) * (Math.PI * 2.0).toFloat() + time * 1.15f
                val p1 = project3D(cos(a) * 0.56f, sin(a) * 0.56f, -0.05f, tiltX, tiltY, cx, cy, fov)
                val p2 = project3D(cos(a) * 0.72f, sin(a) * 0.72f, -0.05f, tiltX, tiltY, cx, cy, fov)
                linePaint.color = Color.argb(215, rS, gS, bS)
                linePaint.strokeWidth = 5f
                canvas.drawLine(p1[0], p1[1], p2[0], p2[1], linePaint)
            }

            // 3 nested 360° gyroscopic orbital rings
            drawRing3D(canvas, 1.38f * pulse, tiltX + 0.55f + time * 0.35f, tiltY + time * 0.45f, time * 0.2f, cx, cy, fov, Color.argb(165, rP, gP, bP), 5f, dashed = true)
            drawRing3D(canvas, 1.12f * pulse, tiltX - 0.65f - time * 0.48f, tiltY + time * 0.58f, -time * 0.3f, cx, cy, fov, primary, 6.5f)
            drawRing3D(canvas, 0.72f, tiltX + time * 0.65f, tiltY - time * 0.85f, time * 0.55f, cx, cy, fov, Color.argb(235, 255, 255, 255), 3.2f, dashed = true)

            // Live circular VOICE EQUALIZER ring (jumps when you or ALFRED speak!)
            val eqBars = 36
            for (i in 0 until eqBars) {
                val a = (i.toFloat() / eqBars) * (Math.PI * 2.0).toFloat() - time * 0.3f
                val wave = abs(sin(time * 7f + i * 0.65f))
                val barLen = 0.04f + boost * (0.14f + wave * 0.24f) + wave * 0.03f
                val rStart = 1.44f
                val p1 = project3D(cos(a) * rStart, sin(a) * rStart, 0f, tiltX * 0.4f, tiltY * 0.4f, cx, cy, fov)
                val p2 = project3D(cos(a) * (rStart + barLen), sin(a) * (rStart + barLen), 0f, tiltX * 0.4f, tiltY * 0.4f, cx, cy, fov)
                linePaint.color = if (boost > 0.2f) Color.argb(235, 255, 255, 255) else Color.argb(120, rP, gP, bP)
                linePaint.strokeWidth = 4.5f
                canvas.drawLine(p1[0], p1[1], p2[0], p2[1], linePaint)
            }

            // Orbiting 3D sparks / embers
            for (pt in particles) {
                val angle = (pt[0] * Math.PI / 180.0).toFloat() + time * pt[3]
                val rad = pt[1] * (1.28f + boost * 0.28f)
                val p = project3D(
                    cos(angle) * rad, sin(angle) * rad * 0.85f,
                    pt[2] + sin(angle * 2f) * 0.32f,
                    tiltX * 0.8f, tiltY * 0.8f, cx, cy, fov
                )
                val alpha = (80 + (p[2] / (fov / 3.4f)) * 175).toInt().coerceIn(50, 250)
                fillPaint.color = if (alpha > 200) Color.argb(alpha, 255, 255, 255) else Color.argb(alpha, rP, gP, bP)
                val size = (2f + (p[2] / (fov / 3.4f)) * (4.2f + boost * 2.5f)).coerceIn(2f, 8.5f)
                canvas.drawCircle(p[0], p[1], size, fillPaint)
            }

            // Hexagonal core lattice & bright central plasma eye
            val hexPath = Path()
            for (i in 0..6) {
                val a = (i.toFloat() / 6f) * (Math.PI * 2.0).toFloat() + time * 0.8f
                val p = project3D(cos(a) * 0.36f * pulse, sin(a) * 0.36f * pulse, 0.1f, tiltX, tiltY, cx, cy, fov)
                if (i == 0) hexPath.moveTo(p[0], p[1]) else hexPath.lineTo(p[0], p[1])
            }
            fillPaint.color = Color.argb(200, rP, gP, bP)
            canvas.drawPath(hexPath, fillPaint)
            linePaint.color = Color.WHITE
            linePaint.strokeWidth = 4f
            canvas.drawPath(hexPath, linePaint)

            fillPaint.color = Color.argb(250, 255, 255, 255)
            canvas.drawCircle(cx, cy, baseR * (0.11f + boost * 0.05f), fillPaint)

            // Touch shockwave ripple
            if (rippleAlpha > 0f) {
                linePaint.color = Color.argb((rippleAlpha * 230).toInt(), rP, gP, bP)
                linePaint.strokeWidth = 6f * rippleAlpha + 2f
                canvas.drawCircle(cx, cy, baseR * rippleRadius * 1.9f, linePaint)
            }

            // Subtle glowing persona label below wheel
            textPaint.color = Color.argb(215, rP, gP, bP)
            textPaint.textSize = baseR * 0.135f
            val label = if (villain) "VILLAIN CORE" else "ALFRED CORE"
            canvas.drawText(label, cx, cy + baseR * 1.05f, textPaint)
        }
    }
}
