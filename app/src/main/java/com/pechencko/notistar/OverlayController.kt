package com.pechencko.notistar

import android.accessibilityservice.AccessibilityService
import android.app.WallpaperManager
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Рисует поверх НАСТОЯЩЕГО экрана блокировки:
 *  1) капсулу с последним уведомлением на месте стрелки «вверх»;
 *  2) по тапу или протяжке вверх — панель центра уведомлений с блюром фона.
 * Окна создаются один раз и не пересоздаются при каждом уведомлении.
 */
class OverlayController(private val svc: AccessibilityService) {

    companion object {
        /** Расстояние от НИЖНЕГО КРАЯ ЭКРАНА до нижней границы капсулы (dp). Меньше число = ниже. */
        private const val CAPSULE_FROM_BOTTOM_DP = 21

        /** Ширина капсулы в долях ширины экрана. */
        private const val CAPSULE_WIDTH_FRACTION = 0.56f

        /** Поверх этих приложений (камера, звонок, будильник) капсулу прячем. */
        private val HIDE_PKGS = listOf(
            "com.sec.android.app.camera",
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.google.android.dialer",
            "com.samsung.android.dialer",
            "com.sec.android.app.clockpackage"
        )

        private val OPEN_EASE = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        private val CLOSE_EASE = PathInterpolator(0.65f, 0f, 0.35f, 1f)
    }

    private val wm: WindowManager = svc.getSystemService(WindowManager::class.java)
    private val ctx: Context = ContextThemeWrapper(svc, android.R.style.Theme_Material)
    private val main = Handler(Looper.getMainLooper())
    private val km: KeyguardManager = svc.getSystemService(KeyguardManager::class.java)
    private val pm: PowerManager = svc.getSystemService(PowerManager::class.java)
    private val slop = ViewConfiguration.get(svc).scaledTouchSlop

    private var screenOn = true
    private var fgOk = true
    private var suppressed = false

    // --- капсула
    private var capsuleRoot: View? = null
    private var lastCapSig: String? = null
    private var lastTopKey: String? = null
    private var emptyPending = false
    private val emptyRunnable = Runnable {
        emptyPending = false
        if (NotiStore.snapshot().isEmpty() && panelRoot == null) detachCapsule()
    }
    private var cDownY = 0f
    private var cDragging = false

    // --- панель
    private var panelRoot: PanelRoot? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var sheet: View? = null
    private var scrim: View? = null
    private var list: RecyclerView? = null
    private var chips: List<View> = emptyList()
    private var adapter: NotiAdapter? = null
    private val expanded = mutableSetOf<String>()
    private var lastBlur = 0

    private var capsuleLp: WindowManager.LayoutParams? = null
    private var calibrations = 0
    private var attachRetries = 0

    // фон панели: размытый снимок экрана блокировки
    private var blurBitmap: Bitmap? = null
    private var blurBg: ImageView? = null
    private var capturing = false
    private var screenshotFailed = false
    private var captureEpoch = 0
    private var blurAt = 0L
    private var shotTries = 0
    private val haptics = Haptics(svc)
    private val bgExecutor = Executors.newSingleThreadExecutor()

    var progress = 0f
        private set

    private var animator: ValueAnimator? = null
    private var vt: VelocityTracker? = null
    private var dragStartProgress = 0f
    private var dragOriginY = 0f

