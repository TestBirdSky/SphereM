package com.sphere.shortvideos.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.sphere.shortvideos.R
import java.lang.ref.SoftReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 原生 Canvas 全屏落钱粒子动画，替代原 2.5MB Lottie JSON，零第三方库依赖。
 * 按「一阵倾泻（约 2.5~3 秒自然落完）→ 停顿休息（2 秒，零渲染开销）→ 下一阵」节奏循环，避免持续满屏落钱造成视觉疲劳。
 */
class FallingMoneyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var restDurationMs: Long = DEFAULT_REST_DURATION_MS

    private class MoneyParticle(
        var spriteIndex: Int = 0,
        var baseX: Float = 0f,
        var y: Float = 0f,
        var speedY: Float = 0f,
        var driftX: Float = 0f,
        var swayAmp: Float = 0f,
        var swayOmega: Float = 0f,
        var swayPhase: Float = 0f,
        var baseScale: Float = 1f,
        var flutterOmega: Float = 0f,
        var flutterPhase: Float = 0f,
        var rotation: Float = 0f,
        var rotSpeed: Float = 0f,
        var margin: Float = 0f,
        var age: Float = 0f,
        var finished: Boolean = false,
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val drawMatrix = Matrix()
    private val random = Random(System.nanoTime())

    private var sprites: Array<Bitmap> = emptyArray()
    private val particles = Array(PARTICLE_COUNT) { MoneyParticle() }
    private var initialized = false
    private var active = false
    private var running = false
    private var lastFrameNanos = 0L

    private val nextWaveRunnable = Runnable {
        if (!active || !isAttachedToWindow || visibility != VISIBLE || windowVisibility != VISIBLE) return@Runnable
        launchWave()
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNanos == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, MAX_DT_SEC)
            }
            lastFrameNanos = frameTimeNanos
            val hasActiveParticles = step(dt)
            invalidate()
            if (hasActiveParticles) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                enterRestPhase()
            }
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun startAnimation() {
        if (active) return
        if (!isAttachedToWindow || visibility != VISIBLE) return
        ensureSprites()
        if (sprites.isEmpty()) return
        active = true
        if (width > 0 && height > 0) {
            launchWave()
        }
    }

    fun stopAnimation() {
        active = false
        running = false
        lastFrameNanos = 0L
        removeCallbacks(nextWaveRunnable)
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun launchWave() {
        if (!active || width <= 0 || height <= 0 || sprites.isEmpty()) return
        removeCallbacks(nextWaveRunnable)
        resetParticles(width.toFloat(), height.toFloat())
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun enterRestPhase() {
        running = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        removeCallbacks(nextWaveRunnable)
        if (active && isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) {
            postDelayed(nextWaveRunnable, restDurationMs.coerceAtLeast(300L))
        }
    }

    fun cancelAnimation() {
        stopAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) {
            startAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow && windowVisibility == VISIBLE) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isAttachedToWindow && this.visibility == VISIBLE) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            ensureSprites()
            if (sprites.isNotEmpty() && isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) {
                if (!active) {
                    startAnimation()
                } else if (!initialized) {
                    launchWave()
                }
            }
        }
    }

    private fun ensureSprites() {
        if (sprites.isNotEmpty()) return
        sprites = loadSprites(context)
    }

    private fun resetParticles(w: Float, h: Float) {
        for (i in particles.indices) {
            spawnParticle(particles[i], i, w, h, initialSpawn = true)
        }
        initialized = true
    }

    private fun spawnParticle(
        p: MoneyParticle,
        index: Int,
        w: Float,
        h: Float,
        initialSpawn: Boolean,
    ) {
        val spriteIndex = (index + random.nextInt(sprites.size)) % sprites.size
        val bmp = sprites[spriteIndex]
        // depth: 0f = 远处小且稍慢, 1f = 近处大且稍快（模拟景深层次）
        val depth = random.nextFloat()
        val targetFraction = lerp(0.068f, 0.145f, depth)
        val maxEdge = max(bmp.width, bmp.height).coerceAtLeast(1).toFloat()
        val baseScale = (targetFraction * w) / maxEdge
        val margin = (maxEdge * baseScale) * 0.72f

        // 分桶均匀铺满屏幕宽度，避免局部扎堆或空白带
        val col = index % COLUMN_BUCKETS
        val colWidth = w / COLUMN_BUCKETS
        val baseX = (col * colWidth + random.nextFloat() * colWidth).coerceIn(-margin * 0.3f, w + margin * 0.3f)

        val speedY = lerp(0.58f, 0.92f, depth) * h
        val driftX = (random.nextFloat() * 2f - 1f) * 0.028f * w
        val swayAmp = lerp(0.026f, 0.052f, random.nextFloat()) * w
        val swayFreq = lerp(0.60f, 1.15f, random.nextFloat())
        val flutterFreq = lerp(0.75f, 1.45f, random.nextFloat())

        p.spriteIndex = spriteIndex
        p.baseX = baseX
        p.speedY = speedY
        p.driftX = driftX
        p.swayAmp = swayAmp
        p.swayOmega = (2.0 * PI * swayFreq).toFloat()
        p.swayPhase = (random.nextFloat() * 2.0 * PI).toFloat()
        p.baseScale = baseScale
        p.flutterOmega = (2.0 * PI * flutterFreq).toFloat()
        p.flutterPhase = (random.nextFloat() * 2.0 * PI).toFloat()
        p.rotation = lerp(-45f, 45f, random.nextFloat())
        p.rotSpeed = lerp(-36f, 36f, random.nextFloat())
        p.margin = margin
        p.age = 0f
        p.finished = false

        p.y = if (initialSpawn) {
            // 首批 6 张紧贴顶部立即入场，其余按紧凑阶梯在顶部上方错峰倾泻，单波约 2.5~3 秒干净落完
            if (index < 6) {
                lerp(-margin, h * 0.04f, random.nextFloat())
            } else {
                val frac = (index - 6).toFloat() / (PARTICLE_COUNT - 6).coerceAtLeast(1)
                -margin - (frac * 0.72f + random.nextFloat() * 0.10f) * h
            }
        } else {
            -margin - random.nextFloat() * (h * 0.18f)
        }
    }

    private fun step(dt: Float): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || !initialized || sprites.isEmpty()) return false

        var hasActive = false
        for (i in particles.indices) {
            val p = particles[i]
            if (p.finished) continue
            p.age += dt
            p.y += p.speedY * dt
            p.baseX += p.driftX * dt
            p.rotation += p.rotSpeed * dt

            if (p.y - p.margin > h) {
                p.finished = true
            } else {
                hasActive = true
            }
        }
        return hasActive
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!initialized || sprites.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()

        for (p in particles) {
            if (p.finished) continue
            if (p.y + p.margin < 0f || p.y - p.margin > h) continue
            val bmp = sprites[p.spriteIndex]
            val swayX = sin((p.age * p.swayOmega + p.swayPhase).toDouble()).toFloat() * p.swayAmp
            val drawX = p.baseX + swayX
            if (drawX + p.margin < 0f || drawX - p.margin > w) continue

            // 轻微 X/Y 反向呼吸缩放，模拟钞票随风微卷与原动画的 scale 波动
            val flutter = sin((p.age * p.flutterOmega + p.flutterPhase).toDouble()).toFloat()
            val scaleX = p.baseScale * (1f + flutter * 0.055f)
            val scaleY = p.baseScale * (1f - cos((p.age * p.flutterOmega + p.flutterPhase).toDouble()).toFloat() * 0.045f)

            drawMatrix.reset()
            drawMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
            drawMatrix.postScale(scaleX, scaleY)
            drawMatrix.postRotate(p.rotation)
            drawMatrix.postTranslate(drawX, p.y)
            canvas.drawBitmap(bmp, drawMatrix, paint)
        }
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float {
        return start + (end - start) * fraction
    }

    companion object {
        private const val PARTICLE_COUNT = 32
        private const val COLUMN_BUCKETS = 8
        private const val MAX_DT_SEC = 0.05f
        private const val DEFAULT_REST_DURATION_MS = 2_000L

        private val SPRITE_RES_IDS = intArrayOf(
            R.drawable.ic_falling_money_1,
            R.drawable.ic_falling_money_2,
            R.drawable.ic_falling_money_3,
            R.drawable.ic_falling_money_4,
            R.drawable.ic_falling_money_5,
            R.drawable.ic_falling_money_6,
        )

        @Volatile
        private var cachedSprites: SoftReference<Array<Bitmap>>? = null

        private fun loadSprites(context: Context): Array<Bitmap> {
            cachedSprites?.get()?.let { cached ->
                if (cached.size == SPRITE_RES_IDS.size && cached.none { it.isRecycled }) {
                    return cached
                }
            }
            val res = context.applicationContext.resources
            val opts = BitmapFactory.Options().apply { inScaled = false }
            val loaded = ArrayList<Bitmap>(SPRITE_RES_IDS.size)
            for (resId in SPRITE_RES_IDS) {
                BitmapFactory.decodeResource(res, resId, opts)?.let { loaded.add(it) }
            }
            val array = loaded.toTypedArray()
            if (array.isNotEmpty()) {
                cachedSprites = SoftReference(array)
            }
            return array
        }
    }
}
