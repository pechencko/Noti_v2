package com.pechencko.notistar

import android.app.Activity
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle

/** Невидимая «прокладка»: просит разблокировать телефон и открывает приложение уведомления. */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)

        val item = intent.getStringExtra("key")?.let { NotiStore.get(it) }
        val pkg = item?.pkg ?: intent.getStringExtra("pkg")
        val km = getSystemService(KeyguardManager::class.java)

        val go = {
            openTarget(item, pkg)
            if (item != null && item.autoCancel && item.clearable) {
                NotiListener.instance?.dismiss(listOf(item.key))
            }
            finish()
        }

        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    go()
                }

                override fun onDismissCancelled() {
                    finish()
                }

                override fun onDismissError() {
                    finish()
                }
            })
        } else {
            go()
        }
    }

    private fun openTarget(item: NotiItem?, pkg: String?) {
        var started = false
        val pi = item?.contentIntent
        if (pi != null) {
            try {
                // Android 14+: без этого флага система молча блокирует запуск чужого приложения
                val opts = ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= 34) {
                    opts.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                }
                pi.send(this, 0, null, null, null, null, opts.toBundle())
                started = true
            } catch (e: Exception) {
            }
        }
        if (!started && pkg != null) {
            // запасной вариант: просто открыть приложение
            val li = packageManager.getLaunchIntentForPackage(pkg)
            if (li != null) {
                try {
                    startActivity(li)
                } catch (e: Exception) {
                }
            }
        }
    }

    override fun onDestroy() {
        OverlayService.instance?.resumeAfterUnlockFlow()
        super.onDestroy()
    }
}
