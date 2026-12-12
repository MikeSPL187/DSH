package com.dsh.core.model

/**
 * Потокобезопасный ограниченный LRU-кэш на чистой JVM (без зависимости от Android SDK).
 */
class BoundedLruCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val onEvict: ((K, V) -> Unit)? = null,
) {
    init {
        require(maxSize > 0) { "maxSize must be positive" }
    }

    private val lock = Any()
    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
            if (size > maxSize && eldest != null) {
                onEvict?.invoke(eldest.key, eldest.value)
                return true
            }
            return false
        }
    }

    fun get(key: K): V? = synchronized(lock) { map[key] }

    fun put(key: K, value: V): V? = synchronized(lock) { map.put(key, value) }

    fun putIfAbsent(key: K, value: V): Boolean = synchronized(lock) {
        if (map.containsKey(key)) {
            false
        } else {
            map[key] = value
            true
        }
    }

    fun contains(key: K): Boolean = synchronized(lock) { map.containsKey(key) }

    fun remove(key: K): V? = synchronized(lock) { map.remove(key) }

    fun clear() = synchronized(lock) { map.clear() }

    fun size(): Int = synchronized(lock) { map.size }

    fun entriesSnapshot(): List<Pair<K, V>> = synchronized(lock) { map.entries.map { it.key to it.value } }
}
