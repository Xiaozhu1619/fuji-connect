package com.fujixfer.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Use width-relative radii so firework bursts stay round on both portrait and landscape prints. */
internal object NewYearFrame {
    fun draw(canvas: Canvas, width: Float, bottom: Float, height: Float) {
        val unit = width / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, width, height * .2f, intArrayOf(
            0xff8b0918.toInt(), 0xffb9181d.toInt(), 0xff810619.toInt(), 0xffaf111c.toInt(), 0xff780615.toInt()
        ), null, Shader.TileMode.MIRROR)
        canvas.drawRect(0f, 0f, width, height, paint)
        paint.shader = null
        val random = Random(2027)
        val path = Path()
        fun burst(x: Float, y: Float, r: Float, rays: Int, alpha: Int) {
            val cx = x * unit
            val radius = r * unit
            paint.strokeCap = Paint.Cap.ROUND
            repeat(rays) { i ->
                val angle = (i + random.nextFloat() * .65) * 2 * Math.PI / rays
                val length = radius * (.58f + .42f * random.nextFloat())
                val dx = cos(angle).toFloat() * length
                val dy = sin(angle).toFloat() * length
                val drop = length * .16f
                val start = .04f + .24f * random.nextFloat()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (.032f + .04f * random.nextFloat()) * unit
                paint.color = Color.argb(alpha * (50 + random.nextInt(51)) / 100, 255, 193 + random.nextInt(45), 124)
                path.rewind()
                path.moveTo(cx + start * dx, y + start * dy)
                path.quadTo(cx + dx * .64f, y + dy * .64f, cx + dx, y + dy + drop)
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(alpha, 255, 226, 159)
                canvas.drawCircle(cx + dx * 1.06f, y + dy * 1.06f + drop * 1.12f, .065f * unit, paint)
            }
        }
        canvas.save()
        canvas.clipRect(0f, 0f, width, height)
        burst(5f, 2.8f * unit, 12f, 84, 175)
        burst(84f, -.6f * unit, 9f, 66, 140)
        burst(101f, bottom * .56f, 10f, 88, 153)
        burst(-1f, bottom * .45f, 5f, 42, 126)
        burst(-.3f, height - .4f * unit, 5.4f, 68, 169)
        burst(31f, height + 1.4f * unit, 6.2f, 55, 105)
        burst(46f, bottom + 4.3f * unit, 6.4f, 80, 167)
        burst(60f, height - .2f * unit, 4.8f, 56, 145)
        burst(100f, bottom - .6f * unit, 5.6f, 72, 140)
        repeat(270) {
            val x = width * random.nextFloat()
            val y = if (it % 3 == 0) unit * 2f * random.nextFloat() else bottom + (height - bottom) * random.nextFloat()
            paint.color = Color.argb(random.nextInt(55, 190), 255, 208, 136)
            canvas.drawCircle(x, y, unit * random.nextFloat() * .085f, paint)
        }
        canvas.restore()
    }
}
