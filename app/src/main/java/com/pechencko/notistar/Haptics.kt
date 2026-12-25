package com.pechencko.notistar

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager

/** Лёгкий виброотклик. Использует «уведомительный» тип вибрации: он разрешён и из фона. */
class Haptics(ctx: Context) {
    private val vib = ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private var last = 0L

    fun tick() = play(VibrationEffect.EFFECT_TICK)
    fun click() = play(VibrationEffect.EFFECT_CLICK)
    fun heavy() = play(VibrationEffect.EFFECT_HEAVY_CLICK)

    private fun play(effectId: Int) {
        val now = SystemClock.uptimeMillis()
        if (now - last < 35) return
        last = now
        try {
            @Suppress("DEPRECATION")
            vib?.vibrate(VibrationEffect.createPredefined(effectId), attrs)
        } catch (e: Exception) {
        }
    }
}
