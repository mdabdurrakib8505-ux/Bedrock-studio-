package com.example.feature.viewer

import com.example.core.model.BoneAnimationChannel
import com.example.core.model.MolangKeyframe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.truncate
import kotlin.random.Random

/**
 * Full Minecraft Bedrock Molang Lexer, AST Compiler, and Evaluator.
 * Supports:
 * - Numeric literals, booleans, `'single-quoted strings'`, `[arrays]`, and dotted structs (`v.foo.bar = 1`)
 * - Scopes `variable.`/`v.`, `temp.`/`t.`, `context.`/`c.`, `query.`/`q.`, `math.*` (degree trig!)
 * - Operators: `??`, `?:`, `&&`, `||`, `==`, `!=`, `<`, `<=`, `>`, `>=`, `+`, `-`, `*`, `/`, `!`, `=`, `;`, `->`
 * - Control flow: `loop(n, expr)`, `for_each(v.x, array, expr)`, `break`, `continue`, `return`, `{ block }`
 */
data class MolangContext(
    var animTime: Float = 0f,
    var lifeTime: Float = 0f,
    var groundSpeed: Float = 1f,
    var modifiedMoveSpeed: Float = 1f,
    var isMoving: Float = 1f,
    var targetXRot: Float = 0f,
    var targetYRot: Float = 0f,
    val variables: MutableMap<String, Float> = HashMap(),
    val richVariables: MutableMap<String, MolangValue> = HashMap()
) {
    fun lookup(name: String): Float = lookupValue(name).toFloat()

    fun lookupValue(name: String): MolangValue {
        val lower = name.lowercase()
        richVariables[lower]?.let { return it }
        return when (lower) {
            "query.anim_time", "q.anim_time" -> MolangValue.Num(animTime.toDouble())
            "query.life_time", "q.life_time" -> MolangValue.Num(lifeTime.toDouble())
            "query.ground_speed", "q.ground_speed" -> MolangValue.Num(groundSpeed.toDouble())
            "query.modified_move_speed", "q.modified_move_speed" -> MolangValue.Num(modifiedMoveSpeed.toDouble())
            "query.is_moving", "q.is_moving" -> MolangValue.Num(isMoving.toDouble())
            "query.target_x_rotation", "q.target_x_rotation", "query.head_x_rotation", "q.head_x_rotation" ->
                MolangValue.Num(targetXRot.toDouble())
            "query.target_y_rotation", "q.target_y_rotation", "query.head_y_rotation", "q.head_y_rotation" ->
                MolangValue.Num(targetYRot.toDouble())
            "query.max_health", "q.max_health" -> {
                MolangValue.Num((variables[lower] ?: 20f).toDouble())
            }
            "query.health", "q.health" -> {
                MolangValue.Num((variables[lower] ?: 20f).toDouble())
            }
            "math.pi" -> MolangValue.Num(PI)
            "true" -> MolangValue.Num(1.0)
            "false" -> MolangValue.Num(0.0)
            else -> {
                val stripped = stripScopePrefix(lower)
                richVariables[stripped]?.let { return it }
                val f = variables[lower] ?: variables[stripped]
                if (f != null) MolangValue.Num(f.toDouble()) else MolangValue.Unassigned
            }
        }
    }

    fun assignValue(rawName: String, value: MolangValue) {
        val lower = rawName.lowercase()
        val stripped = stripScopePrefix(lower)
        richVariables[lower] = value
        richVariables[stripped] = value
        val num = value.toFloat()
        variables[lower] = num
        variables[stripped] = num
    }

    private fun stripScopePrefix(lower: String): String =
        lower.removePrefix("variable.").removePrefix("v.")
            .removePrefix("temp.").removePrefix("t.")
            .removePrefix("context.").removePrefix("c.")
            .removePrefix("query.").removePrefix("q.")
}

sealed interface MolangValue {
    data object Unassigned : MolangValue
    data class Num(val v: Double) : MolangValue
    data class Str(val s: String) : MolangValue
    data class Arr(val items: MutableList<MolangValue>) : MolangValue
    data class Struct(val fields: MutableMap<String, MolangValue>) : MolangValue

