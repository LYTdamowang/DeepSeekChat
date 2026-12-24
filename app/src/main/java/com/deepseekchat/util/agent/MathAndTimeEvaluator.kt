package com.deepseekchat.util.agent

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure-JVM deterministic math & calendar evaluator (minSdk 26 safe, no java.time required).
 */
object MathAndTimeEvaluator {

    fun evaluateExpression(raw: String): Result<String> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "表达式不能为空" }
        val normalized = trimmed
            .replace("×", "*")
            .replace("÷", "/")
            .replace("（", "(")
            .replace("）", ")")
            .replace("−", "-")
            .replace("，", ",")
        val parser = ExprParser(normalized)
        val value = parser.parseExpression()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "无法识别表达式剩余部分：${normalized.substring(parser.pos)}" }
        require(value.isFinite()) { "计算结果溢出或除以零" }
        formatNumber(value)
    }

    fun evaluateTimeOp(op: String, arg1: String = "", arg2: String = ""): Result<String> = runCatching {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        when (op.lowercase().trim()) {
            "now", "today" -> {
                val nowFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss EEEE", Locale.getDefault())
                "当前时间：${nowFormat.format(Calendar.getInstance().time)}"
            }
            "days_between" -> {
                val d1 = sdf.parse(arg1.trim()) ?: error("无效开始日期：$arg1（请用 yyyy-MM-dd）")
                val d2 = sdf.parse(arg2.trim()) ?: error("无效结束日期：$arg2（请用 yyyy-MM-dd）")
                val diffMs = d2.time - d1.time
                val days = (diffMs.toDouble() / (24L * 60L * 60L * 1000L)).roundToLong()
                "$arg1 到 $arg2 相差 $days 天"
            }
            "add_days" -> {
                val baseDate = if (arg1.isBlank() || arg1.equals("today", true)) {
                    Calendar.getInstance()
                } else {
                    val parsed = sdf.parse(arg1.trim()) ?: error("无效日期：$arg1（请用 yyyy-MM-dd）")
                    Calendar.getInstance().apply { time = parsed }
                }
                val offset = arg2.trim().toIntOrNull() ?: error("无效天数偏移：$arg2")
                baseDate.add(Calendar.DAY_OF_YEAR, offset)
                val outFmt = SimpleDateFormat("yyyy-MM-dd EEEE", Locale.getDefault())
                "${if (arg1.isBlank()) "今天" else arg1} 偏移 $offset 天为：${outFmt.format(baseDate.time)}"
            }
            else -> error("不支持的时间操作：$op（支持 now / days_between / add_days）")
        }
    }

    private fun formatNumber(value: Double): String {
        val rounded = value.roundToLong()
        return if (abs(value - rounded.toDouble()) < 1e-10 && abs(value) < 1e15) {
            rounded.toString()
        } else {
            String.format(Locale.US, "%.10f", value).trimEnd('0').trimEnd('.')
        }
    }

    private class ExprParser(private val s: String) {
        var pos: Int = 0

        fun isAtEnd(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun match(ch: Char): Boolean {
            skipWhitespace()
            if (pos < s.length && s[pos] == ch) {
                pos++
                return true
            }
            return false
        }

        fun parseExpression(): Double {
            var left = parseTerm()
            while (true) {
                left = when {
                    match('+') -> left + parseTerm()
                    match('-') -> left - parseTerm()
                    else -> return left
                }
            }
        }

        private fun parseTerm(): Double {
            var left = parsePower()
            while (true) {
                left = when {
                    match('*') -> left * parsePower()
                    match('/') -> {
                        val right = parsePower()
                        if (abs(right) < 1e-15) throw ArithmeticException("不能除以 0")
                        left / right
                    }
                    match('%') -> {
                        val right = parsePower()
                        if (abs(right) < 1e-15) throw ArithmeticException("不能对 0 取模")
                        left % right
                    }
                    else -> return left
                }
            }
        }

        private fun parsePower(): Double {
            var base = parseUnary()
            if (match('^')) {
                val exp = parsePower()
                base = base.pow(exp)
            }
            return base
        }

        private fun parseUnary(): Double {
            return when {
                match('+') -> parseUnary()
                match('-') -> -parseUnary()
                else -> parsePostfix()
            }
        }

        private fun parsePostfix(): Double {
            var value = parsePrimary()
            while (true) {
                skipWhitespace()
                if (pos < s.length && s[pos] == '%') {
                    // Only treat '%' as percentage suffix when not followed by a number/identifier/paren
                    val nextIdx = pos + 1
                    var peek = nextIdx
                    while (peek < s.length && s[peek].isWhitespace()) peek++
                    val looksLikeModulo = peek < s.length && (s[peek].isDigit() || s[peek] == '(' || s[peek].isLetter())
                    if (!looksLikeModulo) {
                        pos++
                        value /= 100.0
                        continue
                    }
                }
                break
            }
            return value
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            require(pos < s.length) { "表达式不完整" }
            if (match('(')) {
                val inner = parseExpression()
                require(match(')')) { "缺少右括号 ')'" }
                return inner
            }
            val start = pos
            if (s[pos].isDigit() || s[pos] == '.') {
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                return s.substring(start, pos).toDoubleOrNull()
                    ?: error("无效数字：${s.substring(start, pos)}")
            }
            if (s[pos].isLetter() || s[pos] == '_') {
                while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
                val name = s.substring(start, pos).lowercase(Locale.ROOT)
                return when (name) {
                    "pi" -> Math.PI
                    "e" -> Math.E
                    else -> {
                        require(match('(')) { "函数 $name 缺少左括号 '('" }
                        val arg = parseExpression()
                        require(match(')')) { "函数 $name 缺少右括号 ')'" }
                        when (name) {
                            "sqrt" -> {
                                require(arg >= 0.0) { "负数不能开平方根" }
                                sqrt(arg)
                            }
                            "abs" -> abs(arg)
                            "round" -> arg.roundToLong().toDouble()
                            "floor" -> floor(arg)
                            "ceil" -> ceil(arg)
                            "sin" -> sin(arg)
                            "cos" -> cos(arg)
                            "tan" -> tan(arg)
                            "ln" -> {
                                require(arg > 0.0) { "ln 参数必须大于 0" }
                                ln(arg)
                            }
                            "log", "log10" -> {
                                require(arg > 0.0) { "log10 参数必须大于 0" }
                                log10(arg)
                            }
                            else -> error("不支持的函数：$name")
                        }
                    }
                }
            }
            error("无法识别符号：'${s[pos]}'")
        }
    }
}
