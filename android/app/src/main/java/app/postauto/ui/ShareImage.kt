package app.postauto.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.asAndroidPath
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import app.postauto.core.Mode
import app.postauto.presentation.ShareBadge
import app.postauto.presentation.ShareCard
import app.postauto.presentation.ShareChip
import app.postauto.presentation.ShareRow
import app.postauto.presentation.ShareTime
import app.postauto.presentation.ShareTone

/**
 * Draws a [ShareCard] into a PNG-ready bitmap with the plain Android Canvas: no composition, window or theme is
 * needed, so it works the same from any screen, off screen and off the main thread. Always light (see ShareCard.kt):
 * the app's light palette, whatever the app's theme. [WIDTH] px wide; one unit [u] is a dp of a 400 dp wide phone.
 */
object ShareImage {
    const val WIDTH = 1080

    /** Longer content is cut here (a ride with very many changes); about 3.7 phone screens. */
    private const val MAX_HEIGHT = 8000

    private const val U = WIDTH / 400f

    private const val BG = 0xFFFFFBF2.toInt()
    private const val TEXT = 0xFF1D1B16.toInt()
    private const val MUTED = 0xFF5F5B53.toInt()
    private const val DIVIDER = 0xFFE3DDD2.toInt()
    private const val DAY_BG = 0xFFF2EDE4.toInt()
    private const val LATE = 0xFFC62828.toInt()
    private const val ON_TIME = 0xFF1B7F3B.toInt()
    private const val ACCENT = 0xFF2B4C7E.toInt()

    private const val PAD = 20 * U
    private const val CONTENT = WIDTH - 2 * PAD

    // Stop rows: time column, line column, then the name.
    private const val TIME_COL = 56 * U
    private const val LINE_COL = 24 * U
    private const val NAME_X = PAD + TIME_COL + LINE_COL + 12 * U

    fun render(card: ShareCard): Bitmap {
        val picture = Picture()
        val height = Painter(picture.beginRecording(WIDTH, MAX_HEIGHT)).draw(card).coerceAtMost(MAX_HEIGHT.toFloat()).toInt()
        picture.endRecording()
        val bitmap = createBitmap(WIDTH, height)
        val c = Canvas(bitmap)
        c.drawColor(BG)
        c.drawPicture(picture)
        return bitmap
    }

    private fun paint(size: Float, color: Int = TEXT, bold: Boolean = false, medium: Boolean = false, tabular: Boolean = false) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size * U
            this.color = color
            typeface = when {
                bold -> Typeface.create("sans-serif", Typeface.BOLD)
                medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
            if (tabular) fontFeatureSettings = "tnum"
        }

    private fun toneColor(t: ShareTone) = when (t) {
        ShareTone.NORMAL -> TEXT
        ShareTone.MUTED -> MUTED
        ShareTone.LATE -> LATE
        ShareTone.ON_TIME -> ON_TIME
        ShareTone.ACCENT -> ACCENT
    }

    /** A mode's symbol as an Android path in a 24×24 box (from the app's icons). */
    private val modePaths = HashMap<Mode, Path>()

    private fun modePath(mode: Mode): Path = synchronized(modePaths) {
        modePaths.getOrPut(mode) {
            val icon = when (mode) {
                Mode.TRAIN -> AppIcons.Train
                Mode.CABLEWAY -> AppIcons.CableCar
                Mode.WALK -> AppIcons.Walk
                else -> AppIcons.Bus
            }
            Path().apply { addVector(icon) }
        }
    }

    private fun Path.addVector(v: ImageVector) {
        fun walk(n: VectorNode) {
            when (n) {
                is VectorPath -> addPath(PathParser().addPathNodes(n.pathData).toPath().asAndroidPath())
                is VectorGroup -> n.forEach(::walk)
            }
        }
        walk(v.root)
    }