    fun toDouble(): Double = when (this) {
        Unassigned -> 0.0
        is Num -> v
        is Str -> if (s.isNotEmpty()) 1.0 else 0.0
        is Arr -> items.size.toDouble()
        is Struct -> fields.size.toDouble()
    }

    fun toFloat(): Float = toDouble().toFloat()
    fun toBool(): Boolean = when (this) {
        Unassigned -> false
        is Num -> abs(v) > 1e-7
        is Str -> s.isNotEmpty()
        is Arr -> items.isNotEmpty()
        is Struct -> fields.isNotEmpty()
    }

    fun typeLabel(): String = when (this) {
        Unassigned -> "unassigned (0.0)"
        is Num -> "number"
        is Str -> "string"
        is Arr -> "array[${items.size}]"
        is Struct -> "struct{${fields.size}}"
    }

    fun format(): String = when (this) {
        Unassigned -> "0.0"
        is Num -> {
            if (v.isNaN() || v.isInfinite()) "0.0"
            else if (abs(v - v.toLong()) < 1e-6) "${v.toLong()}.0"
            else String.format(java.util.Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
        }
        is Str -> "'$s'"
        is Arr -> "[${items.joinToString(", ") { it.format() }}]"
        is Struct -> "{${fields.entries.joinToString(", ") { "${it.key}: ${it.value.format()}" }}}"
    }
}

data class MolangEvalResult(
    val value: MolangValue,
    val formattedValue: String,
    val typeLabel: String,
    val asFloat: Float,
    val stepsExecuted: Int,
    val mutatedVars: Map<String, String>,
    val errorMessage: String? = null,
    val errorPosition: Int = -1
)

class MolangSyntaxException(val pos: Int, message: String) : RuntimeException(message)

sealed interface MolangNode {
    fun eval(ctx: MolangContext): Float = evalRich(ctx, EvalGuard()).toFloat()
    fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue
}

class EvalGuard(val maxSteps: Int = 20_000) {
    var steps: Int = 0
    var breakHit: Boolean = false
    var continueHit: Boolean = false
    var returnValue: MolangValue? = null
    val mutatedVars: MutableMap<String, String> = LinkedHashMap()

    fun tick(pos: Int = -1) {
        if (++steps > maxSteps) {
            throw MolangSyntaxException(pos, "Molang step limit ($maxSteps) exceeded — possible infinite loop")
        }
    }
}

private class ConstNode(private val v: MolangValue) : MolangNode {
    override fun eval(ctx: MolangContext): Float = v.toFloat()
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        return v
    }
}

private class VarNode(private val name: String) : MolangNode {
    override fun eval(ctx: MolangContext): Float = ctx.lookup(name)
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        return ctx.lookupValue(name)
    }
}

private class ArrayLiteralNode(private val items: List<MolangNode>) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        return MolangValue.Arr(items.map { it.evalRich(ctx, guard) }.toMutableList())
    }
}

private class IndexNode(private val target: MolangNode, private val indexExpr: MolangNode) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val arr = target.evalRich(ctx, guard) as? MolangValue.Arr ?: return MolangValue.Unassigned
        val idx = indexExpr.evalRich(ctx, guard).toDouble().toInt()
        return arr.items.getOrElse(idx) { MolangValue.Unassigned }
    }
}

private class MemberAccessNode(private val target: MolangNode, private val field: String) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val struct = target.evalRich(ctx, guard) as? MolangValue.Struct ?: return MolangValue.Unassigned
        return struct.fields[field.lowercase()] ?: MolangValue.Unassigned
    }
}

