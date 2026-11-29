package com.piezmaker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Phira `extra.json` 的 effects（异象）渲染器。
 *
 * FRPHI 的谱面是 Canvas 画的，这里不做 GLSL，而是把打歌画面先画到一张小一点的
 * Bitmap 上，再用 Canvas 的 drawBitmapMesh / ColorMatrix / 渐变近似 Phira 的 10 个预设。
 * **只在 Autoplay / PLAY / 自己打时使用，编辑界面不渲染。**
 *
 * 效果按 Phira 的顺序串起来：前一个效果的输出是后一个的输入。
 */
class PezEffectRenderer {

    private companion object {
        /** 异象离屏分辨率（相对屏幕），0.5 兼顾效果和性能 */
        const val FX_SCALE = 0.5f

        /** RPE easing：只实现常用的前 16 种，其余按线性处理 */
        fun ease(type: Int, u0: Float): Float {
            val u = u0.coerceIn(0f, 1f)
            return when (type) {
                1, 2 -> u
                3 -> sin(u * Math.PI.toFloat() / 2f)
                4 -> 1f - cos(u * Math.PI.toFloat() / 2f)
                5 -> 1f - (1f - u) * (1f - u)
                6 -> u * u
                7 -> (1f - cos(u * Math.PI.toFloat())) / 2f
                8 -> if (u < 0.5f) 2f * u * u else 1f - 2f * (1f - u) * (1f - u)
                9 -> 1f - (1f - u).pow(3)
                10 -> u.pow(3)
                11 -> 1f - (1f - u).pow(4)
                12 -> u.pow(4)
                13 -> if (u < 0.5f) 4f * u.pow(3) else 1f - (-2f * u + 2f).pow(3) / 2f
                14 -> if (u < 0.5f) 8f * u.pow(4) else 1f - (-2f * u + 2f).pow(4) / 2f
                15 -> 1f - (1f - u).pow(5)
                16 -> u.pow(5)
                else -> u
            }
        }
    }

    private var lastJson = ""
    private var lastSegs: List<BpmSegment> = emptyList()
    private var lastBpm = 0.0
    private var effects: List<Fx> = emptyList()

    private var viewW = 0
    private var viewH = 0
    private var bmpA: Bitmap? = null
    private var bmpB: Bitmap? = null
    private var canvasA: Canvas? = null
    private var canvasB: Canvas? = null
    private var pixelBmp: Bitmap? = null
    private var pixelCanvas: Canvas? = null
    private var blurBmp: Bitmap? = null
    private var blurCanvas: Canvas? = null

