package com.pechencko.notistar

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle

/** Невидимая «прокладка»: просит разблокировать телефон и открывает приложение уведомления. */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)

        val item = intent.getStringExtra("key")?.let { NotiStore.get(it) }
        val km = getSystemService(KeyguardManager::class.java)

        val go = {
            try {
                item?.contentIntent?.send()
            } catch (e: Exception) {
            }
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
}