private class AssignNode(
    private val rawTargetPath: String,
    private val valueExpr: MolangNode
) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val value = valueExpr.evalRich(ctx, guard)
        val lower = rawTargetPath.lowercase()
        val parts = lower.split('.')
        // Support struct nesting like v.foo.bar = 1
        val scopeKnown = parts.firstOrNull() in setOf("v", "variable", "t", "temp", "c", "context")
        if (scopeKnown && parts.size > 2) {
            val rootKey = "${parts[0]}.${parts[1]}"
            val existingRoot = (ctx.lookupValue(rootKey) as? MolangValue.Struct)
                ?: MolangValue.Struct(LinkedHashMap()).also { ctx.assignValue(rootKey, it) }
            var cur = existingRoot
            for (i in 2 until parts.lastIndex) {
                val next = cur.fields[parts[i]] as? MolangValue.Struct
                    ?: MolangValue.Struct(LinkedHashMap()).also { cur.fields[parts[i]] = it }
                cur = next
            }
            cur.fields[parts.last()] = value
        }
        ctx.assignValue(lower, value)
        guard.mutatedVars[lower] = value.format()
        return value
    }
}

private class UnaryNode(private val op: Char, private val inner: MolangNode) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val v = inner.evalRich(ctx, guard)
        return when (op) {
            '-' -> MolangValue.Num(-v.toDouble())
            '!' -> MolangValue.Num(if (!v.toBool()) 1.0 else 0.0)
            else -> v
        }
    }
}

private class BinaryNode(
    private val op: String,
    private val left: MolangNode,
    private val right: MolangNode
) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        when (op) {
            "&&" -> {
                val l = left.evalRich(ctx, guard)
                if (!l.toBool()) return MolangValue.Num(0.0)
                return MolangValue.Num(if (right.evalRich(ctx, guard).toBool()) 1.0 else 0.0)
            }
            "||" -> {
                val l = left.evalRich(ctx, guard)
                if (l.toBool()) return MolangValue.Num(1.0)
                return MolangValue.Num(if (right.evalRich(ctx, guard).toBool()) 1.0 else 0.0)
            }
            "??" -> {
                val l = left.evalRich(ctx, guard)
                return if (l is MolangValue.Unassigned) right.evalRich(ctx, guard) else l
            }
            "->" -> {
                // Resource expression arrow operator (evaluates LHS context, returns RHS or passes through)
                left.evalRich(ctx, guard)
                return right.evalRich(ctx, guard)
            }
        }
        val lv = left.evalRich(ctx, guard)
        val rv = right.evalRich(ctx, guard)
        if (lv is MolangValue.Str || rv is MolangValue.Str) {
            val ls = (lv as? MolangValue.Str)?.s ?: lv.format()
            val rs = (rv as? MolangValue.Str)?.s ?: rv.format()
            return when (op) {
                "==" -> MolangValue.Num(if (ls == rs) 1.0 else 0.0)
                "!=" -> MolangValue.Num(if (ls != rs) 1.0 else 0.0)
                "+" -> MolangValue.Str(ls + rs)
                else -> MolangValue.Num(0.0)
            }
        }
        val a = lv.toDouble()
        val b = rv.toDouble()
        return MolangValue.Num(
            when (op) {
                "+" -> a + b
                "-" -> a - b
                "*" -> a * b
                "/" -> if (abs(b) < 1e-9) 0.0 else a / b
                "<" -> if (a < b) 1.0 else 0.0
                "<=" -> if (a <= b) 1.0 else 0.0
                ">" -> if (a > b) 1.0 else 0.0
                ">=" -> if (a >= b) 1.0 else 0.0
                "==" -> if (abs(a - b) < 1e-6) 1.0 else 0.0
                "!=" -> if (abs(a - b) >= 1e-6) 1.0 else 0.0
                else -> 0.0
            }
        )
    }
}

private class TernaryNode(
    private val cond: MolangNode,
    private val onTrue: MolangNode,
    private val onFalse: MolangNode
) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        return if (cond.evalRich(ctx, guard).toBool()) onTrue.evalRich(ctx, guard) else onFalse.evalRich(ctx, guard)
    }
}

