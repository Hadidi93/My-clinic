package com.myclinic.app.data.prescription

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.PathParser
import com.myclinic.domain.prescription.InkExtractor
import com.myclinic.domain.prescription.LogoChoice

/** The built-in logos, the ℞ sign and the doctor's signature, drawn as pictures for the paper. */
object PaperPictures {
    /** The signing area is this many times wider than high. */
    const val PAD_RATIO = 3f

    /** A built-in logo in [color] with details in [detail]; null for "none", a photo, or an unknown choice. */
    fun logo(choice: String, color: Color, detail: Color): ImageBitmap? = when (choice) {
        LogoChoice.STITCHES -> picture(64, 64) { fill, stroke ->
            fill("M32 2A30 30 0 1 1 32 62A30 30 0 1 1 32 2Z", color)
            stroke("M16 40C24 40 26 24 48 24", detail, 4f)
            stroke("M21 32L25 45M28.5 25L34.5 37M39 18L42 31", detail, 3f)
        }
        LogoChoice.PULSE -> picture(64, 64) { fill, stroke ->
            fill("M24 6H40A4 4 0 0 1 44 10V20H54A4 4 0 0 1 58 24V40A4 4 0 0 1 54 44H44V54A4 4 0 0 1 40 58H24A4 4 0 0 1 20 54V44H10A4 4 0 0 1 6 40V24A4 4 0 0 1 10 20H20V10A4 4 0 0 1 24 6Z", color)
            stroke("M12 33H23L27 24L34 41L39 33H52", detail, 3.5f)
        }
        LogoChoice.SHIELD -> picture(64, 64) { fill, stroke ->
            fill("M32 4L56 13V30C56 45 46 55 32 60C18 55 8 45 8 30V13Z", color)
            stroke("M32 18V44M19 31H45", detail, 7f)
        }
        // Only the frame: the letters are printed as text.
        LogoChoice.INITIALS -> picture(64, 64) { _, stroke ->
            stroke("M17 3H47A14 14 0 0 1 61 17V47A14 14 0 0 1 47 61H17A14 14 0 0 1 3 47V17A14 14 0 0 1 17 3Z", color, 3.5f)
        }
        else -> null
    }

    fun rxSymbol(color: Color): ImageBitmap = picture(50, 60) { _, stroke ->
        stroke("M8 48V5H22C36 5 36 26 22 26H8M20 26L45 56M44 32L22 56", color, 5f)
    }

    /** The signature drawn on the screen, from its pen strokes (x, y pairs from 0 to 1). */
    fun drawing(strokes: List<List<Float>>): ImageBitmap? {
        val usable = strokes.filter { it.size >= 2 }
        if (usable.isEmpty()) return null
        val h = 300
        val w = (h * PAD_RATIO).toInt()
        val image = ImageBitmap(w, h)
        val canvas = Canvas(image)
        val paint = pen(INK, 9f)
        usable.forEach { s ->
            val points = (0 until s.size / 2).map { Offset(s[it * 2] * w, s[it * 2 + 1] * h) }
            if (points.size == 1) canvas.drawCircle(points[0], 5f, Paint().apply { color = INK; isAntiAlias = true })
            else points.zipWithNext { a, b -> canvas.drawLine(a, b, paint) }
        }
        return image
    }

    /** The signature cut out of a photo of paper; null if none can be made out. */
    fun fromPhoto(photo: ImageBitmap): ImageBitmap? {
        val pixels = photo.toPixelMap()
        val luminance = IntArray(photo.width * photo.height) { i ->
            val c = pixels[i % photo.width, i / photo.width]
            ((c.red * 0.299f + c.green * 0.587f + c.blue * 0.114f) * 255).toInt()
        }
        val ink = InkExtractor.extract(luminance, photo.width, photo.height) ?: return null
        val image = ImageBitmap(ink.width, ink.height)
        val canvas = Canvas(image)
        val paint = Paint().apply { color = INK; isAntiAlias = false }
        for (y in 0 until ink.height) {
            var x = 0
            while (x < ink.width) {
                if (!ink.mask[y * ink.width + x]) { x++; continue }
                val from = x
                while (x < ink.width && ink.mask[y * ink.width + x]) x++
                canvas.drawRect(Rect(from.toFloat(), y.toFloat(), x.toFloat(), y + 1f), paint)
            }
        }
        return image
    }

    private val INK = Color(0xFF10245A) // dark blue, like a pen
    private const val SCALE = 8

    private fun pen(c: Color, width: Float) = Paint().apply {
        color = c
        style = PaintingStyle.Stroke
        strokeWidth = width
        strokeCap = StrokeCap.Round
        strokeJoin = StrokeJoin.Round
        isAntiAlias = true
    }

    private fun picture(
        w: Int,
        h: Int,
        draw: (fill: (String, Color) -> Unit, stroke: (String, Color, Float) -> Unit) -> Unit,
    ): ImageBitmap {
        val image = ImageBitmap(w * SCALE, h * SCALE)
        val canvas = Canvas(image)
        canvas.scale(SCALE.toFloat(), SCALE.toFloat())
        fun path(d: String) = PathParser().parsePathString(d).toPath()
        draw(
            { d, c -> canvas.drawPath(path(d), Paint().apply { color = c; isAntiAlias = true }) },
            { d, c, width -> canvas.drawPath(path(d), pen(c, width)) },
        )
        return image
    }
}
