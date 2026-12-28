package me.gomaaintelligence.browser.feature.identities

import me.gomaaintelligence.browser.core.model.RouteKind
import me.gomaaintelligence.browser.core.model.Session

/**
 * Pure (Android-free) models for the identities UI: exit-status honesty,
 * route choice, country catalog, identity palette/avatar, create-draft.
 * Everything here is unit-testable on the JVM; composables only render it.
 */

// ---------------------------------------------------------------------------
// Exit status: the badge may claim a country only after a real exit check.
// ---------------------------------------------------------------------------

/**
 * Honest exit-verification state for one identity.
 *
 * [Verified] is the ONLY state allowed to render green / claim a country as
 * fact, and it must be produced by an actual exit check (IP observed through
 * the identity's own route), never by the mere act of choosing a country.
 */
sealed interface ExitStatus {
    /** No exit check has run for the current route yet. */
    data object Unchecked : ExitStatus

    /** An exit check is in flight right now. */
    data object Checking : ExitStatus

    /**
     * Exit check succeeded: traffic was observed leaving from [countryCode]
     * at [ip]. [latencyMs] is the measured check latency when known.
     */
    data class Verified(
        val countryCode: String,
        val ip: String,
        val latencyMs: Long? = null,
        val checkedAtEpochMs: Long = 0L
    ) : ExitStatus

    /** Exit check ran and failed (timeout, no exit, wrong answer...). */
    data class Failed(val reasonAr: String? = null) : ExitStatus

    /**
     * Exit is blocked / cut (kill switch engaged): traffic is stopped rather
     * than falling back to direct. Distinct from [Failed] so the UI can say
     * "متوقف" instead of implying a retry might leak.
     */
    data class Blocked(val reasonAr: String? = null) : ExitStatus
}

/** Visual tone of the exit badge. Only [VERIFIED] may render green. */
enum class ExitTone { NEUTRAL, PROGRESS, VERIFIED, WARNING, BLOCKED }

/** Fully-resolved badge content, computed purely so it can be tested. */
data class ExitBadgePresentation(
    val textAr: String,
    val tone: ExitTone,
    val flagEmoji: String?,
    /** Full sentence for TalkBack, never colour-only. */
    val contentDescriptionAr: String
)

/**
 * Resolve what the badge says for a chosen route + verification state.
 *
 * Rules (honesty contract):
 * - Unchecked/Checking/Failed/Blocked never use [ExitTone.VERIFIED].
 * - Verified shows the ACTUAL observed country; if it differs from the
 *   chosen one the tone drops to [ExitTone.WARNING] and the text says so.
 * - Direct is displayed as Egypt (the user's real exit) but still needs a
 *   check before it may claim "مؤكد".
 */
