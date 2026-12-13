package com.dsh.feature.settings.logic

import android.content.Context
import android.content.SharedPreferences
import com.dsh.core.model.parseBoundedJson
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId

/** Durable provider usage. Old token-only entries remain explicitly unpriced. */
object UsageLedger {
    private const val MAX_ENTRIES = 1_500
    private const val ROLLUP_PREFIX = "rollup:"
    data class Entry(
        val key: String, val at: Long, val tokens: Long,
        val provider: String? = null, val model: String? = null,
        val input: Long? = null, val output: Long? = null,
        val cacheRead: Long? = null, val cacheWrite: Long? = null,
        val estimate: ModelTariffs.Estimate? = null,
    )
    data class Costs(val currencies: Map<String, Pair<BigDecimal, BigDecimal>> = emptyMap(), val unknown: Int = 0) {
        /** Decimal, not binary floating point; retain small but nonzero charges. */
        fun display(): String? = currencies.takeIf { it.isNotEmpty() }?.entries?.sortedBy { it.key }?.joinToString(" · ") { (currency, range) ->
            fun amount(n: BigDecimal): String = if (n.signum() > 0 && n < BigDecimal("0.0001")) "<0.0001"
                else n.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            val low = amount(range.first)
            val high = amount(range.second)
            "≈ " + (if (low == high) low else "$low–$high") + " $currency"
        }
    }
    data class Summary(val today: Long, val month: Long, val todayCost: Costs = Costs(), val monthCost: Costs = Costs())
    // Same preference file: migration reads v1 records, writes optional v2 fields, never reprices history.
    private val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val changes: kotlinx.coroutines.flow.StateFlow<Long> = revision
    private const val PREFS = "dsh_usage_ledger_v1"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_CORRUPT_BACKUP = "entries_corrupt_backup"
    private const val FLUSH_COALESCE_MS = 250L
    private var cachedPrefs: SharedPreferences? = null
    private var lastKnownDiskRaw: String? = null
    private var cachedEntries: List<Entry>? = null
    private var cachedCorruptTopLevel: Boolean = false
    private var cachedUnparsedItems: List<kotlinx.serialization.json.JsonElement> = emptyList()
    private var pendingFlushPrefs: SharedPreferences? = null
    private var flushJob: kotlinx.coroutines.Job? = null
    private val flushScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1),
    )
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

    fun parse(host: String, session: String, at: Long, data: JsonObject): Entry? {
        val usage = data["usage"] as? JsonObject ?: (data["stream"] as? JsonArray)?.asReversed()?.firstNotNullOfOrNull { item ->
            val chunk = (item as? JsonObject)?.get("chunk") as? JsonObject
            if (chunk?.string("type") == "usage") chunk["usage"] as? JsonObject else null
        } ?: return null
        if (listOf("inputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens", "totalTokens").any {
                usage.containsKey(it) && usage.number(it) == null
            }) return null
        val turn = data.number("turn") ?: return null
        val step = data.number("step") ?: return null
        val input = usage.number("inputTokens") ?: return null
        val output = usage.number("outputTokens") ?: return null
        val read = usage.number("cacheReadTokens")
        val write = usage.number("cacheWriteTokens")
        // Missing buckets cannot be silently treated as zero without an authoritative total.
        val knownTotal = runCatching { listOf(input, output, read ?: 0, write ?: 0).fold(0L, Math::addExact) }.getOrNull() ?: return null
        val tokens = usage.number("totalTokens") ?: if (read != null && write != null) knownTotal else return null
        if (tokens < knownTotal || (read != null && write != null && tokens != knownTotal) || at <= 0) return null
        val source = (data["message"] as? JsonObject)?.get("source") as? JsonObject
        val provider = source?.string("provider")
        val model = source?.string("model")
        val exact = tokens == knownTotal
        return Entry("$host/$session/$turn/$step/${data.number("_attempt") ?: 0}", at, tokens,
            provider, model, input, output, read, write,
            if (exact) ModelTariffs.estimate(provider, model, at, input, output, read ?: 0, write ?: 0) else null)
    }

    @Synchronized fun record(context: Context, entry: Entry): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = loadCached(prefs)
        // Не перезаписываем KEY_ENTRIES поверх полностью повреждённого JSON (DSH-123).
        if (cachedCorruptTopLevel) return false
        // Replayed historical events retain the tariff snapshot captured on first receipt,
        // unless the earlier record was unpriced and a valid estimate is now available (DSH-121).
        val previous = old.firstOrNull { it.key == entry.key }
        val retained = if (previous != null && previous.at == entry.at && previous.tokens == entry.tokens) {
            if (previous.estimate == null && entry.estimate != null) {
                previous.copy(
                    provider = entry.provider ?: previous.provider,
                    model = entry.model ?: previous.model,
                    input = entry.input ?: previous.input,
                    output = entry.output ?: previous.output,
                    cacheRead = entry.cacheRead ?: previous.cacheRead,
                    cacheWrite = entry.cacheWrite ?: previous.cacheWrite,
                    estimate = entry.estimate,
                )
            } else {
                previous
            }
        } else {
            entry
        }
        val entries = old.filterNot { it.key == entry.key } + retained
        val now = System.currentTimeMillis()
        val compacted = compact(entries, now = now)
        cachedPrefs = prefs
        cachedEntries = compacted
        revision.value += 1
        // Отложенная коалесированная запись в IO-фоне через apply() вместо синхронного commit() на каждое событие (DSH-124).
        scheduleFlush(prefs)
        return true
    }

    private fun scheduleFlush(prefs: SharedPreferences) {
        pendingFlushPrefs = prefs
        flushJob?.cancel()
        flushJob = flushScope.launch {
            kotlinx.coroutines.delay(FLUSH_COALESCE_MS)
            flushPending()
        }
    }

    @Synchronized fun flushPending() {
        val prefs = pendingFlushPrefs ?: return
        val entries = cachedEntries ?: return
        pendingFlushPrefs = null
        flushJob?.cancel()
        flushJob = null
        val currentDiskRaw = prefs.getString(KEY_ENTRIES, null)
        // Проверяем, не изменился ли KEY_ENTRIES извне за 250мс коалесированного окна (DSH-123).
        if (cachedPrefs === prefs && currentDiskRaw != lastKnownDiskRaw) {
            val raw = currentDiskRaw ?: "[]"
            val inspect = decodeInspect(raw)
            if ((inspect.topLevelCorrupt || inspect.unparsedItems.isNotEmpty()) && raw.isNotBlank()) {
                backupCorruptRaw(prefs, raw)
            }
            lastKnownDiskRaw = currentDiskRaw
            cachedEntries = inspect.entries
            cachedCorruptTopLevel = inspect.topLevelCorrupt
            cachedUnparsedItems = inspect.unparsedItems
            if (inspect.topLevelCorrupt) return
            val merged = compact(inspect.entries + entries, now = System.currentTimeMillis())
            cachedEntries = merged
            val encoded = encodeWithPreserved(merged, inspect.unparsedItems)
            lastKnownDiskRaw = encoded
            prefs.edit().putString(KEY_ENTRIES, encoded).apply()
            return
        }
        if (cachedCorruptTopLevel) return
        val encoded = encodeWithPreserved(entries, cachedUnparsedItems)
        lastKnownDiskRaw = encoded
        prefs.edit().putString(KEY_ENTRIES, encoded).apply()
    }

    @Synchronized fun peek(context: Context, now: Long = System.currentTimeMillis()): Summary {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return summarize(loadCached(prefs), now)
    }

    @Synchronized fun clearCache() {
        flushJob?.cancel()
        flushJob = null
        flushPending()
        cachedPrefs = null
        lastKnownDiskRaw = null
        cachedEntries = null
        cachedCorruptTopLevel = false
        cachedUnparsedItems = emptyList()
    }

    private fun backupCorruptRaw(prefs: SharedPreferences, raw: String) {
        if (prefs.getString(KEY_CORRUPT_BACKUP, null) != raw) {
            prefs.edit().putString(KEY_CORRUPT_BACKUP, raw).apply()
        }
    }

    private fun loadCached(prefs: SharedPreferences): List<Entry> {
        val diskRaw = prefs.getString(KEY_ENTRIES, null)
        val hit = cachedEntries
        if (cachedPrefs === prefs && hit != null && diskRaw == lastKnownDiskRaw) {
            return hit
        }
        val hadPendingForPrefs = pendingFlushPrefs === prefs
        if (hadPendingForPrefs && diskRaw != lastKnownDiskRaw) {
            flushJob?.cancel()
            flushJob = null
            pendingFlushPrefs = null
        } else if (pendingFlushPrefs != null && pendingFlushPrefs !== prefs) {
            flushPending()
        }
        val raw = diskRaw ?: "[]"
        val inspect = decodeInspect(raw)
        // Защищаем любой битый JSON истории расхода резервной копией до любых записей (DSH-123).
        if ((inspect.topLevelCorrupt || inspect.unparsedItems.isNotEmpty()) && raw.isNotBlank()) {
            backupCorruptRaw(prefs, raw)
        }
        cachedPrefs = prefs
        lastKnownDiskRaw = diskRaw
        cachedCorruptTopLevel = inspect.topLevelCorrupt
        cachedUnparsedItems = inspect.unparsedItems
        if (hadPendingForPrefs && diskRaw != null && !inspect.topLevelCorrupt && hit != null) {
            val merged = compact(inspect.entries + hit, now = System.currentTimeMillis())
            cachedEntries = merged
            scheduleFlush(prefs)
            return merged
        }
        cachedEntries = inspect.entries
        return inspect.entries
    }

    /**
     * Prune records older than 2 months, collapse older days into daily rollups by currency,
     * and enforce [maxEntries] so SharedPreferences stays bounded without losing monthly totals.
     */
    internal fun compact(
        entries: List<Entry>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        maxEntries: Int = MAX_ENTRIES,
    ): List<Entry> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val cutoff = today.minusMonths(2).withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val keepRawFrom = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val unique = entries.associateBy { it.key }.values.filter { it.at >= cutoff }
        val (recent, older) = unique.partition { it.at >= keepRawFrom }

        fun rollupGroup(rows: List<Entry>, keyPrefix: String): List<Entry> =
            rows.groupBy { row ->
                val day = Instant.ofEpochMilli(row.at).atZone(zone).toLocalDate()
                day to row.estimate?.currency
            }.map { (bucket, group) ->
                val (day, currency) = bucket
                val dayAt = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val totalTokens = group.fold(0L) { acc, e -> runCatching { Math.addExact(acc, e.tokens) }.getOrDefault(Long.MAX_VALUE) }
                val est = currency?.let { curr ->
                    val minSum = group.mapNotNull { it.estimate?.minimum }.fold(BigDecimal.ZERO, BigDecimal::add)
                    val maxSum = group.mapNotNull { it.estimate?.maximum }.fold(BigDecimal.ZERO, BigDecimal::add)
                    ModelTariffs.Estimate(curr, minSum, maxSum, "daily-rollup")
                }
                Entry(
                    key = "$keyPrefix$day:${currency ?: "unpriced"}",
                    at = dayAt,
                    tokens = totalTokens,
                    estimate = est,
                )
            }

        val rolledOlder = rollupGroup(older, ROLLUP_PREFIX)
        val combined = (rolledOlder + recent).sortedBy { it.at }
        if (combined.size <= maxEntries) return combined

        val keepRecentCount = (maxEntries - rolledOlder.size).coerceAtLeast(1)
        val sortedRecent = recent.sortedBy { it.at }
        val overflowCount = (sortedRecent.size - keepRecentCount).coerceAtLeast(0)
        if (overflowCount == 0) return combined.takeLast(maxEntries)

        val overflow = sortedRecent.take(overflowCount)
        val keptRecent = sortedRecent.drop(overflowCount)
        val mergedRollups = rollupGroup(rolledOlder + overflow, ROLLUP_PREFIX)
        return (mergedRollups + keptRecent).sortedBy { it.at }
    }

    internal fun encode(entries: List<Entry>): String = encodeWithPreserved(entries, emptyList())

    private fun encodeWithPreserved(
        entries: List<Entry>,
        preservedRawItems: List<kotlinx.serialization.json.JsonElement>,
    ): String {
        val encodedEntries = entries.map { e ->
            buildJsonObject {
                put("key", e.key); put("at", e.at); put("tokens", e.tokens)
                e.provider?.let { put("provider", it) }; e.model?.let { put("model", it) }
                e.input?.let { put("input", it) }; e.output?.let { put("output", it) }
                e.cacheRead?.let { put("cacheRead", it) }; e.cacheWrite?.let { put("cacheWrite", it) }
                e.estimate?.let { cost ->
                    put("estimate", buildJsonObject {
                        put("currency", cost.currency); put("minimum", cost.minimum.toPlainString())
                        put("maximum", cost.maximum.toPlainString()); put("tariff", cost.tariff)
                    })
                }
            }
        }
        return JsonArray(preservedRawItems + encodedEntries).toString()
    }

    private data class DecodeInspection(
        val entries: List<Entry>,
        val topLevelCorrupt: Boolean,
        val unparsedItems: List<kotlinx.serialization.json.JsonElement>,
    )

    internal fun decode(raw: String): List<Entry> = decodeInspect(raw).entries

    private fun decodeInspect(raw: String): DecodeInspection {
        val array = runCatching { Json.parseBoundedJson(raw) as? JsonArray }.getOrNull()
            ?: return DecodeInspection(emptyList(), topLevelCorrupt = raw.isNotBlank(), unparsedItems = emptyList())
        val unparsed = ArrayList<kotlinx.serialization.json.JsonElement>()
        val out = ArrayList<Entry>(array.size)
        for (value in array) {
            val parsed = runCatching {
                val e = value.jsonObject
                val c = e["estimate"] as? JsonObject
                val cost = c?.let {
                    val minimum = BigDecimal(it.string("minimum")!!)
                    val maximum = BigDecimal(it.string("maximum")!!)
                    require(minimum.signum() >= 0 && maximum >= minimum)
                    ModelTariffs.Estimate(it.string("currency")!!, minimum, maximum, it.string("tariff")!!)
                }
                Entry(e.string("key")!!, e.number("at")!!, e.number("tokens")!!,
                    e.string("provider"), e.string("model"), e.number("input"), e.number("output"),
                    e.number("cacheRead"), e.number("cacheWrite"), cost)
            }.getOrNull()
            if (parsed != null) out += parsed else unparsed += value
        }
        return DecodeInspection(out, topLevelCorrupt = false, unparsedItems = unparsed)
    }

    fun summarize(entries: List<Entry>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Summary {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val startDay = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val startMonth = day.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val unique = entries.associateBy { it.key }.values.filter { it.at <= now }
        val today = unique.filter { it.at >= startDay }
        val month = unique.filter { it.at >= startMonth }
        fun costs(rows: List<Entry>): Costs {
            val totals = rows.mapNotNull { it.estimate }.groupBy { it.currency }.mapValues { (_, estimates) ->
                estimates.fold(BigDecimal.ZERO to BigDecimal.ZERO) { sum, e -> sum.first + e.minimum to sum.second + e.maximum }
            }
            return Costs(totals, rows.count { it.estimate == null })
        }
        return Summary(today.sumOf { it.tokens }, month.sumOf { it.tokens }, costs(today), costs(month))
    }
}