    private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val paintNoFilter = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = false }
    private val paintMesh = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val rect = Rect()
    private val rectF = RectF()
    private var mesh: FloatArray = FloatArray(0)
    private var meshCols = 0
    private var meshRows = 0
    private var vigShader: RadialGradient? = null
    private var vigW = 0
    private var vigH = 0
    private var vigInner = 0f
    private var vigEdge = 0

    private val addMode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val channelR = channelMatrix(0)
    private val channelG = channelMatrix(1)
    private val channelB = channelMatrix(2)

    // ---------------------------------------------------------------- 解析

    fun update(json: String, segs: List<BpmSegment>, fallbackBpm: Double) {
        if (json == lastJson && segs == lastSegs && fallbackBpm == lastBpm) return
        lastJson = json
        lastSegs = segs
        lastBpm = fallbackBpm
        effects = try {
            parse(json, segs, fallbackBpm)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun hasActive(now: Long): Boolean =
        effects.any { now >= it.startMs && now < it.endMs }

    private fun parse(json: String, segs: List<BpmSegment>, fallbackBpm: Double): List<Fx> {
        if (json.isBlank()) return emptyList()
        // 分段只 normalize / 算起点拍一次：以前每个 start/end/关键帧都重算，异象多时会白算几百次
        val segsNorm = BpmTimeline.normalize(segs, fallbackBpm)
        val starts = if (segsNorm.isEmpty()) DoubleArray(0) else BpmTimeline.startBeats(segsNorm)
        val arr = JSONArray(json)
        val out = ArrayList<Fx>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val shader = o.optString("shader", "").trim()
            if (shader.isEmpty()) continue
            val start = timeMs(o.opt("start"), segsNorm, starts, fallbackBpm)
            val end = timeMs(o.opt("end"), segsNorm, starts, fallbackBpm)
            if (end <= start) continue
            val vars = HashMap<String, FxVar>()
            o.optJSONObject("vars")?.let { v ->
                val keys = v.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    parseVar(v.opt(k), segsNorm, starts, fallbackBpm)?.let { vars[k] = it }
                }
            }
            out.add(Fx(start, end, shader, vars))
        }
        // 保持 Phira 的数组顺序：重叠时后一个效果作用在前一个的结果上
        return out
    }

    private fun timeMs(
        node: Any?,
        segs: List<BpmSegment>,
        starts: DoubleArray,
        fallbackBpm: Double
    ): Long {
        val beats = when (node) {
            is Number -> node.toDouble()
            is JSONArray -> {
                if (node.length() >= 3) {
                    val d = node.optDouble(2, 1.0).let { if (it == 0.0) 1.0 else it }
                    node.optDouble(0, 0.0) + node.optDouble(1, 0.0) / d
                } else node.optDouble(0, 0.0)
            }
            else -> 0.0
        }
        return beatsToMs(beats, segs, starts, fallbackBpm)
    }

    /** 拍 → 毫秒（[list] / [starts] 已经算好） */
    private fun beatsToMs(
        beats: Double,
        list: List<BpmSegment>,
        starts: DoubleArray,
        fallbackBpm: Double
    ): Long {
        if (list.isEmpty() || starts.size != list.size) {
            val b = if (fallbackBpm.isFinite() && fallbackBpm > 1.0) fallbackBpm else 120.0
            return Math.round(beats * 60000.0 / b).coerceAtLeast(0L)
        }
        if (beats <= 0.0) return 0L
        var idx = list.lastIndex
        for (i in 1 until list.size) {
            if (beats < starts[i]) {
                idx = i - 1
                break
            }
        }
        val ms = list[idx].startMs + (beats - starts[idx]) * 60000.0 / list[idx].bpm
        return Math.round(ms).coerceAtLeast(0L)
    }

    private fun parseVar(
        node: Any?,
        segs: List<BpmSegment>,
        starts: DoubleArray,
        fallbackBpm: Double
    ): FxVar? {
        if (node == null || node == JSONObject.NULL) return null
        if (node is Number) return FxVar(1, floatArrayOf(node.toFloat()), null)
        if (node !is JSONArray || node.length() == 0) return null
        if (node.opt(0) is JSONObject) {
            val keys = ArrayList<FxKey>()
            var kind = 0
            for (i in 0 until node.length()) {
                val o = node.optJSONObject(i) ?: continue
                val v0 = valueArray(o.opt("start")) ?: continue
                val v1 = valueArray(o.opt("end")) ?: v0
                if (kind == 0) kind = v0.size
                val t0 = timeMs(o.opt("startTime"), segs, starts, fallbackBpm)
                val t1 = timeMs(o.opt("endTime"), segs, starts, fallbackBpm)
                keys.add(
                    FxKey(
                        t0, max(t1, t0), fit(v0, kind), fit(v1, kind),
                        o.optInt("easingType", 1)
                    )
                )
            }
            if (keys.isEmpty()) return null
            keys.sortBy { it.t0 }
            return FxVar(kind.coerceAtLeast(1), null, keys)
        }
        val v = valueArray(node) ?: return null
        return FxVar(v.size, v, null)
    }

    /** 固定值数组；长度为 4 的按 Phira 的 [u8;4] 颜色处理（0~255 → 0~1） */
    private fun valueArray(node: Any?): FloatArray? {
        if (node is Number) return floatArrayOf(node.toFloat())
        if (node !is JSONArray || node.length() == 0) return null
        val n = node.length()
        val a = node
        if (n == 4) return FloatArray(4) { (a.optDouble(it, 0.0) / 255.0).toFloat() }
        return FloatArray(n) { a.optDouble(it, 0.0).toFloat() }
    }

    private fun fit(v: FloatArray, n: Int): FloatArray {
        if (v.size == n) return v
        return FloatArray(n) { if (it < v.size) v[it] else 0f }
    }

    // ---------------------------------------------------------------- 绘制入口

    fun begin(w: Int, h: Int): Canvas {
        ensure(w, h)
        val c = canvasA ?: Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        c.setMatrix(null)
        c.scale(FX_SCALE, FX_SCALE)
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        return c
    }

    fun end(outer: Canvas, now: Long) {
        val a = bmpA ?: return
        val b = bmpB ?: return
        val ca = canvasA ?: return
        val cb = canvasB ?: return
        var src = a
        var dst = b
        var dstC = cb
        var used = false
        for (fx in effects) {
            if (now < fx.startMs || now >= fx.endMs) continue
            dstC.setMatrix(null)
            dstC.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
            applyOne(fx, src, dst, dstC, now)
            used = true
            val tb = src; src = dst; dst = tb
            dstC = if (dstC === cb) ca else cb
        }
        if (!used) src = a
        rectF.set(0f, 0f, viewW.toFloat(), viewH.toFloat())
        outer.drawBitmap(src, null, rectF, blitPaint)
    }

    fun release() {
        bmpA?.recycle(); bmpB?.recycle(); pixelBmp?.recycle(); blurBmp?.recycle()
        bmpA = null; bmpB = null; pixelBmp = null; blurBmp = null
        canvasA = null; canvasB = null; pixelCanvas = null; blurCanvas = null
        vigShader = null
    }

    private fun ensure(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (bmpA != null && viewW == w && viewH == h) return
        release()
        viewW = w
        viewH = h
        val bw = max(1, (w * FX_SCALE).toInt())
        val bh = max(1, (h * FX_SCALE).toInt())
        bmpA = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        bmpB = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        canvasA = Canvas(bmpA!!)
        canvasB = Canvas(bmpB!!)
    }

    private fun ensureMesh(cols: Int, rows: Int) {
        if (meshCols == cols && meshRows == rows && mesh.size >= (cols + 1) * (rows + 1) * 2) return
        meshCols = cols
        meshRows = rows
        mesh = FloatArray((cols + 1) * (rows + 1) * 2)
    }

    private fun ensurePixel(w: Int, h: Int) {
        if (pixelBmp != null && pixelBmp!!.width == w && pixelBmp!!.height == h) return
        pixelBmp?.recycle()
        pixelBmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        pixelCanvas = Canvas(pixelBmp!!)
    }

    private fun ensureBlur(w: Int, h: Int) {
        if (blurBmp != null && blurBmp!!.width == w && blurBmp!!.height == h) return
        blurBmp?.recycle()
        blurBmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        blurCanvas = Canvas(blurBmp!!)
    }

    // ---------------------------------------------------------------- 单个效果

    private fun applyOne(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long) {
        val sw = src.width
        val sh = src.height
        when (fx.shader) {
            "grayscale" -> grayscale(fx, src, dst, c, now)
            "chromatic" -> chromatic(fx, src, dst, c, now, sw)
            "pixel" -> pixel(fx, src, dst, c, now)
            "vignette" -> vignette(fx, src, dst, c, now, sw, sh)
            "noise" -> noise(fx, src, dst, c, now, sw, sh)
            "fisheye" -> fisheye(fx, src, dst, c, now, sw, sh)
            "shockwave" -> shockwave(fx, src, dst, c, now, sw, sh)
            "glitch" -> glitch(fx, src, dst, c, now, sw, sh)
            "radialBlur" -> radialBlur(fx, src, dst, c, now, sw, sh)
            "circleBlur" -> circleBlur(fx, src, dst, c, now)
            else -> c.drawBitmap(src, 0f, 0f, null)
        }
    }

    private fun grayscale(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long) {
        val f = fx.f(now, "factor", 1f).coerceIn(0f, 1f)
        val cm = ColorMatrix()
        cm.setSaturation(1f - f)
        paint.colorFilter = ColorMatrixColorFilter(cm)
        paint.xfermode = null
        c.drawBitmap(src, 0f, 0f, paint)
        paint.colorFilter = null
    }

    private fun chromatic(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int) {
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        val off = fx.f(now, "power", 0.01f) * sw * 0.5f
        drawChannel(c, src, channelR, off)
        drawChannel(c, src, channelG, 0f)
        drawChannel(c, src, channelB, -off)
    }

    private fun drawChannel(c: Canvas, src: Bitmap, cm: ColorMatrix, dx: Float) {
        paint.colorFilter = ColorMatrixColorFilter(cm)
        paint.xfermode = addMode
        paint.alpha = 255
        c.drawBitmap(src, dx, 0f, paint)
        paint.colorFilter = null
        paint.xfermode = null
    }

    private fun pixel(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long) {
        val size = fx.f(now, "size", 10f).coerceAtLeast(1f)
        val block = max(1, (size * FX_SCALE).toInt())
        val nw = max(1, src.width / block)
        val nh = max(1, src.height / block)
        ensurePixel(nw, nh)
        rect.set(0, 0, nw, nh)
        pixelCanvas?.drawBitmap(src, null, rect, paintNoFilter)
        rect.set(0, 0, src.width, src.height)
        pixelBmp?.let { c.drawBitmap(it, null, rect, paintNoFilter) }
    }

    private fun vignette(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        c.drawBitmap(src, 0f, 0f, null)
        val col = fx.color(now, "color", floatArrayOf(0f, 0f, 0f, 1f))
        val radius = fx.f(now, "radius", 15f)
        val extend = fx.f(now, "extend", 0.25f)
        val inner = ((1f - extend * 0.5f) * (1f - radius / 40f)).coerceIn(0.1f, 0.9f)
        val a = (col[3].coerceIn(0f, 1f) * 255f).toInt()
        val edge = (a shl 24) or
            ((col[0].coerceIn(0f, 1f) * 255f).toInt() shl 16) or
            ((col[1].coerceIn(0f, 1f) * 255f).toInt() shl 8) or
            (col[2].coerceIn(0f, 1f) * 255f).toInt()
        val clear = edge and 0x00FFFFFF
        // 渐变参数没变就复用，避免每帧新建 RadialGradient
        if (vigShader == null || vigW != sw || vigH != sh || vigInner != inner || vigEdge != edge) {
            vigShader = RadialGradient(
                sw / 2f, sh / 2f, hypot(sw.toFloat(), sh.toFloat()) * 0.55f,
                intArrayOf(clear, edge),
                floatArrayOf(inner, 1f),
                Shader.TileMode.CLAMP
            )
            vigW = sw
            vigH = sh
            vigInner = inner
            vigEdge = edge
        }
        paint.shader = vigShader
        paint.alpha = 255
        c.drawRect(0f, 0f, sw.toFloat(), sh.toFloat(), paint)
        paint.shader = null
    }

    private fun noise(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        val seed = fx.f(now, "seed", 81f)
        val power = fx.f(now, "power", 0.03f)
        val cols = 24
        val rows = 24
        ensureMesh(cols, rows)
        var k = 0
        for (y in 0..rows) {
            val v = y / rows.toFloat()
            for (x in 0..cols) {
                val u = x / cols.toFloat()
                val r1 = hash2(u * 12.9898f + v * 78.233f + seed)
                val r2 = hash2(u * -148.998f + v * -65.233f + seed)
                mesh[k++] = (u + (r1 - 0.5f) * power) * sw
                mesh[k++] = (v + (r2 - 0.5f) * power) * sh
            }
        }
        c.drawBitmapMesh(src, cols, rows, mesh, 0, null, 0, paintMesh)
    }

    private fun fisheye(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        val power = fx.f(now, "power", -0.1f)
        val cols = 32
        val rows = 32
        val aspect = sw.toFloat() / sh.toFloat()
        val mx = 0.5f
        val my = 0.5f / aspect
        val newPower = (2.0 * Math.PI / (2.0 * sqrt((mx * mx + my * my).toDouble())) * power).toFloat()
        val bind = if (newPower > 0f) sqrt(mx * mx + my * my)
        else if (aspect < 1f) mx else my
        ensureMesh(cols, rows)
        var k = 0
        for (y in 0..rows) {
            val v = y / rows.toFloat()
            for (x in 0..cols) {
                val u = x / cols.toFloat()
                val px = u
                val py = v * sh / sw
                val dx = px - mx
                val dy = py - my
                val r = sqrt(dx * dx + dy * dy)
                var nu = u
                var nv = v
                if (r > 1e-6f && bind > 1e-6f && abs(newPower) > 1e-6f) {
                    val nx: Float
                    val ny: Float
                    if (newPower > 0f) {
                        val t = tan(r * newPower)
                        val denom = tan(bind * newPower)
                        if (abs(denom) > 1e-6f) {
                            nx = mx + dx / r * t * bind / denom
                            ny = my + dy / r * t * bind / denom
                        } else { nx = u; ny = v }
                    } else {
                        val t = atan(r * -newPower * 10f)
                        val denom = atan(-newPower * bind * 10f)
                        if (abs(denom) > 1e-6f) {
                            nx = mx + dx / r * t * bind / denom
                            ny = my + dy / r * t * bind / denom
                        } else { nx = u; ny = v }
                    }
                    nu = nx
                    nv = ny * aspect
                }
                mesh[k++] = nu * sw
                mesh[k++] = nv * sh
            }
        }
        c.drawBitmapMesh(src, cols, rows, mesh, 0, null, 0, paintMesh)
    }

    private fun shockwave(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        val progress = fx.f(now, "progress", 0.2f)
        val centerX = fx.f(now, "centerX", 0.5f)
        val centerY = fx.f(now, "centerY", 0.5f)
        val width = fx.f(now, "width", 0.1f)
        val distortion = fx.f(now, "distortion", 0.8f)
        val expand = fx.f(now, "expand", 10f)
        val aspect = sh.toFloat() / sw.toFloat()
        val cx = centerX
        val cy = (centerY - 0.5f) * aspect + 0.5f
        val cols = 32
        val rows = 32
        ensureMesh(cols, rows)
        var k = 0
        for (y in 0..rows) {
            val v = y / rows.toFloat()
            for (x in 0..cols) {
                val u = x / cols.toFloat()
                var tx = u
                var ty = (v - 0.5f) * aspect + 0.5f
                val dx = tx - cx
                val dy = ty - cy
                val dist = sqrt(dx * dx + dy * dy)
                if (progress - width <= dist && dist <= progress + width && dist > 1e-5f) {
                    val diff = dist - progress
                    val scaleDiff = 1f - abs(diff * expand).pow(distortion)
                    val dt = diff * scaleDiff
                    val denom = progress * dist * 40f
                    if (abs(denom) > 1e-6f) {
                        tx += dx / dist * dt / denom
                        ty += dy / dist * dt / denom
                    }
                }
                mesh[k++] = tx * sw
                mesh[k++] = ((ty - 0.5f) / aspect + 0.5f) * sh
            }
        }
        c.drawBitmapMesh(src, cols, rows, mesh, 0, null, 0, paintMesh)
    }

    private fun glitch(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        val time = now / 1000f
        val power = fx.f(now, "power", 0.03f)
        val rate = fx.f(now, "rate", 0.6f)
        val speed = fx.f(now, "speed", 5f)
        val blocks = fx.f(now, "blockCount", 30.5f).toInt().coerceIn(4, 48)
        val enable = if (hash1(floor(time * speed)) < rate) 1f else 0f
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        val bandH = max(1, sh / blocks)
        for (b in 0 until blocks) {
            val y = b * bandH
            val y2 = min(sh, y + bandH)
            val off = (hash1(b / blocks.toFloat() + time) - 0.5f) * power * sw * enable
            c.save()
            c.clipRect(0f, y.toFloat(), sw.toFloat(), y2.toFloat())
            c.drawBitmap(src, off, 0f, null)
            c.restore()
        }
    }

    private fun radialBlur(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long, sw: Int, sh: Int) {
        val cx = fx.f(now, "centerX", 0.5f) * sw
        val cy = fx.f(now, "centerY", 0.5f) * sh
        val power = fx.f(now, "power", 0.01f)
        val samples = fx.f(now, "sampleCount", 6f).toInt().coerceIn(1, 12)
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        paint.xfermode = addMode
        paint.alpha = 255 / samples
        for (i in 0 until samples) {
            val s = (1f - power * i).coerceIn(0.05f, 2f)
            matrix.setScale(s, s, cx, cy)
            c.drawBitmap(src, matrix, paint)
        }
        paint.xfermode = null
        paint.alpha = 255
    }

    private fun circleBlur(fx: Fx, src: Bitmap, dst: Bitmap, c: Canvas, now: Long) {
        // 低分辨率 + 双线性放大近似高斯模糊（不依赖 API 31 的 RenderEffect）
        val size = fx.f(now, "size", 10f).coerceIn(1f, 60f)
        val factor = (1f + size / 4f).toInt().coerceIn(2, 12)
        val nw = max(1, src.width / factor)
        val nh = max(1, src.height / factor)
        ensureBlur(nw, nh)
        rect.set(0, 0, nw, nh)
        blurCanvas?.drawBitmap(src, null, rect, paint)
        rect.set(0, 0, src.width, src.height)
        blurBmp?.let { c.drawBitmap(it, null, rect, paint) }
    }

    // ---------------------------------------------------------------- 工具

    private fun hash1(x: Float): Float {
        val v = sin(x * 543.2543f) * 3525.46f
        return v - floor(v)
    }

    private fun hash2(x: Float): Float {
        val v = sin(x) * 43758.5453f
        return v - floor(v)
    }

    private fun channelMatrix(channel: Int): ColorMatrix {
        val m = FloatArray(20)
        // alpha 列保持原样
        m[18] = 1f
        when (channel) {
            0 -> m[0] = 1f
            1 -> m[6] = 1f
            else -> m[12] = 1f
        }
        return ColorMatrix(m)
    }

    private class Fx(
        val startMs: Long,
        val endMs: Long,
        val shader: String,
        val vars: Map<String, FxVar>
    ) {
        fun f(t: Long, name: String, def: Float): Float =
            vars[name]?.value(t)?.getOrNull(0) ?: def

        fun color(t: Long, name: String, def: FloatArray): FloatArray =
            vars[name]?.value(t)?.takeIf { it.size >= 4 } ?: def
    }

    private class FxVar(
        val kind: Int,
        private val fixed: FloatArray?,
        private val keys: List<FxKey>?
    ) {
        fun value(t: Long): FloatArray {
            fixed?.let { return it }
            val ks = keys ?: return FloatArray(kind)
            if (ks.isEmpty()) return FloatArray(kind)
            if (t <= ks.first().t0) return ks.first().v0
            for (k in ks) {
                if (t < k.t0) continue
                if (t <= k.t1) {
                    val span = max(1L, k.t1 - k.t0)
                    val u = ((t - k.t0).toFloat() / span).coerceIn(0f, 1f)
                    val e = ease(k.easing, u)
                    return FloatArray(kind) { i -> k.v0[i] + (k.v1[i] - k.v0[i]) * e }
                }
            }
            return ks.last().v1
        }
    }

    private class FxKey(
        val t0: Long,
        val t1: Long,
        val v0: FloatArray,
        val v1: FloatArray,
        val easing: Int
    )

}
