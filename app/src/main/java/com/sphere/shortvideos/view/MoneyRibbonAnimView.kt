package com.sphere.shortvideos.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import com.sphere.shortvideos.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 方案 B：双轨 S 型钞票彩带 + 3D 翻飞 + 金色星点拖尾 + 飘字 (+金额)
 * 单个全屏透明覆盖层，基于 Canvas 60fps 绘制，动画结束自动从父容器移除。
 */
class MoneyRibbonAnimView(context: Context) : View(context) {

    private data class BillParticle(
        val delayMs: Long,
        val flyDurMs: Long,
        val sx: Float,
        val sy: Float,
        val c1x: Float,
        val c1y: Float,
        val c2x: Float,
        val c2y: Float,
        val ex: Float,
        val ey: Float,
        val baseScale: Float,
        val rot0Deg: Float,
        val rotDeltaDeg: Float,
        val flipPhase: Float,
        val bitmapIndex: Int,
        var hit: Boolean = false,
    )

    private data class Sparkle(
        var x: Float,
        var y: Float,
        val vx: Float,
        val vy: Float,
        var life: Float,
        val radius: Float,
        val warmGold: Boolean,
    )

    private data class FloatLabel(
        val x: Float,
        val y: Float,
        val text: String,
        val startMs: Long,
        val durationMs: Long,
    )

    private val density = resources.displayMetrics.density
    private val bills = mutableListOf<BillParticle>()
    private val sparkles = mutableListOf<Sparkle>()
    private var floatLabel: FloatLabel? = null

    private var startTimeMs = 0L
    private var running = false
    private var firstHitFired = false
    private var lastHitCallbackMs = 0L
    private var targetHitX = 0f
    private var targetHitY = 0f

    private var onFirstHit: (() -> Unit)? = null
    private var onWaveHit: (() -> Unit)? = null
    private var onComplete: (() -> Unit)? = null

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4.5f * density
        color = Color.argb(220, 56, 26, 0)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val textFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFE44D")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val drawMatrix = Matrix()

