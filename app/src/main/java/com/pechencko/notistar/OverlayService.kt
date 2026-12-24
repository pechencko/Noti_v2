package com.pechencko.notistar

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Служба специальных возможностей нужна только как «разрешение рисовать окна поверх
 * настоящего экрана блокировки». Содержимое экрана она не читает.
 */
class OverlayService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: OverlayService? = null
    }

    private var controller: OverlayController? = null

    override fun onServiceConnected() {
        instance = this
        controller?.stop()
        controller = OverlayController(this).also { it.start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            controller?.onForegroundWindow(event.packageName?.toString())
        }
    }

    override fun onInterrupt() {}

    fun resumeAfterUnlockFlow() {
        controller?.resumeAfterUnlockFlow()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        controller?.stop()
        controller = null
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        controller?.stop()
        controller = null
        instance = null
        super.onDestroy()
    }
}
