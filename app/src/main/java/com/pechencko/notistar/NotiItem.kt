package com.pechencko.notistar

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.drawable.Icon

data class NotiItem(
    val key: String,
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val time: Long,
    val smallIcon: Icon?,
    val color: Int,
    val picture: Bitmap?,
    val pictureIcon: Icon?,
    val contentIntent: PendingIntent?,
    val clearable: Boolean,
    val autoCancel: Boolean
)
