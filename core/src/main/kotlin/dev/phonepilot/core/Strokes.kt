package dev.phonepilot.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class Point(val x: Float, val y: Float)

/** One line drawn without lifting the finger. */
class Stroke(val points: List<Point>) {
    val length get() = points.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum()
    /** The longer side of the box around it. */
    val extent get() = max(points.maxOf { it.x } - points.minOf { it.x }, points.maxOf { it.y } - points.minOf { it.y })
}

/** Turns SVG path data, which models write well, into strokes of straight pieces. */
object SvgPath {
    private val token = Regex("([MmLlHhVvCcSsQqTtAaZz])|([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)")
    private val counts = mapOf('M' to 2, 'L' to 2, 'H' to 1, 'V' to 1, 'C' to 6, 'S' to 4, 'Q' to 4, 'T' to 2, 'A' to 7, 'Z' to 0)

    /** @throws IllegalArgumentException if [data] is not a path. */
    fun parse(data: String): List<Stroke> {
        require(data.replace(token, "").all { it.isWhitespace() || it == ',' }) { "Not SVG path data: ${data.take(60)}" }
        val tokens = token.findAll(data).map { it.value }.toList()
        val strokes = mutableListOf<MutableList<Point>>()
        var at = Point(0f, 0f)
        var start = at
        /** The last control point, for the smooth curves S and T. */
        var control: Point? = null
        var before = ' '
        var command = ' '
        var i = 0
        fun line() = strokes.lastOrNull() ?: throw IllegalArgumentException("A path must start with M.")
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) command = tokens[i++][0] else require(command != ' ' && command.uppercaseChar() != 'Z') { "A path must start with M." }
            val kind = command.uppercaseChar()
            val count = counts.getValue(kind)
            require(i + count <= tokens.size && (i until i + count).none { tokens[it][0].isLetter() }) { "Numbers are missing after $command." }
            val n = FloatArray(count) { tokens[i + it].toFloat() }
            i += count
            val from = at
            val (ox, oy) = if (command.isLowerCase()) from.x to from.y else 0f to 0f
            fun p(k: Int) = Point(n[k] + ox, n[k + 1] + oy)
            fun mirrored(vararg kinds: Char) = control?.takeIf { before in kinds }?.let { Point(2 * from.x - it.x, 2 * from.y - it.y) } ?: from
            when (kind) {
                'M' -> { at = p(0); start = at; strokes += mutableListOf(at); command = if (command == 'm') 'l' else 'L' }
                'L' -> { at = p(0); line() += at }
                'H' -> { at = Point(n[0] + ox, from.y); line() += at }
                'V' -> { at = Point(from.x, n[0] + oy); line() += at }
                'C', 'S' -> {
                    val a = if (kind == 'C') p(0) else mirrored('C', 'S')
                    val b = p(count - 4)
                    at = p(count - 2)
                    line() += cubic(from, a, b, at)
                    control = b
                }
                'Q', 'T' -> {
                    val c = if (kind == 'Q') p(0) else mirrored('Q', 'T')
                    at = p(count - 2)
                    fun third(end: Point) = Point(end.x + (c.x - end.x) * 2 / 3, end.y + (c.y - end.y) * 2 / 3)
                    line() += cubic(from, third(from), third(at), at)
                    control = c
                }
                'A' -> { at = p(5); line() += arc(from, n, at) }
                'Z' -> { line() += start; at = start }
            }
            // After closing, a further line starts a new stroke at the same point.
            if (kind == 'Z' && i < tokens.size && tokens[i][0].uppercaseChar() != 'M') strokes += mutableListOf(start)
            before = kind
        }
        return strokes.filter { it.size > 1 }.map(::Stroke)
    }

    private fun steps(length: Float) = ceil(length / 12).toInt().coerceIn(4, 80)

    private fun cubic(a: Point, b: Point, c: Point, d: Point): List<Point> {
        val n = steps(hypot(b.x - a.x, b.y - a.y) + hypot(c.x - b.x, c.y - b.y) + hypot(d.x - c.x, d.y - c.y))
        return (1..n).map { k ->
            val t = k / n.toFloat()
            val u = 1 - t
            fun mix(p: Float, q: Float, r: Float, s: Float) = u * u * u * p + 3 * u * u * t * q + 3 * u * t * t * r + t * t * t * s
            Point(mix(a.x, b.x, c.x, d.x), mix(a.y, b.y, c.y, d.y))
        }
    }

    /** The conversion from the SVG specification, appendix B.2.4. */
    private fun arc(from: Point, n: FloatArray, to: Point): List<Point> {
        var rx = abs(n[0]).toDouble()
        var ry = abs(n[1]).toDouble()
        if (rx == 0.0 || ry == 0.0 || from == to) return listOf(to)
        val turn = n[2] * PI / 180
        val large = n[3] != 0f
        val sweep = n[4] != 0f
        val dx = (from.x - to.x) / 2.0
        val dy = (from.y - to.y) / 2.0
        val x = cos(turn) * dx + sin(turn) * dy
        val y = -sin(turn) * dx + cos(turn) * dy
        val grow = x * x / (rx * rx) + y * y / (ry * ry)
        if (grow > 1) { rx *= sqrt(grow); ry *= sqrt(grow) }
        val top = rx * rx * ry * ry - rx * rx * y * y - ry * ry * x * x
        val f = sqrt(max(0.0, top / (rx * rx * y * y + ry * ry * x * x))) * if (large == sweep) -1 else 1
        val cx = f * rx * y / ry
        val cy = -f * ry * x / rx
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double) =
            acos(((ux * vx + uy * vy) / (hypot(ux, uy) * hypot(vx, vy))).coerceIn(-1.0, 1.0)) * if (ux * vy - uy * vx < 0) -1 else 1
        val first = angle(1.0, 0.0, (x - cx) / rx, (y - cy) / ry)
        var delta = angle((x - cx) / rx, (y - cy) / ry, (-x - cx) / rx, (-y - cy) / ry)
        if (!sweep && delta > 0) delta -= 2 * PI
        if (sweep && delta < 0) delta += 2 * PI
        val mx = cos(turn) * cx - sin(turn) * cy + (from.x + to.x) / 2
        val my = sin(turn) * cx + cos(turn) * cy + (from.y + to.y) / 2
        val count = steps((abs(delta) * max(rx, ry)).toFloat())
        return (1..count).map { k ->
            val a = first + delta * k / count
            if (k == count) to
            else Point((mx + rx * cos(a) * cos(turn) - ry * sin(a) * sin(turn)).toFloat(), (my + rx * cos(a) * sin(turn) + ry * sin(a) * cos(turn)).toFloat())
        }
    }
}
