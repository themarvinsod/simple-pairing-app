package com.example.pairingapp.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.pairingapp.engine.Standing
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Draws a standings table as a PNG (no views involved) and saves it to the Pictures folder. */
object ResultImage {
    private const val PAD = 28f
    private const val BANNER_W = 1000f // = DeckImages.BANNER_W so a stored picture is drawn 1:1
    private const val ROW_H = 100f // = DeckImages.BANNER_H
    private const val NAME_W = 460f
    private const val GAP = 8f
    private const val HEAD_H = 96f
    private const val W = (PAD * 2 + BANNER_W + GAP + NAME_W).toInt()

    private const val BG = 0xFFEFEFEF.toInt()
    private const val INK = 0xFF000000.toInt()
    private const val PAPER = 0xFFFFFFFF.toInt()
    private const val MUTED = 0xFF555555.toInt()
    private const val EMPTY = 0xFF2B2B2B.toInt()

    private fun paint(size: Float, color: Int, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT, italic: Boolean = false) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            textAlign = align
            typeface = Typeface.create(
                Typeface.DEFAULT,
                when {
                    bold && italic -> Typeface.BOLD_ITALIC
                    bold -> Typeface.BOLD
                    italic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
            )
        }

    /** Shortens [s] with "..." so it fits in [maxWidth] pixels. */
    private fun fit(s: String, p: Paint, maxWidth: Float): String {
        if (p.measureText(s) <= maxWidth) return s
        val n = p.breakText(s, true, (maxWidth - p.measureText("...")).coerceAtLeast(0f), null)
        return s.take(n).trimEnd() + "..."
    }

    /** The part of [pic] that fills [dst] without stretching (centre crop). */
    private fun coverRect(pic: Bitmap, dst: RectF): android.graphics.Rect {
        val want = dst.width() / dst.height()
        val have = pic.width.toFloat() / pic.height
        return if (have > want) {
            val w = (pic.height * want).toInt()
            android.graphics.Rect((pic.width - w) / 2, 0, (pic.width + w) / 2, pic.height)
        } else {
            val h = (pic.width / want).toInt()
            android.graphics.Rect(0, (pic.height - h) / 2, pic.width, (pic.height + h) / 2)
        }
    }

    /** Faint halftone dots that grow toward the bottom-right corner. */
    private fun drawDots(c: Canvas, w: Float, h: Float) {
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22000000 }
        val step = 14f
        var y = step / 2
        while (y < h) {
            var x = step / 2
            while (x < w) {
                val t = ((x / w) * 0.6f + (y / h) * 0.4f - 0.45f) / 0.55f
                if (t > 0f) c.drawCircle(x, y, 2.6f * t.coerceAtMost(1f), dot)
                x += step
            }
            y += step
        }
    }

    /**
     * [rows] is one page; [pageLabel] says which page of the whole result it is.
     * Layout: tournament title top-left, [date] top-right, then one row per player with the deck
     * picture on the left and "rank. name" on the right in alternating black and white boxes.
     */
    @Suppress("UNUSED_PARAMETER")
    fun render(
        tournamentName: String, stageLabel: String?, rows: List<Standing>, totalPlayers: Int, pageLabel: String?,
        deckImages: Map<String, Bitmap> = emptyMap(), // player id -> cropped deck picture
        date: Long = System.currentTimeMillis()
    ): Bitmap {
        val height = (HEAD_H + rows.size * (ROW_H + GAP) - GAP + PAD).toInt()
        val bmp = Bitmap.createBitmap(W, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        drawDots(c, W.toFloat(), height.toFloat())

        // Header: title (plus stage / page, if any) on the left, date on the right.
        val datePaint = paint(30f, INK, italic = true, align = Paint.Align.RIGHT)
        val dateText = SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date(date))
        c.drawText(dateText, W - PAD, 48f, datePaint)
        val titlePaint = paint(48f, INK, bold = true)
        val subPaint = paint(30f, MUTED)
        val sub = listOfNotNull(stageLabel, pageLabel).joinToString("  -  ").takeIf { it.isNotEmpty() }
        val leftW = W - 2 * PAD - datePaint.measureText(dateText) - 40f
        val subW = sub?.let { subPaint.measureText("   $it") } ?: 0f
        val title = fit(tournamentName, titlePaint, (leftW - subW).coerceAtLeast(leftW / 2))
        c.drawText(title, PAD, 62f, titlePaint)
        if (sub != null) {
            val x = PAD + titlePaint.measureText(title)
            c.drawText(fit("   $sub", subPaint, leftW - (x - PAD)), x, 62f, subPaint)
        }

        val picPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val emptyPaint = Paint().apply { color = EMPTY }
        val emptyText = paint(36f, 0xFFBBBBBB.toInt(), bold = true)
        val darkBox = Paint().apply { color = INK }
        val lightBox = Paint().apply { color = PAPER }
        val onDark = paint(54f, PAPER, bold = true)
        val onLight = paint(54f, INK, bold = true)
        val nameX = PAD + BANNER_W + GAP

        var y = HEAD_H
        for (s in rows) {
            // Deck picture on the left; without one, a dark bar showing the deck name instead.
            val banner = RectF(PAD, y, PAD + BANNER_W, y + ROW_H)
            val pic = deckImages[s.player.id]
            if (pic != null) c.drawBitmap(pic, coverRect(pic, banner), banner, picPaint)
            else {
                c.drawRect(banner, emptyPaint)
                s.deck.takeIf { it.isNotBlank() }?.let {
                    c.drawText(fit(it, emptyText, BANNER_W - 48f), banner.left + 24f, banner.centerY() + 13f, emptyText)
                }
            }

            // Odd places get a black box with white text, even places the reverse.
            val dark = s.rank % 2 == 1
            val box = RectF(nameX, y, nameX + NAME_W, y + ROW_H)
            c.drawRect(box, if (dark) darkBox else lightBox)
            val tp = if (dark) onDark else onLight
            c.drawText(fit("${s.rank}. ${s.player.name}", tp, NAME_W - 40f), box.left + 20f, box.centerY() + 19f, tp)
            y += ROW_H + GAP
        }
        return bmp
    }

    /** Saves to Pictures/PairingApp. Needs WRITE_EXTERNAL_STORAGE only on API 28 and below. */
    fun save(ctx: Context, bmp: Bitmap, displayName: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$displayName.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PairingApp")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            try {
                val out = resolver.openOutputStream(uri) ?: error("no output stream")
                out.use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(resolver.update(uri, done, null, null) == 1) { "could not publish image" }
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) } // never leave a hidden half-written row
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "PairingApp")
            check(dir.exists() || dir.mkdirs()) { "cannot create $dir" }
            val file = File(dir, "$displayName.png")
            try {
                FileOutputStream(file).use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } catch (e: Throwable) {
                runCatching { file.delete() }
                throw e
            }
            MediaScannerConnection.scanFile(ctx, arrayOf(file.path), arrayOf("image/png"), null)
        }
    }.onFailure { Log.w("ResultImage", "save failed for $displayName", it) }.isSuccess
}
