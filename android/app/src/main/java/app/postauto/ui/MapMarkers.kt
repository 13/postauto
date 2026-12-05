package app.postauto.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import app.postauto.core.Mode
import kotlin.math.cos
import kotlin.math.sin

/*
 * The ride map's vehicle markers as bitmaps for MapLibre's symbol layers: a rounded badge in the line's colour with
 * the mode's icon and the line number in white, so a vehicle never passes for a stop (those are round dots). The
 * rider's own one is larger with a ring around it; the heading is a separate chevron image the map rotates.
 */

/** The size of one badge in dp (without its shadow margin): for placing the heading chevron just outside it. */
data class BadgeSize(val width: Float, val height: Float)

/** One badge image: its bitmap and its size in dp. */
class Badge(val bitmap: Bitmap, val size: BadgeSize)

/** Height of the other vehicles' badges and of the rider's own one, in dp. */
private const val OTHER_HEIGHT = 22f
private const val OWN_HEIGHT = 30f
/** The rider's ring and the shadow margin around a badge, in dp. */
private const val OWN_RING = 4f
private const val MARGIN = 3f
/** The chevron image's size, in dp. */
const val CHEVRON_DP = 16f

private fun modePath(mode: Mode): String = when (mode) {
    Mode.TRAIN -> AppIcons.TRAIN_PATH
    Mode.CABLEWAY -> AppIcons.CABLE_CAR_PATH
    else -> AppIcons.BUS_PATH
}

/** White text on the line colour, black on the few very light ones (white would vanish). */
private fun textColorOn(argb: Long): Int {
    val r = (argb shr 16 and 0xFF) / 255.0
    val g = (argb shr 8 and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
    return if (lum > 0.75) android.graphics.Color.BLACK else android.graphics.Color.WHITE
}

/** The image name of a badge: one bitmap per mode, line, colour, own/other and hollow (the map caches them by name). */
fun badgeName(mode: Mode, line: String, argb: Long, own: Boolean, hollow: Boolean = false) =
    "badge-${mode.name}-$line-${argb.toString(16)}-$own" + if (hollow) "-hollow" else ""

fun chevronName(argb: Long) = "chevron-${argb.toString(16)}"

/**
 * Draws a badge: [line] with the [mode]'s icon on a pill in [argb]; [own]: larger, with a ring in the line's colour;
 * [hollow]: an estimated place (no GPS), white with a dashed outline, icon and number in the line's colour.
 */
fun drawBadge(density: Float, mode: Mode, line: String, argb: Long, own: Boolean, hollow: Boolean = false): Badge {
    val h = (if (own) OWN_HEIGHT else OTHER_HEIGHT) * density
    val ring = if (own) OWN_RING * density else 0f
    val margin = MARGIN * density
    val pad = h * 0.28f
    val icon = h * 0.62f
    val gap = if (line.isEmpty()) 0f else h * 0.12f
    val lineColor = (argb or 0xFF000000).toInt()
    // On white, a very light line colour would vanish: dark grey then.
    val ink = if (hollow) (if (textColorOn(argb) == android.graphics.Color.BLACK) 0xFF424242.toInt() else lineColor) else textColorOn(argb)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        textSize = h * 0.55f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val textWidth = text.measureText(line)
    val w = maxOf(h, pad + icon + gap + textWidth + pad)
    val bw = w + 2 * ring + 2 * margin
    val bh = h + 2 * ring + 2 * margin
    val bitmap = createBitmap(kotlin.math.ceil(bw).toInt(), kotlin.math.ceil(bh).toInt())
    val c = Canvas(bitmap)
    val pill = RectF(margin + ring, margin + ring, margin + ring + w, margin + ring + h)
    if (own) {
        // The highlight ring: the line's colour, see-through, around a white edge.
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor; alpha = 90 }
        val outer = RectF(pill.left - ring, pill.top - ring, pill.right + ring, pill.bottom + ring)
        c.drawRoundRect(outer, outer.height() / 2, outer.height() / 2, halo)
    }
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (hollow) android.graphics.Color.WHITE else lineColor
        setShadowLayer(margin * 0.8f, 0f, margin * 0.3f, 0x55000000)
    }
    c.drawRoundRect(pill, h / 2, h / 2, fill)
    val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        if (hollow) {
            strokeWidth = (if (own) 3f else 2f) * density
            color = ink
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * density, 2.5f * density), 0f)
        } else {
            strokeWidth = (if (own) 2.5f else 1.5f) * density
            color = android.graphics.Color.WHITE
        }
    }
    val inset = edge.strokeWidth / 2
    c.drawRoundRect(RectF(pill.left + inset, pill.top + inset, pill.right - inset, pill.bottom - inset), h / 2 - inset, h / 2 - inset, edge)
    // The mode's icon (a 24-unit Material path) scaled into the badge.
    val path: Path = PathParser.createPathFromPathData(modePath(mode))
    val m = Matrix()
    val left = if (line.isEmpty()) pill.centerX() - icon / 2 else pill.left + pad
    m.setScale(icon / 24f, icon / 24f)
    m.postTranslate(left, pill.centerY() - icon / 2)
    path.transform(m)
    c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink })
    if (line.isNotEmpty()) {
        val y = pill.centerY() - (text.descent() + text.ascent()) / 2
        c.drawText(line, left + icon + gap, y, text)
    }
    return Badge(bitmap, BadgeSize((w + 2 * ring) / density, (h + 2 * ring) / density))
}

/** A chevron pointing up (north on the map before rotation), in the line's colour with a white edge (seen on its line too). */
fun drawChevron(density: Float, argb: Long): Bitmap {
    val s = CHEVRON_DP * density
    val bitmap = createBitmap(kotlin.math.ceil(s).toInt(), kotlin.math.ceil(s).toInt())
    val c = Canvas(bitmap)
    val p = Path().apply {
        moveTo(s / 2, s * 0.08f)
        lineTo(s * 0.92f, s * 0.86f)
        lineTo(s / 2, s * 0.64f)
        lineTo(s * 0.08f, s * 0.86f)
        close()
    }
    c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (argb or 0xFF000000).toInt() })
    c.drawPath(
        p,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            strokeJoin = Paint.Join.ROUND
            color = android.graphics.Color.WHITE
        },
    )
    return bitmap
}

/**
 * How far from a badge's centre the chevron goes for [bearing] (degrees, clockwise from up), in dp: just outside
 * the pill's edge in that direction. The map is not rotated (gestures off), so up is north.
 */
fun chevronDistance(size: BadgeSize, bearing: Double): Float {
    val hw = size.width / 2
    val hh = size.height / 2
    val dx = sin(Math.toRadians(bearing)).toFloat()
    val dy = -cos(Math.toRadians(bearing)).toFloat()
    fun inside(t: Float): Boolean {
        val x = kotlin.math.abs(dx * t)
        val y = kotlin.math.abs(dy * t)
        val straight = hw - hh
        return if (x <= straight) y <= hh else (x - straight) * (x - straight) + y * y <= hh * hh
    }
    var lo = 0f
    var hi = hw + hh
    repeat(20) {
        val mid = (lo + hi) / 2
        if (inside(mid)) lo = mid else hi = mid
    }
    return lo + CHEVRON_DP * 0.5f + 1f
}
