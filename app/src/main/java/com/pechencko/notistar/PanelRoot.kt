package com.pechencko.notistar

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/** Корень окна панели: ловит жест «потянуть вниз», чтобы закрыть панель. */
class PanelRoot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var controller: OverlayController? = null
    var list: RecyclerView? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var canDrag = false
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val c = controller ?: return false
        c.track(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.rawX
            downY = ev.rawY
            dragging = false
            canDrag = ev.rawY < c.headerBottom() || list?.canScrollVertically(-1) != true
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            if (tryStart(ev, c)) return true
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val c = controller ?: return true
        c.track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragging = false
                canDrag = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) tryStart(ev, c)
                if (dragging) c.dragTo(ev.rawY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    c.endDrag()
                } else {
                    c.releaseTracker()
                }
            }
        }
        return true
    }

    private fun tryStart(ev: MotionEvent, c: OverlayController): Boolean {
        if (!canDrag || dragging) return dragging
        val dy = ev.rawY - downY
        val dx = ev.rawX - downX
        if (dy > slop && abs(dy) > abs(dx) * 1.5f) {
            dragging = true
            c.beginDrag(downY)
            return true
        }
        return false
    }
}