fun exitBadgePresentation(
    routeKind: RouteKind,
    routeCountry: String?,
    status: ExitStatus
): ExitBadgePresentation {
    val chosenCode = when (routeKind) {
        RouteKind.DIRECT -> CountryCatalog.DIRECT_COUNTRY_CODE
        else -> routeCountry?.uppercase()
    }
    val chosenName = chosenCode?.let { CountryCatalog.arabicName(it) }
    val chosenFlag = chosenCode?.let { CountryCatalog.flagEmoji(it) }
    val routeLabel = when (routeKind) {
        RouteKind.DIRECT -> "مباشر — ${chosenName ?: "مصر"}"
        RouteKind.TOR -> "Tor — ${chosenName ?: "دولة غير محددة"}"
        RouteKind.IMPORTED -> "مستورد — ${chosenName ?: "دولة غير محددة"}"
    }
    return when (status) {
        ExitStatus.Unchecked -> ExitBadgePresentation(
            textAr = "$routeLabel · غير مفحوص",
            tone = ExitTone.NEUTRAL,
            flagEmoji = chosenFlag,
            contentDescriptionAr = "الخروج $routeLabel، لم يتم فحص الخروج بعد"
        )
        ExitStatus.Checking -> ExitBadgePresentation(
            textAr = "$routeLabel · جارٍ التحقق…",
            tone = ExitTone.PROGRESS,
            flagEmoji = chosenFlag,
            contentDescriptionAr = "الخروج $routeLabel، جارٍ التحقق من الخروج الآن"
        )
        is ExitStatus.Verified -> {
            val actualCode = status.countryCode.uppercase()
            val actualName = CountryCatalog.arabicName(actualCode)
            val latency = status.latencyMs?.let { " · ${formatLatencyAr(it)}" } ?: ""
            if (chosenCode != null && actualCode != chosenCode) {
                ExitBadgePresentation(
                    textAr = "الفعلي $actualName (${status.ip})$latency — يختلف عن المطلوب",
                    tone = ExitTone.WARNING,
                    flagEmoji = CountryCatalog.flagEmoji(actualCode),
                    contentDescriptionAr = "تنبيه: الخروج الفعلي من $actualName بعنوان ${status.ip}، " +
                        "وهو يختلف عن الدولة المطلوبة ${chosenName ?: ""}"
                )
            } else {
                ExitBadgePresentation(
                    textAr = "$actualName مؤكد · ${status.ip}$latency",
                    tone = ExitTone.VERIFIED,
                    flagEmoji = CountryCatalog.flagEmoji(actualCode),
                    contentDescriptionAr = "الخروج مؤكد من $actualName بعنوان ${status.ip}$latency"
                )
            }
        }
        is ExitStatus.Failed -> ExitBadgePresentation(
            textAr = "$routeLabel · فشل الفحص",
            tone = ExitTone.WARNING,
            flagEmoji = chosenFlag,
            contentDescriptionAr = "فشل فحص الخروج لـ$routeLabel" +
                (status.reasonAr?.let { ": $it" } ?: "")
        )
        is ExitStatus.Blocked -> ExitBadgePresentation(
            textAr = "$routeLabel · محظور — متوقف",
            tone = ExitTone.BLOCKED,
            flagEmoji = chosenFlag,
            contentDescriptionAr = "الخروج $routeLabel محظور والتصفح متوقف، لا سقوط للمباشر" +
                (status.reasonAr?.let { ": $it" } ?: "")
        )
    }
}

/** "320 مللي ثانية" / "1.4 ثانية" — Arabic, no Latin digits confusion. */
fun formatLatencyAr(latencyMs: Long): String = when {
    latencyMs < 0 -> "زمن غير معروف"
    latencyMs < 1000 -> "$latencyMs مللي ثانية"
    else -> {
        val seconds = latencyMs / 1000.0
        val rounded = (seconds * 10).toLong() / 10.0
        "$rounded ثانية"
    }
}

// ---------------------------------------------------------------------------
// Route choice (what the picker returns; coordinator applies it)
// ---------------------------------------------------------------------------

/**
 * One route selection from the UI. Applying it (epoch bump, router map,
 * reload of the same page only) is the coordinator's job via
 * `onSwitchRoute(kind, countryCode)`.
 */
