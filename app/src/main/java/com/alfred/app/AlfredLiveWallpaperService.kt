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

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val particles = Array(90) { i ->
            FloatArray(4) { j ->
                when (j) {
                    0 -> (i * 137.5f) % 360f
                    1 -> 0.52f + (i % 9) * 0.085f
                    2 -> ((i % 7) - 3) * 0.22f
                    else -> 0.4f + (i % 5) * 0.16f
                }
            }
        }

        private fun isVillainMode(): Boolean {
            return try {
                val prefs = getSharedPreferences("alfred_wallpaper", Context.MODE_PRIVATE)
                prefs.getString("persona", "alfred") == "villain"
            } catch (_: Exception) {
                false
            }
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (visible) {
                handler.post(drawRunnable)
            } else {
                handler.removeCallbacks(drawRunnable)
            }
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
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_DOWN -> {
                    targetOffsetX = (event.x / width - 0.5f) * 0.6f
                    targetOffsetY = (event.y / height - 0.5f) * 0.4f
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    targetOffsetX = 0f
                    targetOffsetY = 0f
                }
            }
            super.onTouchEvent(event)
        }

        private fun project3D(
            x: Float,
            y: Float,
            z: Float,
            rotX: Float,
            rotY: Float,
            cx: Float,
            cy: Float,
            fov: Float
        ): FloatArray {
            val cosY = cos(rotY)
            val sinY = sin(rotY)
            val x1 = x * cosY - z * sinY
            val z1 = x * sinY + z * cosY

            val cosX = cos(rotX)
            val sinX = sin(rotX)
            val y2 = y * cosX - z1 * sinX
            val z2 = y * sinX + z1 * cosX

            val scale = fov / (fov + z2 + 3.2f)
            return floatArrayOf(cx + x1 * scale, cy + y2 * scale, scale)
        }

        private fun drawRing3D(
            canvas: Canvas,
            radius: Float,
            rotX: Float,
            rotY: Float,
            cx: Float,
            cy: Float,
            fov: Float,
            color: Int,
            strokeWidth: Float,
            segments: Int = 56,
            dashed: Boolean = false
        ) {
            linePaint.color = color
            linePaint.strokeWidth = strokeWidth
            val path = Path()
            for (i in 0..segments) {
                if (dashed && (i % 4 == 2 || i % 4 == 3)) continue
                val a = (i.toFloat() / segments) * (Math.PI * 2.0).toFloat()
                val p = project3D(cos(a) * radius, sin(a) * radius, 0f, rotX, rotY, cx, cy, fov)
                if (i == 0 || (dashed && i % 4 == 0)) {
                    path.moveTo(p[0], p[1])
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
                if (canvas != null) {
                    render(canvas)
                }
            } catch (_: Exception) {
            } finally {
                if (canvas != null) {
                    try {
                        holder.unlockCanvasAndPost(canvas)
                    } catch (_: Exception) {}
                }
            }
            if (visible) {
                handler.postDelayed(drawRunnable, 16L)
            }
        }

        private fun render(canvas: Canvas) {
            time += 0.018f
            touchOffsetX += (targetOffsetX - touchOffsetX) * 0.08f
            touchOffsetY += (targetOffsetY - touchOffsetY) * 0.08f

            val villain = isVillainMode()
            val primary = if (villain) Color.rgb(255, 28, 56) else Color.rgb(0, 232, 255)
            val secondary = if (villain) Color.rgb(255, 102, 24) else Color.rgb(56, 189, 248)
            val bgCenter = if (villain) Color.rgb(42, 4, 10) else Color.rgb(5, 24, 46)
            val bgEdge = if (villain) Color.rgb(4, 1, 2) else Color.rgb(2, 6, 16)

            val cx = width * 0.5f + touchOffsetX * width * 0.08f
            val cy = height * 0.44f + touchOffsetY * height * 0.06f
            val baseR = min(width, height) * 0.30f
            val fov = baseR * 3.1f

            bgPaint.shader = RadialGradient(
                cx, cy, max(width, height) * 0.72f,
                intArrayOf(bgCenter, bgEdge),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            val pulse = 1f + sin(time * 2.4f) * 0.06f
            bgPaint.shader = RadialGradient(
                cx, cy, baseR * 1.1f * pulse,
                intArrayOf(
                    Color.argb(120, Color.red(primary), Color.green(primary), Color.blue(primary)),
                    Color.argb(30, Color.red(secondary), Color.green(secondary), Color.blue(secondary)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, baseR * 1.1f * pulse, bgPaint)
            bgPaint.shader = null

            val rx = touchOffsetY * 1.2f
            val ry = touchOffsetX * 1.2f
            drawRing3D(canvas, 1.18f * pulse, 0.65f + rx + sin(time * 0.5f) * 0.15f, time * 0.45f + ry, cx, cy, fov, Color.argb(150, Color.red(primary), Color.green(primary), Color.blue(primary)), 4f, dashed = true)
            drawRing3D(canvas, 0.96f, -0.55f + rx + time * 0.35f, time * 0.62f + ry, cx, cy, fov, Color.argb(210, Color.red(primary), Color.green(primary), Color.blue(primary)), 6f)
            drawRing3D(canvas, 0.74f, time * 0.55f + rx, -time * 0.8f + ry, cx, cy, fov, Color.argb(220, Color.red(secondary), Color.green(secondary), Color.blue(secondary)), 5f)
            drawRing3D(canvas, 0.48f, -time * 0.9f + rx, time * 1.05f + ry, cx, cy, fov, Color.argb(245, 255, 255, 255), 3.5f, dashed = true)

            for (pt in particles) {
                val angle = (pt[0] * Math.PI / 180.0).toFloat() + time * pt[3]
                val rad = pt[1] * 1.45f
                val zTilt = pt[2]
                val p = project3D(cos(angle) * rad, sin(angle) * rad * 0.82f, zTilt + sin(angle * 2f) * 0.25f, rx * 0.7f, ry * 0.7f, cx, cy, fov)
                val alpha = (90 + (p[2] / (fov / 3.2f)) * 165).toInt().coerceIn(55, 240)
                dotPaint.color = Color.argb(alpha, Color.red(primary), Color.green(primary), Color.blue(primary))
                val size = (2.2f + (p[2] / (fov / 3.2f)) * 4.5f).coerceIn(2f, 7f)
                canvas.drawCircle(p[0], p[1], size, dotPaint)
            }

            dotPaint.color = Color.argb(235, 255, 255, 255)
            canvas.drawCircle(cx, cy, baseR * 0.14f * pulse, dotPaint)
            linePaint.color = primary
            linePaint.strokeWidth = 7f
            canvas.drawCircle(cx, cy, baseR * 0.24f * pulse, linePaint)
        }
    }
}
