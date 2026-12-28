package me.gomaaintelligence.browser.core.network.tor

/**
 * Pure warm-cap / LRU eviction policy for the Tor pool.
 *
 * Each warm instance costs roughly 46.7MB RSS (spike C-tor measurement), so
 * the number of simultaneously warm countries is capped (default 4). When the
 * cap is exceeded, the least-recently-used country that is NOT in use by an
 * open tab is evicted. In-use countries are never evicted: if every warm
 * country is in use, the pool honestly exceeds the cap rather than killing a
 * tab's exit under it.
 *
 * Not thread-safe by itself; [TorPool] serialises all calls under its lock.
 */
class WarmPoolPolicy(val maxWarm: Int = DEFAULT_MAX_WARM) {

    init {
        require(maxWarm >= 1) { "maxWarm must be at least 1, was $maxWarm" }
    }

    // Insertion-ordered LRU -> MRU.
    private val warm = LinkedHashSet<CountryCode>()
    private val inUse = mutableSetOf<CountryCode>()

    /** Warm countries, least-recently-used first. */
    fun warmCountries(): List<CountryCode> = warm.toList()

    fun isWarm(country: CountryCode): Boolean = country in warm
    fun isInUse(country: CountryCode): Boolean = country in inUse
    fun warmCount(): Int = warm.size

    /** True when in-use countries alone exceed the cap (nothing evictable). */
    fun isOverCapacity(): Boolean = warm.size > maxWarm

    /**
     * Marks [country] warm and most-recently-used. Returns the countries the
     * caller must now stop to respect the cap (LRU first, never [country]
     * itself, never in-use ones). Evicted countries are removed here.
     */
    fun admit(country: CountryCode): List<CountryCode> {
        warm.remove(country)
        warm.add(country)
        return evictOverflow(protected = country)
    }

    /** Refreshes recency of an already-warm country; no-op when not warm. */
    fun touch(country: CountryCode) {
        if (warm.remove(country)) warm.add(country)
    }

    /**
     * Marks a country as used by an open tab (protected from eviction) or
     * released. Releasing may make the pool evictable again; the returned
     * list is what the caller must stop to get back under the cap.
     */
    fun setInUse(country: CountryCode, used: Boolean): List<CountryCode> {
        if (used) {
            inUse.add(country)
            touch(country)
            return emptyList()
        }
        inUse.remove(country)
        return evictOverflow(protected = null)
    }

    /** Forgets a country entirely (stopped or failed). */
    fun remove(country: CountryCode) {
        warm.remove(country)
        inUse.remove(country)
    }

    fun clear() {
        warm.clear()
        inUse.clear()
    }

    data class PrewarmPlan(
        /** Countries to start now, in request order. */
        val toStart: List<CountryCode>,
        /** Already-warm countries from the request (recency refreshed). */
        val alreadyWarm: List<CountryCode>,
        /** Requested countries skipped because the cap is full. */
        val skipped: List<CountryCode>
    )

    /**
     * Plans a prewarm without starting processes the cap would immediately
     * evict: fills free slots from [requested] in order, refreshes recency of
     * already-warm requested countries, and reports the rest as skipped.
     * Does not mutate warm membership for [PrewarmPlan.toStart]; the caller
     * calls [admit] as each start actually happens.
     */
    fun planPrewarm(requested: List<CountryCode>): PrewarmPlan {
        val distinct = requested.distinct()
        val already = distinct.filter { it in warm }
        already.forEach { touch(it) }
        val freeSlots = (maxWarm - warm.size).coerceAtLeast(0)
        val candidates = distinct.filter { it !in warm }
        return PrewarmPlan(
            toStart = candidates.take(freeSlots),
            alreadyWarm = already,
            skipped = candidates.drop(freeSlots)
        )
    }

    private fun evictOverflow(protected: CountryCode?): List<CountryCode> {
        if (warm.size <= maxWarm) return emptyList()
        val evicted = mutableListOf<CountryCode>()
        val iterator = warm.iterator()
        while (iterator.hasNext() && warm.size > maxWarm) {
            val candidate = iterator.next()
            if (candidate == protected || candidate in inUse) continue
            iterator.remove()
            evicted.add(candidate)
        }
        return evicted
    }

    companion object {
        /** 4 warm countries at ~46.7MB RSS each is the measured budget. */
        const val DEFAULT_MAX_WARM = 4
    }
}
