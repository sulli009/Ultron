package com.sohail.ultron

/** Recent WhatsApp notifications, kept in memory only (never written to disk). */
object NotificationStore {
    private val items = ArrayList<String>()

    @Synchronized
    fun add(line: String) {
        items.add(line)
        while (items.size > 20) items.removeAt(0)
    }

    @Synchronized
    fun snapshot(): List<String> = ArrayList(items)

    @Synchronized
    fun clear() {
        items.clear()
    }
}
