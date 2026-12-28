package me.gomaaintelligence.browser.core.model

/**
 * Pure identity-list logic: search, grouping, pin/archive ordering.
 * Kept Android-free so hundreds of identities stay testable on the JVM.
 */
object IdentityCatalog {

    /**
     * Visible identities for [query]: archived hidden unless [includeArchived],
     * matched against account name and group, pinned first, then most recent.
     */
    fun visible(
        sessions: List<Session>,
        query: String = "",
        includeArchived: Boolean = false
    ): List<Session> {
        val q = query.trim().lowercase()
        return sessions
            .filter { includeArchived || !it.isArchived }
            .filter {
                q.isEmpty() ||
                    it.accountName.lowercase().contains(q) ||
                    (it.groupName?.lowercase()?.contains(q) == true)
            }
            .sortedWith(
                compareBy<Session> { it.isArchived }
                    .thenByDescending { it.isPinned }
                    .thenByDescending { it.lastAccessed }
            )
    }

    /** Group name -> identities, ungrouped last under null. Order preserved. */
    fun grouped(sessions: List<Session>): Map<String?, List<Session>> {
        val ordered = visible(sessions, includeArchived = true)
        val groups = LinkedHashMap<String?, MutableList<Session>>()
        for (session in ordered) {
            groups.getOrPut(session.groupName?.takeIf { it.isNotBlank() }) { mutableListOf() }
                .add(session)
        }
        val ungrouped = groups.remove(null)
        if (ungrouped != null) groups[null] = ungrouped
        return groups
    }
}