    private class Painter(val c: Canvas) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        /** Draws [card] from the top; returns the height used. */
        fun draw(card: ShareCard): Float {
            c.drawColor(BG)
            var y = PAD
            y = text(card.kicker, paint(13f, MUTED, medium = true), PAD, y, CONTENT) + 6 * U
            if (card.departs != null || card.arrives != null) {
                y = headerTimes(card.departs, card.arrives, y) + 4 * U
            }
            // "From → To" on one line if it fits, else broken between the names (never inside one), as in the sheet.
            val titlePaint = paint(19f, bold = true)
            val arrowAt = card.title.indexOf(" → ")
            y = if (arrowAt < 0 || titlePaint.measureText(card.title) <= CONTENT) {
                text(card.title, titlePaint, PAD, y, CONTENT, maxLines = 4)
            } else {
                val first = text(card.title.substring(0, arrowAt), titlePaint, PAD, y, CONTENT, maxLines = 2)
                text(card.title.substring(arrowAt + 1), titlePaint, PAD, first, CONTENT, maxLines = 2)
            } + 4 * U
            card.subtitle?.let { y = text(it, paint(14f, MUTED), PAD, y, CONTENT) + 4 * U }
            if (card.badges.isNotEmpty() || card.chips.isNotEmpty()) {
                y = flow(card.badges, card.chips, PAD, y + 6 * U, CONTENT) + 4 * U
            }
            y += 12 * U
            divider(y)
            y += 4 * U
            var prev: ShareRow? = null
            for (r in card.rows) {
                if (y > MAX_HEIGHT - 120 * U) break
                y = row(r, prev, y)
                prev = r
            }
            y += 8 * U
            divider(y)
            y += 14 * U
            val brand = paint(14f, ACCENT, bold = true)
            val stamp = paint(13f, MUTED, tabular = true)
            val base = y - brand.fontMetrics.ascent
            c.drawText("postauto", PAD, base, brand)
            c.drawText(card.stamp, WIDTH - PAD - stamp.measureText(card.stamp), base, stamp)
            return base + brand.fontMetrics.descent + PAD
        }

        fun divider(y: Float) {
            fill.color = DIVIDER
            c.drawRect(PAD, y, WIDTH - PAD, y + 1.5f * U, fill)
        }

        /** Wrapped text at [x], [y] (top); returns its bottom. */
        fun text(s: String, p: TextPaint, x: Float, y: Float, width: Float, maxLines: Int = 3, strike: Boolean = false): Float {
            val layout = layout(s, p, width, maxLines, strike)
            c.withTranslation(x, y) { layout.draw(this) }
            return y + layout.height
        }

