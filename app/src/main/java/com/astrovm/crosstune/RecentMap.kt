package com.astrovm.crosstune

/** Keeps the last [limit] keys read or written. Callers own any locking around reads and writes. */
internal class RecentMap<K, V>(private val limit: Int) : LinkedHashMap<K, V>(limit, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > limit
}
