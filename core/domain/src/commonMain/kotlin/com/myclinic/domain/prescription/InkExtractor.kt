package com.myclinic.domain.prescription

/** The pen marks found in a photo: [mask] is true where there is ink, row by row. */
class Ink(val width: Int, val height: Int, val mask: BooleanArray)

/**
 * Takes a signature out of a photo of paper: keeps what is clearly darker
 * than the paper around it (so a shadow across the page doesn't matter) and
 * cuts away the empty edges. The paper itself becomes transparent.
 */
object InkExtractor {

    /** [luminance]: 0 (black) to 255 (white) for each pixel. Null if no signature can be made out. */
    fun extract(luminance: IntArray, width: Int, height: Int): Ink? {
        if (width < 8 || height < 8 || luminance.size != width * height) return null
        // Running sums give the average around any pixel quickly.
        val sums = LongArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var row = 0L
            for (x in 0 until width) {
                row += luminance[y * width + x]
                sums[(y + 1) * (width + 1) + x + 1] = sums[y * (width + 1) + x + 1] + row
            }
        }
        val r = maxOf(width, height) / 12 + 2
        val mask = BooleanArray(width * height)
        var minX = width; var maxX = -1; var minY = height; var maxY = -1; var count = 0
        for (y in 0 until height) for (x in 0 until width) {
            val x0 = maxOf(0, x - r); val x1 = minOf(width, x + r + 1)
            val y0 = maxOf(0, y - r); val y1 = minOf(height, y + r + 1)
            val w = width + 1
            val around = (sums[y1 * w + x1] - sums[y0 * w + x1] - sums[y1 * w + x0] + sums[y0 * w + x0]) / ((x1 - x0) * (y1 - y0))
            val here = luminance[y * width + x]
            if (here < around * 78 / 100 && around - here > 25) {
                mask[y * width + x] = true
                count++
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
        }
        val share = count.toDouble() / mask.size
        if (count < 40 || share > 0.35) return null // an empty page, or not a signature on paper
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        val cut = BooleanArray(w * h) { i -> mask[(minY + i / w) * width + minX + i % w] }
        return Ink(w, h, cut)
    }
}