private class BlockNode(private val stmts: List<MolangNode>) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        var last: MolangValue = MolangValue.Num(0.0)
        for (stmt in stmts) {
            if (guard.returnValue != null || guard.breakHit || guard.continueHit) break
            last = stmt.evalRich(ctx, guard)
        }
        return guard.returnValue ?: last
    }
}

private class ReturnNode(private val inner: MolangNode) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val res = inner.evalRich(ctx, guard)
        guard.returnValue = res
        return res
    }
}

private class BreakNode : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        guard.breakHit = true
        return MolangValue.Num(0.0)
    }
}

private class ContinueNode : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        guard.continueHit = true
        return MolangValue.Num(0.0)
    }
}

private class LoopNode(private val countNode: MolangNode, private val body: MolangNode) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val count = countNode.evalRich(ctx, guard).toDouble().toInt().coerceIn(0, 1024)
        var last: MolangValue = MolangValue.Num(0.0)
        for (i in 0 until count) {
            if (guard.returnValue != null) break
            last = body.evalRich(ctx, guard)
            if (guard.breakHit) {
                guard.breakHit = false
                break
            }
            if (guard.continueHit) {
                guard.continueHit = false
            }
        }
        return guard.returnValue ?: last
    }
}

private class ForEachNode(
    private val itemVarName: String,
    private val arrayNode: MolangNode,
    private val body: MolangNode
) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val arr = arrayNode.evalRich(ctx, guard) as? MolangValue.Arr ?: return MolangValue.Num(0.0)
        var last: MolangValue = MolangValue.Num(0.0)
        for (item in arr.items) {
            if (guard.returnValue != null) break
            ctx.assignValue(itemVarName, item)
            guard.mutatedVars[itemVarName.lowercase()] = item.format()
            last = body.evalRich(ctx, guard)
            if (guard.breakHit) {
                guard.breakHit = false
                break
            }
            if (guard.continueHit) {
                guard.continueHit = false
            }
        }
        return guard.returnValue ?: last
    }
}

