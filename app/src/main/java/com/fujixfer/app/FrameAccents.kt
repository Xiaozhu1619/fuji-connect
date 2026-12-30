package com.fujixfer.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path


/** Coordinates are hundredths of the print width, identical for the picker and JPEG. */
internal object FrameAccents {
    fun season(id: String) = id == "spring" || id == "summer" || id == "autumn" || id == "winter"

    fun draw(c: Canvas, id: String, unit: Float, height: Float, captions: Boolean) {
        if (id != "film" && !season(id)) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        val h = height / unit
        c.save()
        c.scale(unit, unit)
        if (id == "film") {
            for (y in floatArrayOf(3f, h - 3f)) {
                repeat(18) { index ->
                    val x = (index + .5f) * 100f / 18
                    p.color = 0xff564939.toInt()
                    c.drawRoundRect(x - 1.6f, y - 1.19f, x + 1.6f, y + 1.19f, .44f, .44f, p)
                    p.color = 0xfff8f4eb.toInt()
                    c.drawRoundRect(x - 1.5f, y - 1.08f, x + 1.5f, y + 1.08f, .36f, .36f, p)
                }
            }
        } else {
            // Flat silhouettes. The photo covers their inner portions and captions draw last.
            c.clipRect(0f, 0f, 100f, h)
            p.color = when (id) {
                "spring" -> 0xffce5477.toInt()
                "summer" -> 0xff278364.toInt()
                "autumn" -> 0xffcc642c.toInt()
                else -> 0xff477fae.toInt()
            }
            val shape = Path().apply {
                when (id) {
                    "spring" -> {
                        moveTo(0f, -.24f)
                        cubicTo(-.52f, -.55f, -.94f, -1.73f, -.18f, -2f)
                        lineTo(0f, -1.77f)
                        lineTo(.18f, -2f)
                        cubicTo(.94f, -1.73f, .52f, -.55f, 0f, -.24f)
                    }
                    "summer" -> {
                        moveTo(-1.45f, 1.5f)
                        cubicTo(-1.85f, -.84f, -.35f, -1.25f, 1.66f, -1.83f)
                        cubicTo(1.55f, .35f, .84f, 1.82f, -1.19f, 1.61f)
                        lineTo(.67f, -.82f)
                        close()
                    }
                    "autumn" -> {
                        moveTo(0f, -2.14f)
                        for (side in floatArrayOf(1f, -1f)) {
                            lineTo(.49f * side, -.88f)
                            lineTo(.93f * side, -1.13f)
                            lineTo(.78f * side, -.19f)
                            lineTo(1.75f * side, -.76f)
                            lineTo(1.61f * side, -.12f)
                            lineTo(2.08f * side, .04f)
                            lineTo(1.04f * side, .82f)
                            lineTo(1.24f * side, 1.22f)
                            lineTo(.08f * side, 1.04f)
                            lineTo(.08f * side, 1.92f)
                            lineTo(0f, 1.92f)
                            lineTo(0f, -2.14f)
                        }
                    }
                    "winter" -> {
                        p.style = Paint.Style.STROKE
                        p.strokeWidth = .18f
                        moveTo(0f, 0f); lineTo(0f, -2f)
                        moveTo(-.52f, -1.62f); lineTo(0f, -1.1f); lineTo(.52f, -1.62f)
                    }
                }
            }
            val repeats = when (id) { "spring" -> 5; "winter" -> 6; else -> 1 }
            fun stamp(x: Float, y: Float, size: Float, angle: Float, opacity: Int) {
                c.save()
                c.translate(x, y)
                c.rotate(angle)
                c.scale(size, size)
                p.alpha = opacity
                repeat(repeats) {
                    c.drawPath(shape, p)
                    c.rotate(360f / repeats)
                }
                c.restore()
            }
            val edge = h - PhotoFrame.FOOTER
            stamp(9f, 1.6f, 1.65f, -24f, 79)
            stamp(73f, .48f, .68f, 17f, 100)
            stamp(.58f, edge * .61f, .83f, 48f, 88)
            stamp(99.4f, edge * .29f, 1.3f, -66f, 78)
            // Vary the size and baseline independently. Keep underprints faint below type.
            val tint = if (captions) 34 else 66
            stamp(2.1f, h - 7.1f, 1.8f, 32f, tint)
            stamp(28f, h - .6f, 1.28f, -11f, tint)
            stamp(47f, h - 5.85f, 1.08f, 68f, if (captions) 48 else 81)
            stamp(78.5f, edge + .6f, .84f, -35f, tint)
            stamp(97.8f, h - 1.15f, 2.08f, 19f, tint)
        }
        c.restore()
    }
}