    private val storeListener: () -> Unit = { scheduleEvaluate() }
    private val evalRunnable = Runnable { evaluate() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    suppressed = false
                    fgOk = true
                    screenshotFailed = false
                    main.removeCallbacks(evalRunnable)
                    main.post(evalRunnable)
                    startPoll()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    evaluate()
                }
                Intent.ACTION_USER_PRESENT -> {
                    hardDetach()
                }
            }
        }
    }

    // ------------------------------------------------------------------ жизненный цикл

    fun start() {
        screenOn = pm.isInteractive
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        svc.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        NotiStore.addListener(storeListener)
        scheduleEvaluate()
        if (screenOn) startPoll()
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        try {
            svc.unregisterReceiver(receiver)
        } catch (e: Exception) {
        }
        NotiStore.removeListener(storeListener)
        hardDetach()
        bgExecutor.shutdown()
    }

    fun onForegroundWindow(pkg: String?) {
        if (pkg != null && pkg != svc.packageName) {
            fgOk = HIDE_PKGS.none { pkg.startsWith(it) }
        }
        scheduleEvaluate()
    }

    private fun scheduleEvaluate() {
        if (!main.hasCallbacks(evalRunnable)) main.postDelayed(evalRunnable, 90)
    }

    private fun evaluate() {
        val items = NotiStore.snapshot()
        val base = baseOk()
        if (!base) {
            hardDetach()
            return
        }
        if (items.isEmpty()) {
            if (panelRoot != null && progress > 0f) {
                if (animator?.isRunning != true) animateTo(0f) { evaluate() }
            } else if (capsuleRoot != null && !emptyPending) {
                emptyPending = true
                main.postDelayed(emptyRunnable, 800)
            }
            return
        }
        if (emptyPending) {
            main.removeCallbacks(emptyRunnable)
            emptyPending = false
        }
        attachCapsule()
        updateCapsule(items)
        if (panelRoot != null) refreshPanel(items)
    }

    private fun hardDetach() {
        animator?.cancel()
        detachPanel()
        detachCapsule()
        captureEpoch++
        capturing = false
        blurBitmap = null
    }

    /** Экран включён, телефон заблокирован, поверх экрана блокировки нет камеры/звонка. */
    private fun baseOk(): Boolean =
        Prefs.enabled(svc) && screenOn && !suppressed && fgOk && km.isKeyguardLocked

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!screenOn) return
            if (!baseOk()) {
                // телефон уже разблокирован — гарантированно убираем капсулу
                if (capsuleRoot != null || panelRoot != null) hardDetach()
            } else if (capsuleRoot == null && NotiStore.snapshot().isNotEmpty()) {
                evaluate()
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun startPoll() {
        main.removeCallbacks(pollRunnable)
        main.postDelayed(pollRunnable, 1000)
    }

    /** Вызывается, когда невидимая «прокладка» разблокировки закрылась. */
    fun resumeAfterUnlockFlow() {
        suppressed = false
        scheduleEvaluate()
    }

    // ------------------------------------------------------------------ геометрия

    private fun screenW(): Int = wm.maximumWindowMetrics.bounds.width()
    private fun screenH(): Int = wm.maximumWindowMetrics.bounds.height()

    fun headerBottom(): Int {
        val top = wm.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top
        return maxOf(top, ctx.dp(24)) + ctx.dp(64)
    }

    // ------------------------------------------------------------------ капсула

    private fun attachCapsule() {
        if (capsuleRoot != null) return
        val v = LayoutInflater.from(ctx).inflate(R.layout.overlay_capsule, null)
        v.setOnTouchListener { _, ev -> capsuleTouch(ev) }

        val lp = WindowManager.LayoutParams(
            (screenW() * CAPSULE_WIDTH_FRACTION).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.y = 0
        lp.title = "NotiStarCapsule"

        v.alpha = 0f
        try {
            wm.addView(v, lp)
        } catch (e: Exception) {
            // окно не добавилось (система ещё не готова) — пробуем ещё раз
            if (attachRetries < 6) {
                attachRetries++
                main.postDelayed(evalRunnable, 400)
            }
            return
        }
        attachRetries = 0
        capsuleRoot = v
        capsuleLp = lp
        calibrations = 0
        lastCapSig = null
        lastTopKey = null

        // Точная посадка: после раскладки смотрим, где капсула реально, и сдвигаем к нужной высоте.
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> calibrateCapsule(v) }

        // Появление только прозрачностью: сдвиг окна обрезал капсулу пополам
        v.animate().alpha((1f - progress * 2f).coerceIn(0f, 1f)).setDuration(600).setInterpolator(OPEN_EASE).start()

        scheduleCapture(1500)
    }

    private fun calibrateCapsule(v: View) {
        val lp = capsuleLp ?: return
        if (v !== capsuleRoot || v.height == 0 || calibrations >= 4) return
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        if (loc[1] <= 0) return
        val bottom = loc[1] + v.height
        val h = screenH()
        val desired = h - ctx.dp(CAPSULE_FROM_BOTTOM_DP)
        val d = desired - bottom
        Diag.pos = "Капсула: низ $bottom из $h px, нужно $desired, сдвиг ${lp.y}"
        if (abs(d) > 2) {
            calibrations++
            lp.y -= d
            try {
                wm.updateViewLayout(v, lp)
            } catch (e: Exception) {
            }
        }
    }

    private fun detachCapsule() {
        val v = capsuleRoot ?: return
        capsuleRoot = null
        capsuleLp = null
        lastCapSig = null
        lastTopKey = null
        v.animate().cancel()
        try {
            wm.removeViewImmediate(v)
        } catch (e: Exception) {
        }
    }

    private fun updateCapsule(items: List<NotiItem>) {
        val v = capsuleRoot ?: return
        val top = items.first()
        val appCount = items.count { it.pkg == top.pkg }
        val sig = top.key + "|" + top.title + "|" + top.text + "|" + appCount
        if (sig == lastCapSig) return
        val newTop = lastTopKey != null && lastTopKey != top.key
        lastCapSig = sig
        lastTopKey = top.key

        v.findViewById<ImageView>(R.id.capIcon).setImageDrawable(top.iconDrawable(ctx))
        v.findViewById<TextView>(R.id.capTitle).text = top.title.ifEmpty { top.appName }
        v.findViewById<TextView>(R.id.capText).text = top.text.ifEmpty { top.appName }
        val count = v.findViewById<TextView>(R.id.capCount)
        if (appCount > 1) {
            count.text = appCount.toString()
            count.visibility = View.VISIBLE
        } else {
            count.visibility = View.GONE
        }

        // «Пружинка» только когда пришло новое уведомление, а не при каждом обновлении
        if (newTop) {
            haptics.tick()
            v.scaleX = 0.94f
            v.scaleY = 0.94f
            v.animate().scaleX(1f).scaleY(1f).setDuration(450).setInterpolator(OPEN_EASE).start()
        }
    }

    private fun capsuleTouch(ev: MotionEvent): Boolean {
        track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cDownY = ev.rawY
                cDragging = false
                maybeRecapture()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!cDragging && cDownY - ev.rawY > slop) {
                    cDragging = true
                    beginDrag(cDownY)
                }
                if (cDragging) dragTo(ev.rawY)
            }
            MotionEvent.ACTION_UP -> {
                if (cDragging) {
                    endDrag()
                } else {
                    releaseTracker()
                    if (abs(ev.rawY - cDownY) < slop) animateTo(1f)
                }
                cDragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (cDragging) endDrag() else releaseTracker()
                cDragging = false
            }
        }
        return true
    }

    // ------------------------------------------------------------------ панель

    private fun attachPanel() {
        if (panelRoot != null) return
        val root = LayoutInflater.from(ctx).inflate(R.layout.overlay_panel, null) as PanelRoot
        val sheetV = root.findViewById<View>(R.id.sheet)
        val scrimV = root.findViewById<View>(R.id.scrim)
        val listV = root.findViewById<RecyclerView>(R.id.list)
        val today = root.findViewById<View>(R.id.todayChip)
        val tab = root.findViewById<View>(R.id.tabAll)
        val clear = root.findViewById<View>(R.id.clearAll)

        val ins = wm.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        sheetV.setPadding(0, maxOf(ins.top, ctx.dp(24)), 0, maxOf(ins.bottom, ctx.dp(12)))

        val ad = NotiAdapter(
            onOpen = { openApp(it) },
            onExpand = { pkg ->
                haptics.click()
                expanded.add(pkg)
                refreshPanel(NotiStore.snapshot())
            },
            onCollapse = { pkg ->
                haptics.tick()
                expanded.remove(pkg)
                refreshPanel(NotiStore.snapshot())
            }
        )
        listV.layoutManager = LinearLayoutManager(ctx)
        listV.adapter = ad
        listV.itemAnimator = DefaultItemAnimator().apply {
            addDuration = 500
            removeDuration = 350
            moveDuration = 500
            changeDuration = 250
        }
        listV.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                outRect.set(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(4))
            }
        })
        ItemTouchHelper(swipe).attachToRecyclerView(listV)

        today.setOnClickListener { animateTo(0f) }
        clear.setOnClickListener { clearAll() }

        root.controller = this
        root.list = listV

        val bg = root.findViewById<ImageView>(R.id.blurBg)
        bg.setImageBitmap(blurBitmap ?: colorBackdrop())
        bg.visibility = View.VISIBLE
        bg.alpha = 0f
        scrimV.setBackgroundColor(0x33000000)
        scrimV.alpha = 0f
        sheetV.translationY = screenH().toFloat()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.title = "NotiStarPanel"

        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            return
        }

        panelRoot = root
        blurBg = bg
        panelLp = lp
        sheet = sheetV
        scrim = scrimV
        list = listV
        chips = listOf(today, tab, clear)
        adapter = ad
        lastBlur = 0
        progress = 0f
        refreshPanel(NotiStore.snapshot())
    }

    private fun detachPanel() {
        val r = panelRoot ?: return
        panelRoot = null
        blurBg = null
        panelLp = null
        sheet = null
        scrim = null
        list = null
        chips = emptyList()
        adapter = null
        expanded.clear()
        lastBlur = 0
        progress = 0f
        try {
            wm.removeViewImmediate(r)
        } catch (e: Exception) {
        }
        capsuleRoot?.alpha = 1f
    }

    private fun refreshPanel(items: List<NotiItem>) {
        val ad = adapter ?: return
        val counts = items.groupBy { it.pkg }
        expanded.retainAll { (counts[it]?.size ?: 0) > 1 }
        ad.submit(buildRows(items))
    }

    private fun buildRows(items: List<NotiItem>): List<Row> {
        val groups = LinkedHashMap<String, MutableList<NotiItem>>()
        for (n in items) groups.getOrPut(n.pkg) { mutableListOf() }.add(n)
        val rows = ArrayList<Row>()
        for ((pkg, g) in groups) {
            when {
                g.size == 1 -> rows.add(CardRow(g[0], false))
                pkg in expanded -> {
                    rows.add(HeaderRow(pkg, g[0].appName, g.size))
                    for (n in g) rows.add(CardRow(n, true))
                }
                else -> rows.add(StackRow(pkg, g[0], g.size, g.filter { it.clearable }.map { it.key }))
            }
        }
        return rows
    }

    fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        val s = sheet ?: return
        s.translationY = (1f - progress) * screenH()
        scrim?.alpha = progress
        list?.translationY = (1f - progress) * ctx.dp(80)
        val a = ((progress - 0.1f) / 0.6f).coerceIn(0f, 1f)
        list?.alpha = a
        for (c in chips) c.alpha = a
        capsuleRoot?.alpha = (1f - progress * 2f).coerceIn(0f, 1f)
        blurBg?.alpha = progress
    }

    // ------------------------------------------------------------------ размытый фон

    private fun scheduleCapture(delayMs: Long) {
        if (blurBitmap != null || capturing || screenshotFailed) return
        main.postDelayed({ captureBackground(false) }, delayMs)
    }

    /** Освежаем снимок, если ему больше 6 секунд (часы, обои могли измениться). */
    private fun maybeRecapture() {
        if (panelRoot == null && !capturing && !screenshotFailed &&
            SystemClock.uptimeMillis() - blurAt > 6000
        ) captureBackground(true)
    }

    private fun errName(code: Int): String = when (code) {
        1 -> "внутренняя ошибка"
        2 -> "нет права на снимок: выключи и включи службу"
        3 -> "слишком часто"
        4 -> "неверный дисплей"
        5 -> "окно недоступно"
        6 -> "защищённое окно"
        else -> "неизвестно"
    }

    private fun isTooDark(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var sum = 0L
        for (p in px) {
            sum += (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
        return sum / px.size < 10
    }

    /** Один снимок экрана блокировки на сеанс: из него делается размытый фон панели. Хранится только в памяти. */
    private fun captureBackground(force: Boolean) {
        if ((blurBitmap != null && !force) || capturing || panelRoot != null || capsuleRoot == null || !baseOk()) return
        capturing = true
        val epoch = captureEpoch
        val t0 = SystemClock.uptimeMillis()
        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        val cs = result.colorSpace
                        bgExecutor.execute {
                            var out: Bitmap? = null
                            try {
                                val hw = Bitmap.wrapHardwareBuffer(buffer, cs)
                                if (hw != null) {
                                    out = makeBlur(hw)
                                    hw.recycle()
                                }
                            } catch (e: Throwable) {
                            } finally {
                                try {
                                    buffer.close()
                                } catch (e: Throwable) {
                                }
                            }
                            main.post {
                                if (epoch != captureEpoch) return@post
                                capturing = false
                                val bmp = out
                                if (bmp == null) {
                                    screenshotFailed = true
                                    Diag.shot = "Снимок для размытия: не удалось обработать"
                                } else if (isTooDark(bmp) && shotTries < 3) {
                                    shotTries++
                                    Diag.shot = "Снимок получился тёмным, пробую ещё ($shotTries)"
                                    main.postDelayed({ captureBackground(true) }, 1200)
                                } else {
                                    shotTries = 0
                                    blurBitmap = bmp
                                    blurAt = SystemClock.uptimeMillis()
                                    Diag.shot = "Снимок для размытия: ок (" + (blurAt - t0) + " мс)"
                                    blurBg?.setImageBitmap(bmp)
                                }
                            }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        capturing = false
                        if (errorCode == 3) {
                            main.postDelayed({ captureBackground(force) }, 700)
                        } else {
                            screenshotFailed = true
                            Diag.shot = "Снимок для размытия: ошибка $errorCode (" + errName(errorCode) + ")"
                        }
                    }
                })
        } catch (e: Throwable) {
            capturing = false
            screenshotFailed = true
            Diag.shot = "Снимок для размытия: " + e.javaClass.simpleName
        }
    }

    // ------- запасной фон: «размытые» цвета обоев экрана блокировки (работает без снимка экрана)

    private fun darken(c: Int, f: Float): Int {
        val r = (((c shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((c shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((c and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

    private fun colorBackdrop(): Bitmap {
        var c1 = 0xFF3B4BA8.toInt()
        var c2 = 0xFF1B2250.toInt()
        var c3 = 0xFF0B0F24.toInt()
        try {
            val wm2 = WallpaperManager.getInstance(svc)
            val wc = wm2.getWallpaperColors(WallpaperManager.FLAG_LOCK)
                ?: wm2.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            if (wc != null) {
                c1 = wc.primaryColor.toArgb()
                c2 = wc.secondaryColor?.toArgb() ?: c1
                c3 = wc.tertiaryColor?.toArgb() ?: c2
            }
        } catch (e: Throwable) {
        }
        val w = 90
        val h = 195
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(darken(c3, 0.30f))
        fun blob(cx: Float, cy: Float, r: Float, col: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(cx, cy, r, withAlpha(col, 240), withAlpha(col, 0), Shader.TileMode.CLAMP)
            cv.drawCircle(cx, cy, r, p)
        }
        blob(w * 0.20f, h * 0.25f, w * 1.2f, darken(c1, 0.85f))
        blob(w * 0.90f, h * 0.60f, w * 1.1f, darken(c2, 0.75f))
        blob(w * 0.40f, h * 0.95f, w * 1.0f, darken(c1, 0.60f))
        return bmp
    }

    private fun makeBlur(src: Bitmap): Bitmap {
        val soft = src.copy(Bitmap.Config.ARGB_8888, false)
        val h = (90f * soft.height / soft.width).toInt().coerceAtLeast(1)
        val mid = Bitmap.createScaledBitmap(soft, 270, h * 3, true)
        soft.recycle()
        val small = Bitmap.createScaledBitmap(mid, 90, h, true)
        if (mid !== small) mid.recycle()
        val bmp = if (small.isMutable) small else small.copy(Bitmap.Config.ARGB_8888, true)
        boxBlur(bmp, 5, 3)
        return bmp
    }

    private fun boxBlur(bmp: Bitmap, r: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        var a = IntArray(w * h)
        var b = IntArray(w * h)
        bmp.getPixels(a, 0, w, 0, 0, w, h)
        repeat(passes) {
            blurPass(a, b, w, h, r, true)
            blurPass(b, a, w, h, r, false)
        }
        bmp.setPixels(a, 0, w, 0, 0, w, h)
    }

    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val n = 2 * r + 1
        for (y in 0 until h) {
            for (x in 0 until w) {
                var rs = 0
                var gs = 0
                var bs = 0
                for (k in -r..r) {
                    val xx = if (horizontal) (x + k).coerceIn(0, w - 1) else x
                    val yy = if (horizontal) y else (y + k).coerceIn(0, h - 1)
                    val p = src[yy * w + xx]
                    rs += (p shr 16) and 0xFF
                    gs += (p shr 8) and 0xFF
                    bs += p and 0xFF
                }
                dst[y * w + x] = (0xFF shl 24) or ((rs / n) shl 16) or ((gs / n) shl 8) or (bs / n)
            }
        }
    }

    // ------------------------------------------------------------------ жесты и анимация

    fun track(ev: MotionEvent) {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            vt?.recycle()
            vt = VelocityTracker.obtain()
        }
        vt?.addMovement(ev)
    }

    fun releaseTracker() {
        vt?.recycle()
        vt = null
    }

    fun beginDrag(originY: Float) {
        animator?.cancel()
        if (progress < 0.05f) haptics.tick()
        attachPanel()
        dragStartProgress = progress
        dragOriginY = originY
        sheet?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    fun dragTo(rawY: Float) {
        setProgress(dragStartProgress + (dragOriginY - rawY) / (screenH() * 0.75f))
    }

    fun endDrag() {
        val t = vt
        t?.computeCurrentVelocity(1000)
        val vy = t?.yVelocity ?: 0f
        releaseTracker()
        val target = when {
            vy < -1100f -> 1f
            vy > 1100f -> 0f
            progress > 0.4f -> 1f
            else -> 0f
        }
        animateTo(target)
    }

    fun animateTo(target: Float, onEnd: (() -> Unit)? = null) {
        animator?.cancel()
        if (panelRoot == null) {
            if (target > 0f) {
                attachPanel()
            } else {
                onEnd?.invoke()
                return
            }
        }
        val start = progress
        val dist = abs(target - start)
        val a = ValueAnimator.ofFloat(start, target)
        a.duration = ((if (target > start) 950 else 600) * (0.4f + 0.6f * dist)).toLong()
        a.interpolator = if (target > start) OPEN_EASE else CLOSE_EASE
        a.addUpdateListener { setProgress(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (cancelled) return
                sheet?.setLayerType(View.LAYER_TYPE_NONE, null)
                if (progress <= 0.001f) detachPanel()
                onEnd?.invoke()
            }
        })
        animator = a
        sheet?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        if (target > start && start < 0.3f) {
            haptics.click()
        } else if (target < start && start > 0.7f) {
            haptics.tick()
        }
        a.start()
    }

    // ------------------------------------------------------------------ действия

    private fun openApp(item: NotiItem) {
        haptics.click()
        val i = Intent(svc, UnlockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("key", item.key)
            .putExtra("pkg", item.pkg)
        try {
            svc.startActivity(i)
        } catch (e: Exception) {
            return
        }
        // Прячем окна, чтобы не перекрывать ввод PIN. Вернутся при следующем включении экрана.
        suppressed = true
        hardDetach()
    }

    private fun dismissKeys(keys: List<String>) {
        if (keys.isEmpty()) return
        val l = NotiListener.instance
        if (l != null) l.dismiss(keys) else NotiStore.removeAll(keys)
    }

    private fun clearAll() {
        haptics.heavy()
        val l = NotiListener.instance
        if (l != null) l.dismissAll() else NotiStore.removeClearable()
    }

    private val swipe = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
        override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val pos = viewHolder.bindingAdapterPosition
            val ad = adapter
            if (pos == RecyclerView.NO_POSITION || ad == null) return 0
            return if (ad.rowAt(pos).clearable) super.getSwipeDirs(recyclerView, viewHolder) else 0
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean = false

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val pos = viewHolder.bindingAdapterPosition
            val ad = adapter ?: return
            if (pos == RecyclerView.NO_POSITION) return
            haptics.click()
            dismissKeys(ad.rowAt(pos).keys)
        }

        override fun onChildDraw(
            c: Canvas,
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean
        ) {
            val w = viewHolder.itemView.width.coerceAtLeast(1)
            viewHolder.itemView.alpha = 1f - (abs(dX) / w).coerceIn(0f, 1f) * 0.9f
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.alpha = 1f
        }
    }
}