        fun layout(s: String, p: TextPaint, width: Float, maxLines: Int = 3, strike: Boolean = false): StaticLayout {
            val tp = if (strike) TextPaint(p).apply { isStrikeThruText = true } else p
            return StaticLayout.Builder.obtain(s, 0, s.length, tp, width.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()
        }

        /** "07:07 07:05 → 08:05": a live time in the warning colour before the struck-out planned one. */
        fun headerTimes(departs: ShareTime?, arrives: ShareTime?, y: Float): Float {
            val big = paint(30f, bold = true, tabular = true)
            val small = paint(16f, MUTED, tabular = true)
            val base = y - big.fontMetrics.ascent
            var x = PAD
            fun time(t: ShareTime) {
                val p = TextPaint(big).apply {
                    color = if (t.live != null) LATE else if (t.cancelled) MUTED else TEXT
                    isStrikeThruText = t.cancelled
                }
                val shown = t.live ?: t.planned
                c.drawText(shown, x, base, p)
                x += p.measureText(shown)
                if (t.live != null) {
                    x += 6 * U
                    val s = TextPaint(small).apply { isStrikeThruText = true }
                    c.drawText(t.planned, x, base, s)
                    x += s.measureText(t.planned)
                }
            }
            departs?.let(::time)
            if (arrives != null) {
                val arrow = "  →  "
                val p = TextPaint(big).apply { color = MUTED; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
                c.drawText(arrow, x, base, p)
                x += p.measureText(arrow)
                time(arrives)
            }
            return base + big.fontMetrics.descent
        }

        /**
         * A time as a column ([width] wide): the live time in the warning colour over the struck-out planned one, or
         * the planned time alone. Returns its bottom.
         */
        fun timeColumn(t: ShareTime, x: Float, y: Float, size: Float): Float {
            val p = paint(size, bold = true, tabular = true)
            if (t.live != null) {
                p.color = LATE
                var b = y - p.fontMetrics.ascent
                c.drawText(t.live!!, x, b, p)
                val s = paint(size * 0.72f, MUTED, tabular = true).apply { isStrikeThruText = true }
                b += p.fontMetrics.descent - s.fontMetrics.ascent
                c.drawText(t.planned, x, b, s)
                return b + s.fontMetrics.descent
            }
            if (t.cancelled) {
                p.color = MUTED
                p.isStrikeThruText = true
            }
            val b = y - p.fontMetrics.ascent
            c.drawText(t.planned, x, b, p)
            return b + p.fontMetrics.descent
        }

        fun badgeSize(b: ShareBadge): Pair<Float, Float> {
            val p = paint(15f, android.graphics.Color.WHITE, bold = true, tabular = true)
            val textW = b.line?.let { 4 * U + p.measureText(it) } ?: 0f
            val w = maxOf(48 * U, 7 * U + 16 * U + textW + 7 * U)
            return w to 26 * U
        }

        /** A line badge (mode symbol and line on the line's colour) with its top left at [x], [y]; returns its width. */
        fun badge(b: ShareBadge, x: Float, y: Float): Float {
            val (w, h) = badgeSize(b)
            fill.color = b.argb.toInt()
            c.drawRoundRect(RectF(x, y, x + w, y + h), 8 * U, 8 * U, fill)
            val p = paint(15f, android.graphics.Color.WHITE, bold = true, tabular = true)
            val textW = b.line?.let { 4 * U + p.measureText(it) } ?: 0f
            val icon = 16 * U
            var cx = x + (w - icon - textW) / 2
            symbol(b.mode, cx, y + (h - icon) / 2, icon, android.graphics.Color.WHITE)
            cx += icon + 4 * U
            b.line?.let {
                val base = y + h / 2 - (p.fontMetrics.ascent + p.fontMetrics.descent) / 2
                c.drawText(it, cx, base, p)
            }
            return w
        }

        fun symbol(mode: Mode, x: Float, y: Float, size: Float, color: Int) {
            val path = Path(modePath(mode))
            path.transform(Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(x, y) })
            fill.color = color
            c.drawPath(path, fill)
        }

        fun chipPaint(chip: ShareChip) = paint(
            14f, toneColor(chip.tone), bold = chip.boxed || chip.tone == ShareTone.LATE || chip.tone == ShareTone.ON_TIME,
        )

        fun chipSize(chip: ShareChip): Pair<Float, Float> {
            val p = chipPaint(chip)
            val pad = if (chip.boxed) 7 * U else 0f
            return (p.measureText(chip.text) + 2 * pad) to 24 * U
        }

        fun chip(chip: ShareChip, x: Float, y: Float): Float {
            val (w, h) = chipSize(chip)
            val p = chipPaint(chip)
            if (chip.boxed) {
                fill.color = (toneColor(chip.tone) and 0x00FFFFFF) or (0x24 shl 24)
                c.drawRoundRect(RectF(x, y, x + w, y + h), 6 * U, 6 * U, fill)
            }
            val base = y + h / 2 - (p.fontMetrics.ascent + p.fontMetrics.descent) / 2
            c.drawText(chip.text, x + if (chip.boxed) 7 * U else 0f, base, p)
            return w
        }

        /** Badges, then chips, left to right, wrapping at [width]; returns the bottom. */
        fun flow(badges: List<ShareBadge>, chips: List<ShareChip>, x0: Float, y0: Float, width: Float): Float {
            var x = x0
            var y = y0
            val gap = 8 * U
            val lineH = 26 * U
            val items = badges.map { b -> badgeSize(b).first to { cx: Float, cy: Float -> badge(b, cx, cy); Unit } } +
                chips.map { ch -> chipSize(ch).first to { cx: Float, cy: Float -> chip(ch, cx, cy + (lineH - 24 * U) / 2); Unit } }
            if (items.isEmpty()) return y0
            for ((w, draw) in items) {
                if (x > x0 && x + w > x0 + width) {
                    x = x0
                    y += lineH + 6 * U
                }
                draw(x, y)
                x += w + gap
            }
            return y + lineH
        }

        fun row(r: ShareRow, prev: ShareRow?, y: Float): Float = when (r) {
            is ShareRow.LegHead -> legHead(r, prev, y)
            is ShareRow.Stop -> stop(r, y)
            is ShareRow.Skipped -> skipped(r, y)
            is ShareRow.Between -> between(r, y)
            is ShareRow.Day -> day(r, y)
            is ShareRow.Departure -> departure(r, prev, y)
            is ShareRow.Connection -> connection(r, prev, y)
        }

        fun legHead(r: ShareRow.LegHead, prev: ShareRow?, y0: Float): Float {
            val y = y0 + (if (prev == null) 12 else 10) * U
            val bw = badge(r.badge, PAD, y)
            val x = PAD + bw + 12 * U
            val p = paint(17f, bold = true)
            val l = layout(r.direction, p, WIDTH - PAD - x, maxLines = 2)
            // The direction centred on the badge when it is one line.
            val ty = if (l.lineCount == 1) y + (26 * U - l.height) / 2 else y
            c.withTranslation(x, ty) { l.draw(this) }
            var bottom = maxOf(y + 26 * U, ty + l.height)
            if (r.chips.isNotEmpty()) {
                // Beside a one-line direction when they fit, else under it.
                val gap = 8 * U
                val chipsW = r.chips.sumOf { chipSize(it).first.toDouble() }.toFloat() + gap * (r.chips.size - 1)
                val cx = x + l.getLineWidth(0) + 10 * U
                bottom = if (l.lineCount == 1 && cx + chipsW <= WIDTH - PAD) {
                    maxOf(bottom, flow(emptyList(), r.chips, cx, y, WIDTH - PAD - cx))
                } else {
                    flow(emptyList(), r.chips, x, bottom + 4 * U, WIDTH - PAD - x)
                }
            }
            return bottom + 8 * U
        }

        fun stop(r: ShareRow.Stop, y0: Float): Float {
            val endpoint = r.first || r.last
            val vpad = (if (endpoint) 9 else 5) * U
            val name = paint(if (endpoint) 16f else 15f, bold = endpoint)
            val nameLayout = layout(r.name, name, WIDTH - PAD - NAME_X, maxLines = 2)
            val top = y0 + vpad
            var bottom = top + nameLayout.height
            val detail = r.detail?.let { d -> layout(d.text, paint(13f, toneColor(d.tone)), WIDTH - PAD - NAME_X, maxLines = 2) }
            if (detail != null) bottom += 1 * U + detail.height
            // The time's first line sits on the name's first line.
            val timeBottom = r.time?.let { timeColumn(it, PAD, top + (nameLayout.getLineBaseline(0) + paint(15f).fontMetrics.ascent) - 1 * U, 15f) } ?: top
            bottom = maxOf(bottom, timeBottom) + vpad
            c.withTranslation(NAME_X, top) { nameLayout.draw(this) }
            detail?.let { c.withTranslation(NAME_X, top + nameLayout.height + 1 * U) { it.draw(this) } }
            // The line through the row and the stop's dot at the name's first line.
            val cx = PAD + TIME_COL + LINE_COL / 2
            val cy = top + nameLayout.getLineTop(0) + (nameLayout.getLineBottom(0) - nameLayout.getLineTop(0)) / 2f
            fill.color = r.argb.toInt()
            val half = 2 * U
            if (!r.first) c.drawRect(cx - half, y0, cx + half, cy, fill)
            if (!r.last) c.drawRect(cx - half, cy, cx + half, bottom, fill)
            val radius = if (endpoint) 7.5f * U else 4.5f * U
            c.drawCircle(cx, cy, radius, fill)
            if (endpoint) {
                fill.color = android.graphics.Color.WHITE
                c.drawCircle(cx, cy, radius - 3.2f * U, fill)
            }
            return bottom
        }

        fun skipped(r: ShareRow.Skipped, y0: Float): Float {
            val h = 30 * U
            val cx = PAD + TIME_COL + LINE_COL / 2
            stroke.color = r.argb.toInt()
            stroke.strokeWidth = 4 * U
            stroke.pathEffect = DashPathEffect(floatArrayOf(4 * U, 5 * U), 0f)
            c.drawLine(cx, y0, cx, y0 + h, stroke)
            stroke.pathEffect = null
            val p = paint(14f, MUTED).apply { typeface = Typeface.create("sans-serif", Typeface.ITALIC) }
            c.drawText(r.text, NAME_X, y0 + h / 2 - (p.fontMetrics.ascent + p.fontMetrics.descent) / 2, p)
            return y0 + h
        }

        fun between(r: ShareRow.Between, y0: Float): Float {
            val y = y0 + 8 * U
            val p = paint(14f, MUTED, medium = true)
            val x = NAME_X
            if (r.walk) {
                symbol(Mode.WALK, PAD + TIME_COL + (LINE_COL - 18 * U) / 2, y + 1 * U, 18 * U, MUTED)
            }
            val bottom = text(r.text, p, x, y, WIDTH - PAD - x, maxLines = 2)
            return maxOf(bottom, y + 20 * U) + 8 * U
        }

        fun day(r: ShareRow.Day, y0: Float): Float {
            val p = paint(13f, MUTED, medium = true)
            val h = 30 * U
            fill.color = DAY_BG
            c.drawRect(0f, y0, WIDTH.toFloat(), y0 + h, fill)
            c.drawText(r.text, PAD, y0 + h / 2 - (p.fontMetrics.ascent + p.fontMetrics.descent) / 2, p)
            return y0 + h
        }

        fun rowDivider(prev: ShareRow?, y: Float) {
            if (prev is ShareRow.Departure || prev is ShareRow.Connection) {
                fill.color = DIVIDER
                c.drawRect(PAD, y, WIDTH - PAD, y + 1 * U, fill)
            }
        }

        /** "8 min" right-aligned at the row's first line; returns its width (0 without). */
        fun clock(chip: ShareChip?, top: Float): Float {
            chip ?: return 0f
            val p = if (chip.tone == ShareTone.ACCENT) paint(17f, ACCENT, bold = true, tabular = true) else paint(13f, toneColor(chip.tone))
            val w = p.measureText(chip.text)
            c.drawText(chip.text, WIDTH - PAD - w, top - p.fontMetrics.ascent, p)
            return w + 12 * U
        }

        fun departure(r: ShareRow.Departure, prev: ShareRow?, y0: Float): Float {
            rowDivider(prev, y0)
            val top = y0 + 12 * U
            val timeBottom = timeColumn(r.time, PAD, top, 18f)
            val bx = PAD + 66 * U
            val bw = badge(r.badge, bx, top)
            val clockW = clock(r.clock, top)
            val x = bx + bw + 12 * U
            val w = WIDTH - PAD - clockW - x
            val dest = paint(17f, if (r.cancelled) MUTED else TEXT, medium = true)
            var bottom = text(r.destination, dest, x, top, w, maxLines = 2, strike = r.cancelled)
            if (r.chips.isNotEmpty()) bottom = flow(emptyList(), r.chips, x, bottom + 2 * U, w)
            return maxOf(bottom, timeBottom, top + 26 * U) + 12 * U
        }

        fun connection(r: ShareRow.Connection, prev: ShareRow?, y0: Float): Float {
            rowDivider(prev, y0)
            val top = y0 + 12 * U
            val depBottom = timeColumn(r.departs, PAD, top, 20f)
            val colW = paint(20f, bold = true, tabular = true).measureText("00:00")
            val arrow = paint(18f, MUTED)
            val ax = PAD + colW + 8 * U
            c.drawText("→", ax, top - paint(20f).fontMetrics.ascent, arrow)
            val arrX = ax + arrow.measureText("→") + 8 * U
            val arrBottom = timeColumn(r.arrives, arrX, top, 20f)
            val clockW = clock(r.clock, top)
            val sx = arrX + colW + 16 * U
            val sumBottom = text(r.summary, paint(14f, MUTED), sx, top + 3 * U, WIDTH - PAD - clockW - sx, maxLines = 2)
            var bottom = maxOf(depBottom, arrBottom, sumBottom) + 8 * U
            bottom = flow(r.badges, r.chips, PAD, bottom, WIDTH - 2 * PAD)
            return bottom + 12 * U
        }
    }
}
