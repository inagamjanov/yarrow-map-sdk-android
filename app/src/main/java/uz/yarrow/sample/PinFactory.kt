package uz.yarrow.sample

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** Draws simple marker bitmaps at runtime so the sample needs no bundled assets. */
object PinFactory {
    fun disc(color: Int, size: Int = 72): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = size / 2f
        paint.color = Color.WHITE
        canvas.drawCircle(r, r, r, paint)
        paint.color = color
        canvas.drawCircle(r, r, r * 0.72f, paint)
        return bitmap
    }

    /** A parking-lot-style scheme (asphalt + white bays) for the ground-overlay demo. */
    fun schemeBitmap(width: Int = 512, height: Int = 320): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF37474F.toInt())
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        // Two rows of parking bays with a driving lane between them.
        val bayWidth = width / 8f
        for (row in 0..1) {
            val top = if (row == 0) 20f else height - 120f
            val bottom = top + 100f
            canvas.drawLine(0f, if (row == 0) bottom else top, width.toFloat(), if (row == 0) bottom else top, line)
            for (i in 0..8) {
                val x = i * bayWidth
                canvas.drawLine(x, top, x, bottom, line)
            }
        }
        return bitmap
    }
}
