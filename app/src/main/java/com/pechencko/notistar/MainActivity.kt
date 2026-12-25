package com.pechencko.notistar

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        col.addView(TextView(this).apply {
            text = "NotiStar iOS"
            textSize = 26f
            setTextColor(Color.WHITE)
        })

        status = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFC8D2F5.toInt())
            setPadding(0, dp(12), 0, dp(8))
        }
        col.addView(status)

        fun btn(label: String, onClick: () -> Unit) {
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { onClick() }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(10)
            col.addView(b, lp)
        }

        btn("1. Доступ к уведомлениям") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btn("2. Включить службу «NotiStar iOS» (специальные возможности)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btn("3. Разрешить уведомления приложения") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        btn("Пункты 1–2 серые? Сведения о приложении → ⋮ → «Разрешить ограниченные настройки»") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }

        val sw = Switch(this).apply {
            text = "Показывать капсулу на экране блокировки"
            setTextColor(Color.WHITE)
            isChecked = Prefs.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Prefs.setEnabled(this@MainActivity, v) }
            setPadding(0, dp(16), 0, dp(6))
        }
        col.addView(sw)

        btn("Отправить тестовые уведомления") { sendTest() }

        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFF0F1115.toInt())
            addView(col)
        })
    }

    override fun onResume() {
        super.onResume()
        val nm = getSystemService(NotificationManager::class.java)
        val listener = nm.isNotificationListenerAccessGranted(ComponentName(this, NotiListener::class.java))
        val a11y = (Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .contains("$packageName/")
        val post = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        status.text = mark(listener) + " Доступ к уведомлениям\n" +
            mark(a11y) + " Служба специальных возможностей\n" +
            mark(post) + " Уведомления приложения" +
            "\n\n" + Diag.cap + "\n" + Diag.shot + "\n" + Diag.pos
    }

    private fun mark(ok: Boolean) = if (ok) "✅" else "❌"

    private fun sendTest() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("test", "Тест", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val samples = listOf(
            "Полина" to "Это да, но в данном случае особого резонанса не случилось, так что скорее всего все закончится на выговоре",
            "ДР?!: vess Амням" to "Чуть не придавило жимом ногами",
            "Yellow Arrow" to "Ты кстати как? Сдал?"
        )
        samples.forEachIndexed { i, (t, b) ->
            val n = Notification.Builder(this, "test")
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFF2AABEE.toInt())
                .setContentTitle(t)
                .setContentText(b)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(100 + i, n)
        }

        val bmp = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 600f, 900f, 0xFF5B6BC8.toInt(), 0xFF1B1F3A.toInt(), Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, 600f, 900f, paint)
        val pic = Notification.Builder(this, "test")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Снимок экрана сохранен")
            .setContentText("Коснитесь здесь для просмотра снимка экрана.")
            .setStyle(Notification.BigPictureStyle().bigPicture(bmp))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        nm.notify(200, pic)
    }
}
