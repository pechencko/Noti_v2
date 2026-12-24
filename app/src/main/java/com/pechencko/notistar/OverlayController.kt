package com.pechencko.notistar

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.ContextThemeWrapper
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
import kotlin.math.abs

/**
 * Рисует поверх НАСТОЯЩЕГО экрана блокировки:
 *  1) капсулу с последним уведомлением на месте стрелки «вверх»;
 *  2) по тапу или протяжке вверх — панель центра уведомлений с блюром фона.
 * Окна создаются один раз и не пересоздаются при каждом уведомлении.
 */
class OverlayController(private val svc: AccessibilityService) {

    companion object {
        /** Отступ капсулы от нижнего края экрана (dp). Подгони, чтобы она закрывала стрелку. */
        private const val CAPSULE_BOTTOM_DP = 28

        /** Ширина капсулы в долях ширины экрана. */
        private const val CAPSULE_WIDTH_FRACTION = 0.5f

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
                    main.removeCallbacks(evalRunnable)
                    main.post(evalRunnable)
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
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        try {
            svc.unregisterReceiver(receiver)
        } catch (e: Exception) {
        }
        NotiStore.removeListener(storeListener)
        hardDetach()
    }

    fun onForegroundWindow(pkg: String?) {
        if (pkg == null || pkg == svc.packageName) return
        val ok = HIDE_PKGS.none { pkg.startsWith(it) }
        if (ok != fgOk) {
            fgOk = ok
            scheduleEvaluate()
        }
    }

    private fun scheduleEvaluate() {
        main.removeCallbacks(evalRunnable)
        main.postDelayed(evalRunnable, 90)
    }

    private fun evaluate() {
        val items = NotiStore.snapshot()
        val base = Prefs.enabled(svc) && screenOn && !suppressed && fgOk && km.isKeyguardLocked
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
    }

    // ------------------------------------------------------------------ геометрия

    private fun screenW(): Int = wm.currentWindowMetrics.bounds.width()
    private fun screenH(): Int = wm.currentWindowMetrics.bounds.height()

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
        lp.y = ctx.dp(CAPSULE_BOTTOM_DP)
        lp.title = "NotiStarCapsule"

        try {
            wm.addView(v, lp)
        } catch (e: Exception) {
            return
        }
        capsuleRoot = v
        lastCapSig = null
        lastTopKey = null
        v.alpha = (1f - progress * 2f).coerceIn(0f, 1f)
        v.translationY = ctx.dp(28).toFloat()
        v.animate().translationY(0f).setDuration(750).setInterpolator(OPEN_EASE).start()
    }

    private fun detachCapsule() {
        val v = capsuleRoot ?: return
        capsuleRoot = null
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
                expanded.add(pkg)
                refreshPanel(NotiStore.snapshot())
            },
            onCollapse = { pkg ->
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

        val blur = wm.isCrossWindowBlurEnabled
        scrimV.setBackgroundColor(if (blur) 0x66000000 else 0xB3000000.toInt())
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
        if (blur) {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            lp.blurBehindRadius = 0
        }
        lp.title = "NotiStarPanel"

        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            return
        }

        panelRoot = root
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

    private fun applyBlur(r: Int) {
        val lp = panelLp ?: return
        val v = panelRoot ?: return
        if (lastBlur == r || (lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0) return
        lastBlur = r
        lp.blurBehindRadius = r
        try {
            wm.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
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
        applyBlur(((progress * 80f).toInt() / 8) * 8)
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
            capsuleRoot?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
        a.start()
    }

    // ------------------------------------------------------------------ действия

    private fun openApp(item: NotiItem) {
        val i = Intent(svc, UnlockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("key", item.key)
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
