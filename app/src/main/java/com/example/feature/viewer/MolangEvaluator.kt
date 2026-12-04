package com.example.feature.viewer

import com.example.core.model.BoneAnimationChannel
import com.example.core.model.MolangKeyframe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.truncate

/**
 * Lightweight, allocation-minimal Minecraft Bedrock Molang expression compiler & evaluator.
 * Supports `query.*` (`q.*`), `math.*` (with degree-based trig matching Bedrock specs),
 * `variable.*` (`v.*`), `temp.*` (`t.*`), arithmetic/logic operators, and ternary `?:`.
 */
data class MolangContext(
    var animTime: Float = 0f,
    var lifeTime: Float = 0f,
    var groundSpeed: Float = 1f,
    var modifiedMoveSpeed: Float = 1f,
    var isMoving: Float = 1f,
    var targetXRot: Float = 0f,
    var targetYRot: Float = 0f,
    val variables: MutableMap<String, Float> = HashMap()
) {
    fun lookup(name: String): Float {
        val lower = name.lowercase()
        return when (lower) {
            "query.anim_time", "q.anim_time" -> animTime
            "query.life_time", "q.life_time" -> lifeTime
            "query.ground_speed", "q.ground_speed" -> groundSpeed
            "query.modified_move_speed", "q.modified_move_speed" -> modifiedMoveSpeed
            "query.is_moving", "q.is_moving" -> isMoving
            "query.target_x_rotation", "q.target_x_rotation", "query.head_x_rotation" -> targetXRot
            "query.target_y_rotation", "q.target_y_rotation", "query.head_y_rotation" -> targetYRot
            "math.pi" -> PI.toFloat()
            "true" -> 1f
            "false" -> 0f
            else -> {
                val stripped = lower
                    .removePrefix("variable.").removePrefix("v.")
                    .removePrefix("temp.").removePrefix("t.")
                variables[lower] ?: variables[stripped] ?: 0f
            }
        }
    }
}

sealed interface MolangNode {
    fun eval(ctx: MolangContext): Float
}

private class ConstNode(private val v: Float) : MolangNode {
    override fun eval(ctx: MolangContext): Float = v
}

private class VarNode(private val name: String) : MolangNode {
    override fun eval(ctx: MolangContext): Float = ctx.lookup(name)
}

private class UnaryNode(private val op: Char, private val inner: MolangNode) : MolangNode {
    override fun eval(ctx: MolangContext): Float {
        val x = inner.eval(ctx)
        return when (op) {
            '-' -> -x
            '!' -> if (x == 0f) 1f else 0f
            else -> x
        }
    }
}

private class BinaryNode(
    private val op: String,
    private val left: MolangNode,
    private val right: MolangNode
) : MolangNode {
    override fun eval(ctx: MolangContext): Float {
        if (op == "&&") return if (left.eval(ctx) != 0f && right.eval(ctx) != 0f) 1f else 0f
        if (op == "||") return if (left.eval(ctx) != 0f || right.eval(ctx) != 0f) 1f else 0f
        val a = left.eval(ctx)
        val b = right.eval(ctx)
        return when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (abs(b) < 1e-6f) 0f else a / b
            "<" -> if (a < b) 1f else 0f
            "<=" -> if (a <= b) 1f else 0f
            ">" -> if (a > b) 1f else 0f
            ">=" -> if (a >= b) 1f else 0f
            "==" -> if (abs(a - b) < 1e-5f) 1f else 0f
            "!=" -> if (abs(a - b) >= 1e-5f) 1f else 0f
            else -> 0f
        }
    }
}

private class TernaryNode(
    private val cond: MolangNode,
    private val onTrue: MolangNode,
    private val onFalse: MolangNode
) : MolangNode {
    override fun eval(ctx: MolangContext): Float =
        if (cond.eval(ctx) != 0f) onTrue.eval(ctx) else onFalse.eval(ctx)
}

private class CallNode(
    private val fn: String,
    private val args: List<MolangNode>
) : MolangNode {
    override fun eval(ctx: MolangContext): Float {
        val a0 = args.getOrNull(0)?.eval(ctx) ?: 0f
        val a1 = args.getOrNull(1)?.eval(ctx) ?: 0f
        val a2 = args.getOrNull(2)?.eval(ctx) ?: 0f
        return when (fn.lowercase()) {
            "math.sin" -> sin(Math.toRadians(a0.toDouble())).toFloat()
            "math.cos" -> cos(Math.toRadians(a0.toDouble())).toFloat()
            "math.abs" -> abs(a0)
            "math.floor" -> floor(a0)
            "math.ceil" -> ceil(a0)
            "math.round" -> round(a0)
            "math.trunc" -> truncate(a0)
            "math.sqrt" -> if (a0 <= 0f) 0f else sqrt(a0)
            "math.pow" -> a0.toDouble().pow(a1.toDouble()).toFloat()
            "math.min" -> min(a0, a1)
            "math.max" -> max(a0, a1)
            "math.clamp" -> a0.coerceIn(min(a1, a2), max(a1, a2))
            "math.lerp" -> a0 + (a1 - a0) * a2
            "math.lerprotate" -> {
                var diff = ((a1 - a0 + 180f) % 360f)
                if (diff < 0f) diff += 360f
                a0 + (diff - 180f) * a2
            }
            "math.mod" -> if (abs(a1) < 1e-6f) 0f else a0 % a1
            "math.hermite_blend" -> 3f * a0 * a0 - 2f * a0 * a0 * a0
            else -> 0f
        }
    }
}