private class CallNode(
    private val fn: String,
    private val args: List<MolangNode>
) : MolangNode {
    override fun evalRich(ctx: MolangContext, guard: EvalGuard): MolangValue {
        guard.tick()
        val lower = fn.lowercase()
        if (lower == "q.any" || lower == "query.any") {
            if (args.isEmpty()) return MolangValue.Num(0.0)
            val target = args.first().evalRich(ctx, guard)
            val matched = args.drop(1).any { it.evalRich(ctx, guard).format() == target.format() }
            return MolangValue.Num(if (matched) 1.0 else 0.0)
        }
        if (lower == "q.all" || lower == "query.all") {
            if (args.isEmpty()) return MolangValue.Num(0.0)
            val target = args.first().evalRich(ctx, guard)
            val matched = args.drop(1).all { it.evalRich(ctx, guard).format() == target.format() }
            return MolangValue.Num(if (matched) 1.0 else 0.0)
        }
        if (lower == "q.in_range" || lower == "query.in_range") {
            val v = args.getOrNull(0)?.evalRich(ctx, guard)?.toDouble() ?: 0.0
            val lo = args.getOrNull(1)?.evalRich(ctx, guard)?.toDouble() ?: 0.0
            val hi = args.getOrNull(2)?.evalRich(ctx, guard)?.toDouble() ?: 0.0
            return MolangValue.Num(if (v >= min(lo, hi) && v <= max(lo, hi)) 1.0 else 0.0)
        }

        val vals = args.map { it.evalRich(ctx, guard).toDouble() }
        val a0 = vals.getOrElse(0) { 0.0 }
        val a1 = vals.getOrElse(1) { 0.0 }
        val a2 = vals.getOrElse(2) { 0.0 }
        val res = when (lower) {
            "math.sin" -> sin(Math.toRadians(a0))
            "math.cos" -> cos(Math.toRadians(a0))
            "math.tan" -> tan(Math.toRadians(a0))
            "math.asin" -> Math.toDegrees(asin(a0.coerceIn(-1.0, 1.0)))
            "math.acos" -> Math.toDegrees(acos(a0.coerceIn(-1.0, 1.0)))
            "math.atan" -> Math.toDegrees(atan(a0))
            "math.atan2" -> Math.toDegrees(atan2(a0, a1))
            "math.abs" -> abs(a0)
            "math.floor" -> floor(a0)
            "math.ceil" -> ceil(a0)
            "math.round" -> round(a0)
            "math.trunc" -> truncate(a0)
            "math.sqrt" -> if (a0 <= 0.0) 0.0 else sqrt(a0)
            "math.pow" -> a0.pow(a1)
            "math.exp" -> exp(a0.coerceIn(-50.0, 50.0))
            "math.ln" -> if (a0 <= 0.0) 0.0 else ln(a0)
            "math.min" -> min(a0, a1)
            "math.max" -> max(a0, a1)
            "math.clamp" -> a0.coerceIn(min(a1, a2), max(a1, a2))
            "math.lerp" -> a0 + (a1 - a0) * a2
            "math.lerprotate" -> {
                var diff = ((a1 - a0 + 180.0) % 360.0)
                if (diff < 0.0) diff += 360.0
                a0 + (diff - 180.0) * a2
            }
            "math.mod" -> if (abs(a1) < 1e-9) 0.0 else a0 % a1
            "math.hermite_blend" -> 3.0 * a0 * a0 - 2.0 * a0 * a0 * a0
            "math.sign" -> sign(a0)
            "math.copy_sign" -> abs(a0) * (if (a1 < 0.0) -1.0 else 1.0)
            "math.random" -> a0 + (a1 - a0) * Random.nextDouble()
            "math.random_integer" -> {
                val lo = min(a0, a1).toInt()
                val hi = max(a0, a1).toInt()
                if (hi <= lo) lo.toDouble() else Random.nextInt(lo, hi + 1).toDouble()
            }
            "math.die_roll" -> {
                val rolls = a0.toInt().coerceIn(0, 64)
                var sum = 0.0
                repeat(rolls) { sum += a1 + (a2 - a1) * Random.nextDouble() }
                sum
            }
            "math.die_roll_integer" -> {
                val rolls = a0.toInt().coerceIn(0, 64)
                val lo = min(a1, a2).toInt()
                val hi = max(a1, a2).toInt()
                var sum = 0
                repeat(rolls) { sum += if (hi <= lo) lo else Random.nextInt(lo, hi + 1) }
                sum.toDouble()
            }
            else -> ctx.lookup(lower).toDouble()
        }
        return MolangValue.Num(if (res.isNaN() || res.isInfinite()) 0.0 else res)
    }
}

object MolangEvaluator {