    private var bitmaps: List<Bitmap> = emptyList()

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            invalidate()
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        elevation = 999f
    }

    fun start(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        isLarge: Boolean,
        deltaText: String?,
        onFirstHit: (() -> Unit)? = null,
        onWaveHit: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null,
    ) {
        this.onFirstHit = onFirstHit
        this.onWaveHit = onWaveHit
        this.onComplete = onComplete
        this.targetHitX = endX
        this.targetHitY = endY
        this.firstHitFired = false
        this.lastHitCallbackMs = 0L

        bitmaps = getCachedBitmaps(context, density)
        if (bitmaps.isEmpty()) {
            onFirstHit?.invoke()
            onComplete?.invoke()
            detachSelf()
            return
        }

        bills.clear()
        sparkles.clear()

        val count = if (isLarge) 18 else 10
        val stepDelayMs = if (isLarge) 32L else 38L
        val baseFlyDurMs = if (isLarge) 680L else 620L

        val dx = endX - startX
        val dy = endY - startY
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        // 垂直于起终点连线的法向量，保证无论对角线（播放页）还是近纵向（For You/任务页）都能拉出优雅双轨 S 曲线
        val nx = -dy / dist
        val ny = dx / dist
        val sway = max(dist * 0.34f, 92f * density)

        for (i in 0 until count) {
            val upper = i % 2 == 0
            val sign = if (upper) 1f else -1f
            val jitter1 = Random.nextFloat() * 24f * density - 12f * density
            val jitter2 = Random.nextFloat() * 24f * density - 12f * density

            val c1x = startX + dx * 0.30f + nx * (sway * 0.95f * sign) + jitter1
            val c1y = startY + dy * 0.30f + ny * (sway * 0.95f * sign) + jitter1 * 0.5f
            val c2x = startX + dx * 0.72f + nx * (-sway * 0.45f * sign) + jitter2
            val c2y = startY + dy * 0.72f + ny * (-sway * 0.45f * sign) + jitter2 * 0.5f

            bills.add(
                BillParticle(
                    delayMs = i * stepDelayMs,
                    flyDurMs = baseFlyDurMs + Random.nextLong(-35L, 45L),
                    sx = startX + Random.nextFloat() * 10f * density - 5f * density,
                    sy = startY + Random.nextFloat() * 10f * density - 5f * density,
                    c1x = c1x,
                    c1y = c1y,
                    c2x = c2x,
                    c2y = c2y,
                    ex = endX,
                    ey = endY,
                    baseScale = Random.nextFloat() * 0.28f + 0.92f,
                    rot0Deg = Random.nextFloat() * 50f - 25f,
                    rotDeltaDeg = (if (upper) 1f else -1f) * (105f + Random.nextFloat() * 50f),
                    flipPhase = Random.nextFloat() * (PI * 2.0).toFloat(),
                    bitmapIndex = i % bitmaps.size,
                )
            )
        }

        val cleanLabel = deltaText?.trim().orEmpty()
        floatLabel = if (cleanLabel.isNotEmpty()) {
            val fontSizePx = (if (isLarge) 22f else 18f) * density
            textStrokePaint.textSize = fontSizePx
            textFillPaint.textSize = fontSizePx
            val halfTextW = textFillPaint.measureText(cleanLabel) * 0.5f + 16f * density
            val screenW = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
            val safeX = startX.coerceIn(halfTextW, (screenW - halfTextW).coerceAtLeast(halfTextW))
            val safeY = (startY - 26f * density).coerceAtLeast(56f * density)
            FloatLabel(
                x = safeX,
                y = safeY,
                text = cleanLabel,
                startMs = 30L,
                durationMs = if (isLarge) 900L else 780L,
            )
        } else {
            null
        }

        startTimeMs = SystemClock.uptimeMillis()
        running = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!running) return

        val now = SystemClock.uptimeMillis()
        val elapsed = now - startTimeMs
        var anyBillAlive = false

        for (i in 0 until bills.size) {
            val p = bills[i]
            val t = elapsed - p.delayMs
            if (t < 0L) {
                anyBillAlive = true
                continue
            }
            if (p.hit) continue

            val ft = (t.toFloat() / p.flyDurMs.toFloat()).coerceIn(0f, 1f)
            if (ft >= 1f) {
                p.hit = true
                handleBillHit(now)
                continue
            }

            anyBillAlive = true
            val k = easeInOutQuad(ft)
            val x = cubicBezier(p.sx, p.c1x, p.c2x, p.ex, k)
            val y = cubicBezier(p.sy, p.c1y, p.c2y, p.ey, k)

            val scale = p.baseScale * (0.52f + 0.68f * sin(ft * PI * 0.78).toFloat())
            var flipX = cos(p.flipPhase + ft * PI * 3.2).toFloat()
            if (abs(flipX) < 0.2f) flipX = if (flipX < 0f) -0.2f else 0.2f
            val rotDeg = p.rot0Deg + p.rotDeltaDeg * ft
            val alpha = if (ft > 0.88f) ((1f - ft) / 0.12f).coerceIn(0f, 1f) else 1f

            val bmp = bitmaps[p.bitmapIndex]
            drawMatrix.reset()
            drawMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
            drawMatrix.postScale(scale * flipX, scale)
            drawMatrix.postRotate(rotDeg)
            drawMatrix.postTranslate(x, y)

            bitmapPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)

            // 金色星点拖尾
            if (ft < 0.90f && sparkles.size < MAX_SPARKLES && Random.nextFloat() < 0.38f) {
                sparkles.add(
                    Sparkle(
                        x = x + (Random.nextFloat() - 0.5f) * 8f * density,
                        y = y + (Random.nextFloat() - 0.5f) * 8f * density,
                        vx = (Random.nextFloat() - 0.5f) * 1.1f * density,
                        vy = (Random.nextFloat() - 0.5f) * 1.1f * density,
                        life = 0.75f,
                        radius = (1.6f + Random.nextFloat() * 1.8f) * density,
                        warmGold = Random.nextBoolean(),
                    )
                )
            }
        }

        // 绘制并更新星点粒子
        for (i in sparkles.size - 1 downTo 0) {
            val s = sparkles[i]
            s.x += s.vx
            s.y += s.vy
            s.life -= 0.045f
            if (s.life <= 0f) {
                sparkles.removeAt(i)
                continue
            }
            sparklePaint.color = if (s.warmGold) COLOR_SPARKLE_GOLD else COLOR_SPARKLE_LIGHT
            sparklePaint.alpha = (s.life.coerceIn(0f, 1f) * 255f).toInt()
            canvas.drawCircle(s.x, s.y, s.radius * (0.5f + 0.5f * s.life), sparklePaint)
        }

        // 绘制上浮 +金额 飘字
        var labelAlive = false
        val label = floatLabel
        if (label != null) {
            val lt = elapsed - label.startMs
            if (lt < label.durationMs) {
                labelAlive = true
                if (lt >= 0L) {
                    val k = (lt.toFloat() / label.durationMs.toFloat()).coerceIn(0f, 1f)
                    val fy = label.y - easeOutCubic(k) * 56f * density
                    val alpha = when {
                        k < 0.18f -> k / 0.18f
                        k > 0.70f -> (1f - k) / 0.30f
                        else -> 1f
                    }.coerceIn(0f, 1f)
                    val textScale = if (k < 0.22f) {
                        0.65f + 0.48f * easeOutCubic(k / 0.22f)
                    } else {
                        1.13f - 0.08f * ((k - 0.22f) / 0.78f)
                    }
                    val alphaInt = (alpha * 255f).toInt()
                    textStrokePaint.alpha = (alpha * 220f).toInt()
                    textFillPaint.alpha = alphaInt
                    canvas.save()
                    canvas.translate(label.x, fy)
                    canvas.scale(textScale, textScale)
                    canvas.drawText(label.text, 0f, 0f, textStrokePaint)
                    canvas.drawText(label.text, 0f, 0f, textFillPaint)
                    canvas.restore()
                }
            }
        }

        if (anyBillAlive || sparkles.isNotEmpty() || labelAlive) {
            postOnAnimation(frameRunnable)
        } else {
            running = false
            onComplete?.invoke()
            detachSelf()
        }
    }

    private fun handleBillHit(now: Long) {
        if (!firstHitFired) {
            firstHitFired = true
            onFirstHit?.invoke()
        }
        if (now - lastHitCallbackMs >= 75L) {
            lastHitCallbackMs = now
            onWaveHit?.invoke()
            // 落袋时在目标处爆开 3 颗金色星点
            for (k in 0 until 3) {
                if (sparkles.size >= MAX_SPARKLES) break
                val ang = Random.nextFloat() * (PI * 2.0).toFloat()
                val spd = (1.6f + Random.nextFloat() * 2.4f) * density
                sparkles.add(
                    Sparkle(
                        x = targetHitX,
                        y = targetHitY,
                        vx = cos(ang) * spd,
                        vy = sin(ang) * spd,
                        life = 1.0f,
                        radius = (2.2f + Random.nextFloat() * 1.8f) * density,
                        warmGold = true,
                    )
                )
            }
        }
    }

    private fun detachSelf() {
        removeCallbacks(frameRunnable)
        post {
            (parent as? ViewGroup)?.removeView(this)
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    private fun cubicBezier(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val u = 1f - t
        return u * u * u * p0 + 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t * p3
    }

    private fun easeInOutQuad(t: Float): Float =
        if (t < 0.5f) 2f * t * t else 1f - ((-2f * t + 2f) * (-2f * t + 2f)) * 0.5f

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    companion object {
        private const val MAX_SPARKLES = 90
        private val COLOR_SPARKLE_GOLD = Color.parseColor("#FFE44D")
        private val COLOR_SPARKLE_LIGHT = Color.parseColor("#FFF8B8")

        private val BILL_DRAWABLE_IDS = listOf(
            R.drawable.ic_fly_money1,
            R.drawable.ic_fly_money2,
            R.drawable.ic_fly_money3,
            R.drawable.ic_fly_money4,
        )

        @Volatile
        private var cachedBitmaps: List<Bitmap>? = null

        private fun getCachedBitmaps(context: Context, density: Float): List<Bitmap> {
            cachedBitmaps?.takeIf { list -> list.isNotEmpty() && list.none { it.isRecycled } }?.let { return it }
            val targetWidthPx = (44f * density).toInt().coerceAtLeast(48)
            val appRes = context.applicationContext.resources
            val decoded = BILL_DRAWABLE_IDS.mapNotNull { resId ->
                runCatching {
                    val raw = BitmapFactory.decodeResource(appRes, resId) ?: return@runCatching null
                    val ratio = raw.height.toFloat() / raw.width.toFloat().coerceAtLeast(1f)
                    val targetHeightPx = (targetWidthPx * ratio).toInt().coerceAtLeast(24)
                    if (raw.width == targetWidthPx && raw.height == targetHeightPx) {
                        raw
                    } else {
                        Bitmap.createScaledBitmap(raw, targetWidthPx, targetHeightPx, true).also {
                            if (it !== raw) raw.recycle()
                        }
                    }
                }.getOrNull()
            }
            cachedBitmaps = decoded
            return decoded
        }
    }
}
