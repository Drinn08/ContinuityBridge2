package com.ecosystem.continuity.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Обчислює прості вирази на кшталт 12*(3+4)/2; повертає null, якщо це не арифметика. */
internal fun calc(src: String): Double? {
    val s = src.replace(" ", "").replace(',', '.').replace('×', '*').replace('÷', '/')
    if (s.isEmpty() || s.none { it in "+-*/^" } || !s.all { it.isDigit() || it in "+-*/^().%" }) return null
    var i = 0
    fun peek() = if (i < s.length) s[i] else '\u0000'
    fun num(): Double {
        val st = i
        while (peek().isDigit() || peek() == '.') i++
        if (st == i) throw IllegalArgumentException()
        var v = s.substring(st, i).toDouble()
        if (peek() == '%') { i++; v /= 100 }
        return v
    }
    lateinit var expr: () -> Double
    fun atom(): Double = when (peek()) {
        '(' -> { i++; val v = expr(); if (peek() != ')') throw IllegalArgumentException(); i++; v }
        '-' -> { i++; -atom() }
        '+' -> { i++; atom() }
        else -> num()
    }
    fun pow(): Double { var v = atom(); while (peek() == '^') { i++; v = Math.pow(v, atom()) }; return v }
    fun term(): Double { var v = pow(); while (peek() == '*' || peek() == '/') { val o = s[i++]; val r = pow(); v = if (o == '*') v * r else v / r }; return v }
    expr = { var v = term(); while (peek() == '+' || peek() == '-') { val o = s[i++]; val r = term(); v = if (o == '+') v + r else v - r }; v }
    return runCatching { val v = expr(); if (i == s.length && v.isFinite()) v else null }.getOrNull()
}

internal fun fmtNum(v: Double) = if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else "%.8f".format(v).trimEnd('0').trimEnd('.')

/** Рядки швидких дій під результатами пошуку: калькулятор і пошук в інтернеті. */
@Composable
internal fun QuickActions(query: String, context: Context, onDone: () -> Unit) {
    val q = query.trim()
    if (q.isEmpty()) return
    val result = calc(q)
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        if (result != null) Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).pointerInput(result) {
                detectTapGestures(onTap = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("calc", fmtNum(result)))
                    onDone()
                })
            }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("= ${fmtNum(result)}", fontSize = 20.sp, color = MaterialTheme.colorScheme.primary)
            Text("торкнись, щоб скопіювати", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).pointerInput(q) {
                detectTapGestures(onTap = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    onDone()
                })
            }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("⌕", fontSize = 20.sp)
            Text("Шукати «$q» в інтернеті", fontSize = 15.sp)
        }
    }
}
