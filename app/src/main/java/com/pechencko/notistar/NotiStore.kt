package com.pechencko.notistar

import android.os.Handler
import android.os.Looper

object NotiStore {
    private val items = LinkedHashMap<String, NotiItem>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun snapshot(): List<NotiItem> = items.values.sortedByDescending { it.time }

    @Synchronized
    fun get(key: String): NotiItem? = items[key]

    @Synchronized
    fun put(item: NotiItem) {
        val old = items[item.key]
        items[item.key] = item
        val same = old != null &&
            old.title == item.title && old.text == item.text && old.time == item.time &&
            (old.picture == null) == (item.picture == null)
        if (!same) fire()
    }

    @Synchronized
    fun replaceAll(list: List<NotiItem>) {
        items.clear()
        for (n in list) items[n.key] = n
        fire()
    }

    @Synchronized
    fun remove(key: String) {
        if (items.remove(key) != null) fire()
    }

    @Synchronized
    fun removeAll(keys: Collection<String>) {
        var changed = false
        for (k in keys) if (items.remove(k) != null) changed = true
        if (changed) fire()
    }

    @Synchronized
    fun removeClearable() {
        val before = items.size
        items.values.removeAll { it.clearable }
        if (items.size != before) fire()
    }

    @Synchronized
    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    @Synchronized
    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun fire() {
        main.post {
            val copy = synchronized(this) { listeners.toList() }
            copy.forEach { it() }
        }
    }
}
