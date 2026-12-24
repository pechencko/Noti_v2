package com.pechencko.notistar

import android.content.Context
import android.graphics.drawable.Drawable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

fun fmtTime(t: Long): String = timeFmt.format(Date(t))

fun NotiItem.iconDrawable(ctx: Context): Drawable? {
    val d = (try {
        smallIcon?.loadDrawable(ctx)
    } catch (e: Exception) {
        null
    }) ?: return null
    val c = if (color != 0) color else 0xFFDDE1EA.toInt()
    d.mutate().setTint(c)
    return d
}