data class RouteChoice(
    val kind: RouteKind,
    val countryCode: String? = null
) {
    init {
        if (kind == RouteKind.DIRECT) {
            require(countryCode == null) { "direct route has no exit country" }
        } else {
            require(!countryCode.isNullOrBlank()) { "routed exit needs a country" }
            require(countryCode.length == 2 && countryCode.all { it.isLetter() }) {
                "country must be an ISO 3166-1 alpha-2 code"
            }
        }
    }

    /** Country shown to the user: direct displays as Egypt. */
    val displayCountryCode: String
        get() = if (kind == RouteKind.DIRECT) {
            CountryCatalog.DIRECT_COUNTRY_CODE
        } else {
            countryCode!!.uppercase()
        }

    val displayNameAr: String get() = CountryCatalog.arabicName(displayCountryCode)
    val flagEmoji: String get() = CountryCatalog.flagEmoji(displayCountryCode)

    /** Short Arabic label, e.g. "مباشر — مصر" / "Tor — ألمانيا". */
    val labelAr: String
        get() = when (kind) {
            RouteKind.DIRECT -> "مباشر — $displayNameAr"
            RouteKind.TOR -> "Tor — $displayNameAr"
            RouteKind.IMPORTED -> "مستورد — $displayNameAr"
        }

    companion object {
        val Direct: RouteChoice = RouteChoice(RouteKind.DIRECT, null)

        fun tor(countryCode: String): RouteChoice =
            RouteChoice(RouteKind.TOR, countryCode.uppercase())

        /** Current choice stored on a [Session]; unknown kinds fall back to direct. */
        fun fromSession(session: Session): RouteChoice {
            val kind = runCatching { RouteKind.valueOf(session.routeKind) }
                .getOrDefault(RouteKind.DIRECT)
            return if (kind == RouteKind.DIRECT || session.routeCountry.isNullOrBlank()) {
                Direct
            } else {
                RouteChoice(kind, session.routeCountry.uppercase())
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Country catalog: Arabic names, flag emoji, Tor tier classification
// ---------------------------------------------------------------------------

/**
 * Tor exit availability tier as presented to the user.
 * [STRONG]: many stable exits (NL/DE/US/AT). [AVAILABLE]: exits usually
 * exist but are fewer/less stable. Neither tier is a guarantee — the picker
 * says so, and only an exit check may confirm.
 */
enum class TorTier { STRONG, AVAILABLE }

data class ExitCountry(
    val code: String,
    val arabicName: String,
    val tier: TorTier
) {
    val flagEmoji: String get() = CountryCatalog.flagEmoji(code)
}

object CountryCatalog {
    /** Direct exit is the user's real country: Egypt. */
    const val DIRECT_COUNTRY_CODE: String = "EG"

    /** Strong Tor exit countries, in presentation order. */
    val strongTorCountries: List<ExitCountry> = listOf(
        ExitCountry("NL", "هولندا", TorTier.STRONG),
        ExitCountry("DE", "ألمانيا", TorTier.STRONG),
        ExitCountry("US", "الولايات المتحدة", TorTier.STRONG),
        ExitCountry("AT", "النمسا", TorTier.STRONG)
    )

    /** Further countries where Tor exits commonly exist, Arabic-name order. */
    val availableTorCountries: List<ExitCountry> = listOf(
        ExitCountry("ES", "إسبانيا", TorTier.AVAILABLE),
        ExitCountry("AU", "أستراليا", TorTier.AVAILABLE),
        ExitCountry("IE", "أيرلندا", TorTier.AVAILABLE),
        ExitCountry("IS", "آيسلندا", TorTier.AVAILABLE),
        ExitCountry("IT", "إيطاليا", TorTier.AVAILABLE),
        ExitCountry("BR", "البرازيل", TorTier.AVAILABLE),
        ExitCountry("PT", "البرتغال", TorTier.AVAILABLE),
        ExitCountry("GB", "بريطانيا", TorTier.AVAILABLE),
        ExitCountry("BE", "بلجيكا", TorTier.AVAILABLE),
        ExitCountry("BG", "بلغاريا", TorTier.AVAILABLE),
        ExitCountry("PL", "بولندا", TorTier.AVAILABLE),
        ExitCountry("CZ", "التشيك", TorTier.AVAILABLE),
        ExitCountry("DK", "الدنمارك", TorTier.AVAILABLE),
        ExitCountry("RO", "رومانيا", TorTier.AVAILABLE),
        ExitCountry("SG", "سنغافورة", TorTier.AVAILABLE),
        ExitCountry("SE", "السويد", TorTier.AVAILABLE),
        ExitCountry("CH", "سويسرا", TorTier.AVAILABLE),
        ExitCountry("FR", "فرنسا", TorTier.AVAILABLE),
        ExitCountry("FI", "فنلندا", TorTier.AVAILABLE),
        ExitCountry("CA", "كندا", TorTier.AVAILABLE),
        ExitCountry("NO", "النرويج", TorTier.AVAILABLE),
        ExitCountry("HU", "المجر", TorTier.AVAILABLE),
        ExitCountry("IN", "الهند", TorTier.AVAILABLE),
        ExitCountry("JP", "اليابان", TorTier.AVAILABLE),
        ExitCountry("GR", "اليونان", TorTier.AVAILABLE)
    )

    /** All pickable Tor countries: strong first, then available. */
    val allTorCountries: List<ExitCountry> = strongTorCountries + availableTorCountries

    private val arabicNames: Map<String, String> =
        (allTorCountries.associate { it.code to it.arabicName }) + mapOf(
            DIRECT_COUNTRY_CODE to "مصر"
        )

    /** Arabic name for an ISO code; unknown codes echo back uppercased. */
    fun arabicName(countryCode: String): String =
        arabicNames[countryCode.uppercase()] ?: countryCode.uppercase()

    fun tierOf(countryCode: String): TorTier? =
        allTorCountries.firstOrNull { it.code == countryCode.uppercase() }?.tier

    fun isPickableTorCountry(countryCode: String): Boolean = tierOf(countryCode) != null

    /**
     * Flag emoji from an ISO 3166-1 alpha-2 code via regional indicators.
     * Invalid input yields a globe, never a broken surrogate pair.
     */
    fun flagEmoji(countryCode: String?): String {
        val code = countryCode?.trim()?.uppercase().orEmpty()
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return "🌐"
        val base = 0x1F1E6 // regional indicator 'A'
        val first = Character.toChars(base + (code[0] - 'A'))
        val second = Character.toChars(base + (code[1] - 'A'))
        return String(first) + String(second)
    }

    /** Picker search: matches Arabic name or ISO code, case-insensitive. */
    fun searchTorCountries(query: String): List<ExitCountry> {
        val q = query.trim()
        if (q.isEmpty()) return allTorCountries
        return allTorCountries.filter {
            it.arabicName.contains(q) || it.code.equals(q, ignoreCase = true)
        }
    }
}

// ---------------------------------------------------------------------------
// Identity appearance: palette + avatar symbol, stored in Session.customColors
// ---------------------------------------------------------------------------

data class IdentityColor(val hex: String, val arabicName: String)

/** Curated identity palette; every entry is a valid #RRGGBB with AA contrast on white text. */
object IdentityPalette {
    val colors: List<IdentityColor> = listOf(
        IdentityColor("#0F766E", "أخضر مزرق"),
        IdentityColor("#1D4ED8", "أزرق"),
        IdentityColor("#6D28D9", "بنفسجي"),
        IdentityColor("#B91C1C", "أحمر"),
        IdentityColor("#C2410C", "برتقالي غامق"),
        IdentityColor("#A16207", "ذهبي غامق"),
        IdentityColor("#15803D", "أخضر"),
        IdentityColor("#0E7490", "سماوي غامق"),
        IdentityColor("#BE185D", "وردي غامق"),
        IdentityColor("#374151", "رمادي غامق")
    )

    val default: IdentityColor = colors.first()
}

/**
 * Avatar symbols offered alongside a gallery photo. A picked photo wins;
 * otherwise the avatar is symbol-or-letter on the identity colour.
 */
object IdentityAvatarSymbols {
    val symbols: List<String> = listOf(
        "🦉", "🦊", "🐺", "🦁", "🐙", "🚀", "⭐", "🔥",
        "💎", "🎯", "🧭", "🛡️", "⚡", "🌙", "🍀", "🎧"
    )
}

/** First visible letter of a name for the letter avatar; "؟" when empty. */
fun avatarLetter(name: String): String {
    val first = name.trim().firstOrNull { !it.isWhitespace() } ?: return "؟"
    return first.uppercaseChar().toString()
}

/** Parse "#RRGGBB" / "#AARRGGBB" / "RRGGBB" to an ARGB Long, null if invalid. */
fun parseHexColorOrNull(hex: String?): Long? {
    val cleaned = hex?.trim()?.removePrefix("#") ?: return null
    if (cleaned.length != 6 && cleaned.length != 8) return null
    val value = cleaned.toLongOrNull(16) ?: return null
    return if (cleaned.length == 6) 0xFF000000L or value else value
}

/**
 * Appearance decoded from [Session.customColors].
 *
 * Storage format (no schema change): `"#RRGGBB"` (legacy, colour only) or
 * `"#RRGGBB|symbol"`. The coordinator may adopt this encoding as-is or add a
 * dedicated column later; decoding tolerates both.
 */
data class IdentityAppearance(
    val colorHex: String? = null,
    val avatarSymbol: String? = null
) {
    fun encode(): String? {
        val color = colorHex ?: return null
        return if (avatarSymbol.isNullOrBlank()) color else "$color|$avatarSymbol"
    }

    companion object {
        fun decode(customColors: String?): IdentityAppearance {
            if (customColors.isNullOrBlank()) return IdentityAppearance()
            val parts = customColors.split("|", limit = 2)
            val color = parts[0].trim().takeIf { parseHexColorOrNull(it) != null }
            val symbol = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            return IdentityAppearance(colorHex = color, avatarSymbol = symbol)
        }

        fun fromSession(session: Session): IdentityAppearance = decode(session.customColors)
    }
}

// ---------------------------------------------------------------------------
// Create-identity draft
// ---------------------------------------------------------------------------

/**
 * What the create sheet hands back. The coordinator turns it into a Session
 * (new UUID/contextId, serviceId, [encodedCustomColors], route fields).
 */
data class CreateIdentityDraft(
    val name: String,
    val colorHex: String = IdentityPalette.default.hex,
    val avatarSymbol: String? = null,
    val groupName: String? = null,
    val initialRoute: RouteChoice = RouteChoice.Direct,
    /** Picked gallery image URI (string form); coordinator copies it private. */
    val photoUri: String? = null
) {
    /** Arabic validation error, or null when the draft may be created. */
    fun validationErrorAr(): String? = when {
        name.isBlank() -> "اكتب اسمًا للهوية"
        parseHexColorOrNull(colorHex) == null -> "اختر لونًا صالحًا"
        else -> null
    }

    /** Trimmed name/group; blank group becomes null (ungrouped). */
    fun normalized(): CreateIdentityDraft = copy(
        name = name.trim(),
        groupName = groupName?.trim()?.takeIf { it.isNotEmpty() },
        avatarSymbol = avatarSymbol?.trim()?.takeIf { it.isNotEmpty() }
    )

    /** Value for Session.customColors carrying colour + avatar symbol. */
    fun encodedCustomColors(): String =
        IdentityAppearance(colorHex, avatarSymbol).encode() ?: colorHex
}

// ---------------------------------------------------------------------------
// Home list shaping (pure; composable supplies already-filtered sessions)
// ---------------------------------------------------------------------------

/**
 * Group an already-filtered/ordered identity list by group name, preserving
 * order, ungrouped (null) last. Needed because IdentityCatalog.grouped()
 * ignores the search query and archived filter.
 */
fun groupVisibleIdentities(sessions: List<Session>): Map<String?, List<Session>> {
    val groups = LinkedHashMap<String?, MutableList<Session>>()
    for (session in sessions) {
        val key = session.groupName?.trim()?.takeIf { it.isNotEmpty() }
        groups.getOrPut(key) { mutableListOf() }.add(session)
    }
    val ungrouped = groups.remove(null)
    if (ungrouped != null) groups[null] = ungrouped
    return groups
}

/** Which empty state the home screen shows, if any. */
enum class IdentitiesEmptyState {
    NONE,

    /** No identities exist at all: first-run create prompt. */
    NO_IDENTITIES,

    /** Identities exist but the search matched none. */
    NO_SEARCH_RESULTS,

    /** Identities exist but all are archived and archived are hidden. */
    ALL_ARCHIVED_HIDDEN
}

fun identitiesEmptyState(
    totalCount: Int,
    visibleCount: Int,
    query: String,
    showArchived: Boolean,
    archivedCount: Int
): IdentitiesEmptyState = when {
    visibleCount > 0 -> IdentitiesEmptyState.NONE
    totalCount == 0 -> IdentitiesEmptyState.NO_IDENTITIES
    query.isNotBlank() -> IdentitiesEmptyState.NO_SEARCH_RESULTS
    !showArchived && archivedCount == totalCount -> IdentitiesEmptyState.ALL_ARCHIVED_HIDDEN
    else -> IdentitiesEmptyState.NO_SEARCH_RESULTS
}