    private val cache = object : LinkedHashMap<String, MolangNode>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MolangNode>?): Boolean = size > 512
    }

    fun compile(expr: String): MolangNode {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return ConstNode(MolangValue.Num(0.0))
        trimmed.toFloatOrNull()?.let { return ConstNode(MolangValue.Num(it.toDouble())) }
        synchronized(cache) {
            cache[trimmed]?.let { return it }
        }
        val parsed = runCatching { Parser(trimmed).parse() }.getOrElse { ConstNode(MolangValue.Num(0.0)) }
        synchronized(cache) {
            cache[trimmed] = parsed
        }
        return parsed
    }

    fun evaluate(expr: String, ctx: MolangContext): Float = compile(expr).eval(ctx)

    fun evalFull(expr: String, ctx: MolangContext = MolangContext()): MolangEvalResult {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) {
            return MolangEvalResult(MolangValue.Num(0.0), "0.0", "number", 0f, 0, emptyMap())
        }
        return try {
            val ast = Parser(trimmed).parse()
            val guard = EvalGuard()
            val value = ast.evalRich(ctx, guard)
            MolangEvalResult(
                value = value,
                formattedValue = value.format(),
                typeLabel = value.typeLabel(),
                asFloat = value.toFloat(),
                stepsExecuted = guard.steps,
                mutatedVars = guard.mutatedVars
            )
        } catch (e: MolangSyntaxException) {
            MolangEvalResult(
                value = MolangValue.Num(0.0),
                formattedValue = "Error",
                typeLabel = "syntax_error",
                asFloat = 0f,
                stepsExecuted = 0,
                mutatedVars = emptyMap(),
                errorMessage = e.message ?: "Molang syntax error",
                errorPosition = e.pos
            )
        } catch (t: Throwable) {
            MolangEvalResult(
                value = MolangValue.Num(0.0),
                formattedValue = "Error",
                typeLabel = "error",
                asFloat = 0f,
                stepsExecuted = 0,
                mutatedVars = emptyMap(),
                errorMessage = t.message ?: "Evaluation error",
                errorPosition = 0
            )
        }
    }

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
                if (timeSec >= a.timeSec && timeSec < b.timeSec) {
                    val vA = FloatArray(3)
                    evalKeyframe(a, ctx, vA)
                    if (a.lerpMode.equals("step", ignoreCase = true) ||
                        b.lerpMode.equals("step", ignoreCase = true)
                    ) {
                        out3[0] = vA[0]; out3[1] = vA[1]; out3[2] = vA[2]
                        return true
                    }
                    val span = (b.timeSec - a.timeSec).coerceAtLeast(0.0001f)
                    val t = ((timeSec - a.timeSec) / span).coerceIn(0f, 1f)
                    val vB = FloatArray(3)
                    if (b.hasPre) evalKeyframePre(b, ctx, vB) else evalKeyframe(b, ctx, vB)
                    when {
                        a.lerpMode.equals("catmullrom", true) && molangFrames.size >= 3 -> {
                            val prev = molangFrames[(i - 1).coerceAtLeast(0)]
                            val next = molangFrames[(i + 2).coerceAtMost(molangFrames.lastIndex)]
                            val vP = FloatArray(3); evalKeyframe(prev, ctx, vP)
                            val vN = FloatArray(3); evalKeyframe(next, ctx, vN)
                            for (k in 0..2) {
                                out3[k] = catmullRom(vP[k], vA[k], vB[k], vN[k], t)
                            }
                        }
                        a.lerpMode.equals("bezier", true) -> {
                            val hermiteT = t * t * (3f - 2f * t)
                            for (k in 0..2) {
                                out3[k] = vA[k] + (vB[k] - vA[k]) * hermiteT
                            }
                        }
                        else -> {
                            for (k in 0..2) {
                                out3[k] = vA[k] + (vB[k] - vA[k]) * t
                            }
                        }
                    }
                    return true
                }
            }
            evalKeyframe(molangFrames.last(), ctx, out3)
            return true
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

    private fun evalKeyframePre(kf: MolangKeyframe, ctx: MolangContext, out3: FloatArray) {
        out3[0] = kf.preXExpr?.let { evaluate(it, ctx) } ?: kf.preConstX
        out3[1] = kf.preYExpr?.let { evaluate(it, ctx) } ?: kf.preConstY
        out3[2] = kf.preZExpr?.let { evaluate(it, ctx) } ?: kf.preConstZ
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
            val root = parseSequence(stopChar = null)
            skipWs()
            if (pos < src.length) {
                throw MolangSyntaxException(pos, "Unexpected character '${src[pos]}' at position $pos")
            }
            return root
        }

        private fun parseSequence(stopChar: Char?): MolangNode {
            val stmts = mutableListOf<MolangNode>()
            while (true) {
                skipWs()
                if (pos >= src.length) break
                if (stopChar != null && src[pos] == stopChar) break
                if (src[pos] == ';') {
                    pos++
                    continue
                }
                stmts += parseStatement()
                skipWs()
                if (pos < src.length && src[pos] == ';') {
                    pos++
                } else {
                    break
                }
            }
            return when (stmts.size) {
                0 -> ConstNode(MolangValue.Num(0.0))
                1 -> stmts.first()
                else -> BlockNode(stmts)
            }
        }

        private fun parseStatement(): MolangNode {
            skipWs()
            if (matchKeyword("return")) {
                return ReturnNode(parseAssignment())
            }
            if (matchKeyword("break")) {
                return BreakNode()
            }
            if (matchKeyword("continue")) {
                return ContinueNode()
            }
            return parseAssignment()
        }

        private fun parseAssignment(): MolangNode {
            skipWs()
            val saved = pos
            if (pos < src.length && (src[pos].isLetter() || src[pos] == '_')) {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_' || src[pos] == '.')) pos++
                val ident = src.substring(start, pos)
                skipWs()
                if (pos < src.length && src[pos] == '=' && (pos + 1 >= src.length || src[pos + 1] != '=')) {
                    pos++
                    return AssignNode(ident, parseAssignment())
                }
                pos = saved
            }
            return parseArrow()
        }

        private fun parseArrow(): MolangNode {
            var n = parseTernary()
            while (true) {
                skipWs()
                if (src.startsWith("->", pos)) {
                    pos += 2
                    n = BinaryNode("->", n, parseTernary())
                } else break
            }
            return n
        }

        private fun parseTernary(): MolangNode {
            val cond = parseNullCoalesce()
            skipWs()
            if (src.startsWith("?:", pos)) {
                pos += 2
                val fallback = parseTernary()
                return BinaryNode("??", cond, fallback)
            }
            if (pos < src.length && src[pos] == '?' && !src.startsWith("??", pos)) {
                pos++
                val t = parseTernary()
                skipWs()
                if (pos < src.length && src[pos] == ':') {
                    pos++
                    return TernaryNode(cond, t, parseTernary())
                }
                return TernaryNode(cond, t, ConstNode(MolangValue.Num(0.0)))
            }
            return cond
        }

        private fun parseNullCoalesce(): MolangNode {
            var n = parseOr()
            while (true) {
                skipWs()
                if (src.startsWith("??", pos)) {
                    pos += 2
                    n = BinaryNode("??", n, parseOr())
                } else break
            }
            return n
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
                    pos < src.length && src[pos] == '-' && !src.startsWith("->", pos) -> { pos++; n = BinaryNode("-", n, parseMul()) }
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
            return parsePostfix()
        }

        private fun parsePostfix(): MolangNode {
            var n = parsePrimary()
            while (true) {
                skipWs()
                if (pos < src.length && src[pos] == '[') {
                    pos++
                    val idx = parseAssignment()
                    skipWs()
                    if (pos >= src.length || src[pos] != ']') {
                        throw MolangSyntaxException(pos, "Missing closing ']'")
                    }
                    pos++
                    n = IndexNode(n, idx)
                } else if (pos < src.length && src[pos] == '.') {
                    pos++
                    val start = pos
                    while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                    val field = src.substring(start, pos)
                    if (field.isEmpty()) throw MolangSyntaxException(pos, "Expected field name after '.'")
                    n = MemberAccessNode(n, field)
                } else break
            }
            return n
        }

        private fun parsePrimary(): MolangNode {
            skipWs()
            if (pos >= src.length) throw MolangSyntaxException(pos, "Unexpected end of expression")
            val ch = src[pos]

            // Parentheses
            if (ch == '(') {
                pos++
                val inner = parseSequence(')')
                skipWs()
                if (pos >= src.length || src[pos] != ')') {
                    throw MolangSyntaxException(pos, "Missing closing ')'")
                }
                pos++
                return inner
            }

            // Brace block { ... }
            if (ch == '{') {
                pos++
                val block = parseSequence('}')
                skipWs()
                if (pos >= src.length || src[pos] != '}') {
                    throw MolangSyntaxException(pos, "Missing closing '}'")
                }
                pos++
                return block
            }

            // Array literal [a, b, c]
            if (ch == '[') {
                pos++
                val items = mutableListOf<MolangNode>()
                skipWs()
                if (pos < src.length && src[pos] != ']') {
                    while (true) {
                        items += parseAssignment()
                        skipWs()
                        if (pos < src.length && src[pos] == ',') pos++ else break
                    }
                }
                if (pos >= src.length || src[pos] != ']') {
                    throw MolangSyntaxException(pos, "Missing closing ']'")
                }
                pos++
                return ArrayLiteralNode(items)
            }

            // Single-quoted string literal 'minecraft:pig'
            if (ch == '\'') {
                pos++
                val sb = StringBuilder()
                while (pos < src.length && src[pos] != '\'') {
                    if (src[pos] == '\\' && pos + 1 < src.length) {
                        pos++
                    }
                    sb.append(src[pos++])
                }
                if (pos >= src.length || src[pos] != '\'') {
                    throw MolangSyntaxException(pos, "Unterminated string literal")
                }
                pos++
                return ConstNode(MolangValue.Str(sb.toString()))
            }

            // Numbers
            if (ch.isDigit() || ch == '.') {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E')) {
                    pos++
                }
                val num = src.substring(start, pos).toDoubleOrNull()
                    ?: throw MolangSyntaxException(start, "Invalid number '${src.substring(start, pos)}'")
                return ConstNode(MolangValue.Num(num))
            }

            // Identifiers, Calls, loop(...), for_each(...)
            if (ch.isLetter() || ch == '_') {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_' || src[pos] == '.')) {
                    pos++
                }
                val ident = src.substring(start, pos)
                skipWs()
                if (pos < src.length && src[pos] == '(') {
                    pos++
                    val args = mutableListOf<MolangNode>()
                    skipWs()
                    if (pos < src.length && src[pos] != ')') {
                        while (true) {
                            args += parseSequenceOrArg()
                            skipWs()
                            if (pos < src.length && src[pos] == ',') pos++ else break
                        }
                    }
                    if (pos >= src.length || src[pos] != ')') {
                        throw MolangSyntaxException(pos, "Missing closing ')' in call to $ident")
                    }
                    pos++
                    if (ident.equals("loop", ignoreCase = true) && args.size >= 2) {
                        return LoopNode(args[0], args[1])
                    }
                    if (ident.equals("for_each", ignoreCase = true) && args.size >= 3) {
                        val varNode = args[0] as? VarNode
                            ?: throw MolangSyntaxException(start, "for_each first argument must be a variable (e.g. v.item)")
                        val rawVar = (args[0] as VarNode)
                        return ForEachNode(identFromForEach(start), args[1], args[2]).also { _ ->
                            val unused = rawVar
                        }
                    }
                    return CallNode(ident, args)
                }
                return VarNode(ident)
            }
            throw MolangSyntaxException(pos, "Unexpected token '$ch' at position $pos")
        }

        private fun parseSequenceOrArg(): MolangNode {
            val stmts = mutableListOf<MolangNode>()
            while (true) {
                skipWs()
                if (pos >= src.length || src[pos] == ',' || src[pos] == ')') break
                stmts += parseStatement()
                skipWs()
                if (pos < src.length && src[pos] == ';') pos++ else break
            }
            return when (stmts.size) {
                0 -> ConstNode(MolangValue.Num(0.0))
                1 -> stmts.first()
                else -> BlockNode(stmts)
            }
        }

        private fun identFromForEach(forEachStart: Int): String {
            // Re-scan first identifier argument cleanly inside for_each(v.x, ...)
            val openParen = src.indexOf('(', forEachStart)
            if (openParen < 0) return "v.item"
            var p = openParen + 1
            while (p < src.length && src[p].isWhitespace()) p++
            val s = p
            while (p < src.length && (src[p].isLetterOrDigit() || src[p] == '_' || src[p] == '.')) p++
            return src.substring(s, p).ifBlank { "v.item" }
        }

        private fun matchKeyword(kw: String): Boolean {
            if (!src.startsWith(kw, pos)) return false
            val end = pos + kw.length
            if (end < src.length && (src[end].isLetterOrDigit() || src[end] == '_' || src[end] == '.')) return false
            pos = end
            return true
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