object MolangEvaluator {

    private val cache = object : LinkedHashMap<String, MolangNode>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MolangNode>?): Boolean = size > 512
    }

    fun compile(expr: String): MolangNode {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return ConstNode(0f)
        trimmed.toFloatOrNull()?.let { return ConstNode(it) }
        synchronized(cache) {
            cache[trimmed]?.let { return it }
        }
        val parsed = runCatching { Parser(trimmed).parse() }.getOrElse { ConstNode(0f) }
        synchronized(cache) {
            cache[trimmed] = parsed
        }
        return parsed
    }

    fun evaluate(expr: String, ctx: MolangContext): Float = compile(expr).eval(ctx)

    /**
     * Evaluates a [BoneAnimationChannel]'s rotation, position, or scale at [timeSec] into [out3],
     * supporting both numeric keyframes (linear + catmullrom) and Molang string expressions.
     * Returns true if the channel modified [out3].
     */
    fun sampleChannel(
        channel: BoneAnimationChannel?,
        kind: ChannelKind,
        timeSec: Float,
        ctx: MolangContext,
        out3: FloatArray
    ): Boolean {
        if (channel == null) return false
        val molangFrames = when (kind) {
            ChannelKind.ROTATION -> channel.molangRotation
            ChannelKind.POSITION -> channel.molangPosition
            ChannelKind.SCALE -> channel.molangScale
        }
        if (molangFrames.isNotEmpty()) {
            ctx.animTime = timeSec
            if (molangFrames.size == 1 || timeSec <= molangFrames.first().timeSec) {
                evalKeyframe(molangFrames.first(), ctx, out3)
                return true
            }
            if (timeSec >= molangFrames.last().timeSec) {
                evalKeyframe(molangFrames.last(), ctx, out3)
                return true
            }
            for (i in 0 until molangFrames.lastIndex) {
                val a = molangFrames[i]
                val b = molangFrames[i + 1]
                if (timeSec in a.timeSec..b.timeSec) {
                    val span = (b.timeSec - a.timeSec).coerceAtLeast(0.0001f)
                    val t = (timeSec - a.timeSec) / span
                    val vA = FloatArray(3)
                    val vB = FloatArray(3)
                    evalKeyframe(a, ctx, vA)
                    evalKeyframe(b, ctx, vB)
                    if (a.lerpMode.equals("catmullrom", true) && molangFrames.size >= 3) {
                        val prev = molangFrames[(i - 1).coerceAtLeast(0)]
                        val next = molangFrames[(i + 2).coerceAtMost(molangFrames.lastIndex)]
                        val vP = FloatArray(3); evalKeyframe(prev, ctx, vP)
                        val vN = FloatArray(3); evalKeyframe(next, ctx, vN)
                        for (k in 0..2) {
                            out3[k] = catmullRom(vP[k], vA[k], vB[k], vN[k], t)
                        }
                    } else {
                        for (k in 0..2) {
                            out3[k] = vA[k] + (vB[k] - vA[k]) * t
                        }
                    }
                    return true
                }
            }
        }

        val map = when (kind) {
            ChannelKind.ROTATION -> channel.rotationKeyframes
            ChannelKind.POSITION -> channel.positionKeyframes
            ChannelKind.SCALE -> channel.scaleKeyframes
        }
        if (map.isEmpty()) return false
        val sorted = map.entries.sortedBy { it.key }
        if (timeSec <= sorted.first().key) {
            val v = sorted.first().value
            out3[0] = v.getOrElse(0) { 0f }
            out3[1] = v.getOrElse(1) { 0f }
            out3[2] = v.getOrElse(2) { 0f }
            return true
        }
        if (timeSec >= sorted.last().key) {
            val v = sorted.last().value
            out3[0] = v.getOrElse(0) { 0f }
            out3[1] = v.getOrElse(1) { 0f }
            out3[2] = v.getOrElse(2) { 0f }
            return true
        }
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (timeSec in a.key..b.key) {
                val frac = (timeSec - a.key) / (b.key - a.key).coerceAtLeast(0.0001f)
                out3[0] = a.value[0] + (b.value[0] - a.value[0]) * frac
                out3[1] = a.value[1] + (b.value[1] - a.value[1]) * frac
                out3[2] = a.value[2] + (b.value[2] - a.value[2]) * frac
                return true
            }
        }
        return false
    }

    private fun evalKeyframe(kf: MolangKeyframe, ctx: MolangContext, out3: FloatArray) {
        out3[0] = kf.xExpr?.let { evaluate(it, ctx) } ?: kf.constX
        out3[1] = kf.yExpr?.let { evaluate(it, ctx) } ?: kf.constY
        out3[2] = kf.zExpr?.let { evaluate(it, ctx) } ?: kf.constZ
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    enum class ChannelKind { ROTATION, POSITION, SCALE }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parse(): MolangNode {
            // Multiple semicolon-separated statements: return last expression value (ignoring return keyword)
            var last: MolangNode = ConstNode(0f)
            while (true) {
                skipWs()
                if (pos >= src.length) break
                if (src.startsWith("return", pos) && (pos + 6 >= src.length || !src[pos + 6].isLetterOrDigit())) {
                    pos += 6
                    skipWs()
                }
                last = parseTernary()
                skipWs()
                if (pos < src.length && src[pos] == ';') pos++ else break
            }
            return last
        }

        private fun parseTernary(): MolangNode {
            val cond = parseOr()
            skipWs()
            if (pos < src.length && src[pos] == '?') {
                pos++
                val t = parseTernary()
                skipWs()
                val f = if (pos < src.length && src[pos] == ':') {
                    pos++
                    parseTernary()
                } else ConstNode(0f)
                return TernaryNode(cond, t, f)
            }
            return cond
        }

        private fun parseOr(): MolangNode {
            var n = parseAnd()
            while (true) {
                skipWs()
                if (src.startsWith("||", pos)) {
                    pos += 2
                    n = BinaryNode("||", n, parseAnd())
                } else break
            }
            return n
        }

        private fun parseAnd(): MolangNode {
            var n = parseEq()
            while (true) {
                skipWs()
                if (src.startsWith("&&", pos)) {
                    pos += 2
                    n = BinaryNode("&&", n, parseEq())
                } else break
            }
            return n
        }

        private fun parseEq(): MolangNode {
            var n = parseRel()
            while (true) {
                skipWs()
                when {
                    src.startsWith("==", pos) -> { pos += 2; n = BinaryNode("==", n, parseRel()) }
                    src.startsWith("!=", pos) -> { pos += 2; n = BinaryNode("!=", n, parseRel()) }
                    else -> return n
                }
            }
        }

        private fun parseRel(): MolangNode {
            var n = parseAdd()
            while (true) {
                skipWs()
                when {
                    src.startsWith("<=", pos) -> { pos += 2; n = BinaryNode("<=", n, parseAdd()) }
                    src.startsWith(">=", pos) -> { pos += 2; n = BinaryNode(">=", n, parseAdd()) }
                    pos < src.length && src[pos] == '<' -> { pos++; n = BinaryNode("<", n, parseAdd()) }
                    pos < src.length && src[pos] == '>' -> { pos++; n = BinaryNode(">", n, parseAdd()) }
                    else -> return n
                }
            }
        }

        private fun parseAdd(): MolangNode {
            var n = parseMul()
            while (true) {
                skipWs()
                when {
                    pos < src.length && src[pos] == '+' -> { pos++; n = BinaryNode("+", n, parseMul()) }
                    pos < src.length && src[pos] == '-' -> { pos++; n = BinaryNode("-", n, parseMul()) }
                    else -> return n
                }
            }
        }

        private fun parseMul(): MolangNode {
            var n = parseUnary()
            while (true) {
                skipWs()
                when {
                    pos < src.length && src[pos] == '*' -> { pos++; n = BinaryNode("*", n, parseUnary()) }
                    pos < src.length && src[pos] == '/' -> { pos++; n = BinaryNode("/", n, parseUnary()) }
                    else -> return n
                }
            }
        }

        private fun parseUnary(): MolangNode {
            skipWs()
            if (pos < src.length && (src[pos] == '-' || src[pos] == '+' || src[pos] == '!')) {
                val op = src[pos++]
                return UnaryNode(op, parseUnary())
            }
            return parsePrimary()
        }

        private fun parsePrimary(): MolangNode {
            skipWs()
            if (pos >= src.length) return ConstNode(0f)
            val ch = src[pos]
            if (ch == '(') {
                pos++
                val inner = parseTernary()
                skipWs()
                if (pos < src.length && src[pos] == ')') pos++
                return inner
            }
            if (ch.isDigit() || ch == '.') {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E')) {
                    pos++
                }
                return ConstNode(src.substring(start, pos).toFloatOrNull() ?: 0f)
            }
            if (ch.isLetter() || ch == '_') {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_' || src[pos] == '.')) {
                    pos++
                }
                val ident = src.substring(start, pos)
                skipWs()
                if (pos < src.length && src[pos] == '(') {
                    pos++
                    val args = ArrayList<MolangNode>(3)
                    skipWs()
                    if (pos < src.length && src[pos] != ')') {
                        while (true) {
                            args += parseTernary()
                            skipWs()
                            if (pos < src.length && src[pos] == ',') pos++ else break
                        }
                    }
                    if (pos < src.length && src[pos] == ')') pos++
                    return CallNode(ident, args)
                }
                return VarNode(ident)
            }
            pos++
            return ConstNode(0f)
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
