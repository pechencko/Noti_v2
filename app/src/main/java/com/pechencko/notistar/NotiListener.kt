package com.pechencko.notistar

import android.app.Notification
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NotiListener : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: NotiListener? = null

        /** Приложения, чьи уведомления не показываем (часть имени пакета, без регистра). */
        private val BLOCKED_PKG_PARTS = listOf("livebridge", "live.bridge")

        private val SKIP_CATEGORIES = setOf(
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_NAVIGATION
        )
    }

    override fun onListenerConnected() {
        instance = this
        syncAll()
    }

    override fun onListenerDisconnected() {
        instance = null
        try {
            requestRebind(ComponentName(this, NotiListener::class.java))
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun syncAll() {
        val list = try {
            activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        NotiStore.replaceAll(list.mapNotNull { build(it) })
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val item = build(sbn)
        if (item != null) NotiStore.put(item) else NotiStore.remove(sbn.key)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        NotiStore.remove(sbn.key)
    }

    fun dismiss(keys: Collection<String>) {
        NotiStore.removeAll(keys)
        try {
            cancelNotifications(keys.toTypedArray())
        } catch (e: Exception) {
        }
    }

    fun dismissAll() {
        NotiStore.removeClearable()
        try {
            cancelAllNotifications()
        } catch (e: Exception) {
        }
    }

    private fun build(sbn: StatusBarNotification): NotiItem? {
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        // Постоянные уведомления (VPN, плеер, скорость сети, LiveBridge) постоянно обновляются:
        // из-за них капсула моргала. Не показываем их вообще.
        if (sbn.isOngoing || !sbn.isClearable) return null
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return null
        if (n.category in SKIP_CATEGORIES) return null
        val low = sbn.packageName.lowercase()
        if (BLOCKED_PKG_PARTS.any { low.contains(it) }) return null
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null

        val pm = packageManager
        val app = try {
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }

        @Suppress("DEPRECATION")
        val pic = ex.get(Notification.EXTRA_PICTURE) as? Bitmap

        @Suppress("DEPRECATION")
        val picIcon = ex.get(Notification.EXTRA_PICTURE_ICON) as? Icon

        return NotiItem(
            key = sbn.key,
            pkg = sbn.packageName,
            appName = app,
            title = title,
            text = text,
            time = sbn.postTime,
            smallIcon = n.smallIcon,
            color = n.color,
            picture = pic,
            pictureIcon = picIcon,
            contentIntent = n.contentIntent,
            clearable = sbn.isClearable,
            autoCancel = n.flags and Notification.FLAG_AUTO_CANCEL != 0
        )
    }
}
