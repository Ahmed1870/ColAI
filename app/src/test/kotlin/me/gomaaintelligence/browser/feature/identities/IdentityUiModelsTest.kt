package me.gomaaintelligence.browser.feature.identities

import me.gomaaintelligence.browser.core.model.RouteKind
import me.gomaaintelligence.browser.core.model.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityUiModelsTest {

    private fun session(
        id: String,
        group: String? = null,
        archived: Boolean = false,
        routeKind: String = "DIRECT",
        routeCountry: String? = null,
        customColors: String? = null
    ) = Session(
        id = id,
        serviceId = "svc",
        accountName = "هوية $id",
        groupName = group,
        isArchived = archived,
        routeKind = routeKind,
        routeCountry = routeCountry,
        customColors = customColors
    )

    // -- Flags & Arabic names -------------------------------------------------

    @Test
    fun flagEmojiFromCountryCode() {
        assertEquals("🇪🇬", CountryCatalog.flagEmoji("EG"))
        assertEquals("🇩🇪", CountryCatalog.flagEmoji("DE"))
        assertEquals("🇳🇱", CountryCatalog.flagEmoji("nl"))
        assertEquals("🇺🇸", CountryCatalog.flagEmoji(" US "))
        // Invalid input never produces a broken surrogate pair.
        assertEquals("🌐", CountryCatalog.flagEmoji(null))
        assertEquals("🌐", CountryCatalog.flagEmoji(""))
        assertEquals("🌐", CountryCatalog.flagEmoji("EGY"))
        assertEquals("🌐", CountryCatalog.flagEmoji("E1"))
    }

    @Test
    fun arabicCountryNames() {
        assertEquals("مصر", CountryCatalog.arabicName("EG"))
        assertEquals("ألمانيا", CountryCatalog.arabicName("de"))
        assertEquals("هولندا", CountryCatalog.arabicName("NL"))
        assertEquals("النمسا", CountryCatalog.arabicName("AT"))
        assertEquals("XX", CountryCatalog.arabicName("xx"))
    }

    // -- Tor tier classification ----------------------------------------------

    @Test
    fun strongTorCountriesAreExactlyNlDeUsAtInOrder() {
        assertEquals(
            listOf("NL", "DE", "US", "AT"),
            CountryCatalog.strongTorCountries.map { it.code }
        )
        assertTrue(CountryCatalog.strongTorCountries.all { it.tier == TorTier.STRONG })
        assertTrue(CountryCatalog.availableTorCountries.all { it.tier == TorTier.AVAILABLE })
        // No duplicates, strong first in the combined catalog.
        val all = CountryCatalog.allTorCountries.map { it.code }
        assertEquals(all.size, all.toSet().size)
        assertEquals(listOf("NL", "DE", "US", "AT"), all.take(4))
        // Egypt is the direct exit, never a Tor pick.
        assertFalse(CountryCatalog.isPickableTorCountry("EG"))
        assertNull(CountryCatalog.tierOf("EG"))
        assertEquals(TorTier.STRONG, CountryCatalog.tierOf("de"))
        assertEquals(TorTier.AVAILABLE, CountryCatalog.tierOf("FR"))
    }

    @Test
    fun countrySearchMatchesArabicAndCode() {
        assertEquals(
            CountryCatalog.allTorCountries.size,
            CountryCatalog.searchTorCountries("").size
        )
        assertEquals(listOf("DE"), CountryCatalog.searchTorCountries("ألمانيا").map { it.code })
        assertEquals(listOf("NL"), CountryCatalog.searchTorCountries("nl").map { it.code })
        assertTrue(CountryCatalog.searchTorCountries("المريخ").isEmpty())
    }

    // -- Exit badge honesty -----------------------------------------------------

    @Test
    fun badgeIsNeverVerifiedBeforeARealCheck() {
        val unverified = listOf(
            ExitStatus.Unchecked,
            ExitStatus.Checking,
            ExitStatus.Failed("انتهت المهلة"),
            ExitStatus.Blocked("المخرج مقطوع")
        )
        for (status in unverified) {
            val badge = exitBadgePresentation(RouteKind.TOR, "DE", status)
            assertNotEquals(
                "status $status must not render verified/green",
                ExitTone.VERIFIED,
                badge.tone
            )
            assertFalse(badge.textAr.contains("مؤكد"))
        }
    }

    @Test
    fun badgeStatesSayWhatTheyAre() {
        val unchecked = exitBadgePresentation(RouteKind.TOR, "DE", ExitStatus.Unchecked)
        assertEquals(ExitTone.NEUTRAL, unchecked.tone)
        assertTrue(unchecked.textAr.contains("غير مفحوص"))
        assertEquals("🇩🇪", unchecked.flagEmoji)

        val checking = exitBadgePresentation(RouteKind.TOR, "DE", ExitStatus.Checking)
        assertEquals(ExitTone.PROGRESS, checking.tone)
        assertTrue(checking.textAr.contains("جارٍ التحقق"))

        val failed = exitBadgePresentation(RouteKind.TOR, "DE", ExitStatus.Failed())
        assertEquals(ExitTone.WARNING, failed.tone)
        assertTrue(failed.textAr.contains("فشل الفحص"))

        val blocked = exitBadgePresentation(RouteKind.TOR, "DE", ExitStatus.Blocked())
        assertEquals(ExitTone.BLOCKED, blocked.tone)
        assertTrue(blocked.textAr.contains("محظور"))
        assertTrue(blocked.contentDescriptionAr.contains("لا سقوط للمباشر"))
    }

    @Test
    fun verifiedBadgeShowsFlagIpAndLatency() {
        val badge = exitBadgePresentation(
            RouteKind.TOR,
            "DE",
            ExitStatus.Verified(countryCode = "DE", ip = "185.220.1.2", latencyMs = 1400)
        )
        assertEquals(ExitTone.VERIFIED, badge.tone)
        assertEquals("🇩🇪", badge.flagEmoji)
        assertTrue(badge.textAr.contains("ألمانيا مؤكد"))
        assertTrue(badge.textAr.contains("185.220.1.2"))
        assertTrue(badge.textAr.contains("1.4 ثانية"))
    }

    @Test
    fun verifiedMismatchDropsGreenAndSaysActualCountry() {
        val badge = exitBadgePresentation(
            RouteKind.TOR,
            "DE",
            ExitStatus.Verified(countryCode = "NL", ip = "193.32.1.1", latencyMs = 300)
        )
        assertEquals(ExitTone.WARNING, badge.tone)
        assertEquals("🇳🇱", badge.flagEmoji)
        assertTrue(badge.textAr.contains("هولندا"))
        assertTrue(badge.textAr.contains("يختلف عن المطلوب"))
    }

    @Test
    fun directBadgeDisplaysEgyptButStillNeedsCheck() {
        val unchecked = exitBadgePresentation(RouteKind.DIRECT, null, ExitStatus.Unchecked)
        assertTrue(unchecked.textAr.contains("مباشر — مصر"))
        assertEquals("🇪🇬", unchecked.flagEmoji)
        assertNotEquals(ExitTone.VERIFIED, unchecked.tone)

        val verified = exitBadgePresentation(
            RouteKind.DIRECT,
            null,
            ExitStatus.Verified(countryCode = "EG", ip = "41.0.0.1", latencyMs = 90)
        )
        assertEquals(ExitTone.VERIFIED, verified.tone)
        assertTrue(verified.textAr.contains("مصر مؤكد"))
        assertTrue(verified.textAr.contains("90 مللي ثانية"))
    }

    @Test
    fun latencyFormatting() {
        assertEquals("0 مللي ثانية", formatLatencyAr(0))
        assertEquals("999 مللي ثانية", formatLatencyAr(999))
        assertEquals("1.0 ثانية", formatLatencyAr(1000))
        assertEquals("2.5 ثانية", formatLatencyAr(2549))
    }

    // -- Route choice -----------------------------------------------------------

    @Test
    fun routeChoiceValidationMirrorsIdentityRoute() {
        assertThrows(IllegalArgumentException::class.java) {
            RouteChoice(RouteKind.DIRECT, "EG")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RouteChoice(RouteKind.TOR, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RouteChoice(RouteKind.TOR, "DEU")
        }
        assertEquals("DE", RouteChoice.tor("de").countryCode)
        assertEquals("مباشر — مصر", RouteChoice.Direct.labelAr)
        assertEquals("🇪🇬", RouteChoice.Direct.flagEmoji)
        assertEquals("Tor — ألمانيا", RouteChoice.tor("DE").labelAr)
    }

    @Test
    fun routeChoiceFromSession() {
        assertEquals(RouteChoice.Direct, RouteChoice.fromSession(session("1")))
        assertEquals(
            RouteChoice.tor("NL"),
            RouteChoice.fromSession(session("2", routeKind = "TOR", routeCountry = "nl"))
        )
        // Corrupt stored values degrade to direct display, never crash the UI.
        assertEquals(
            RouteChoice.Direct,
            RouteChoice.fromSession(session("3", routeKind = "TOR", routeCountry = null))
        )
        assertEquals(
            RouteChoice.Direct,
            RouteChoice.fromSession(session("4", routeKind = "WHATEVER", routeCountry = "DE"))
        )
    }

    // -- Palette, avatar, appearance encoding -----------------------------------

    @Test
    fun paletteIsValidAndDistinct() {
        val hexes = IdentityPalette.colors.map { it.hex }
        assertEquals(hexes.size, hexes.toSet().size)
        assertTrue(hexes.all { parseHexColorOrNull(it) != null })
        assertTrue(IdentityPalette.colors.all { it.arabicName.isNotBlank() })
        assertTrue(IdentityAvatarSymbols.symbols.isNotEmpty())
    }

    @Test
    fun hexParsing() {
        assertEquals(0xFF0F766EL, parseHexColorOrNull("#0F766E"))
        assertEquals(0xFF0F766EL, parseHexColorOrNull("0f766e"))
        assertEquals(0x800F766EL, parseHexColorOrNull("#800F766E"))
        assertNull(parseHexColorOrNull(null))
        assertNull(parseHexColorOrNull(""))
        assertNull(parseHexColorOrNull("#12345"))
        assertNull(parseHexColorOrNull("#GGGGGG"))
    }

    @Test
    fun avatarLetter() {
        assertEquals("C", avatarLetter("claude حساب 1"))
        assertEquals("ه", avatarLetter("  هوية"))
        assertEquals("؟", avatarLetter(""))
        assertEquals("؟", avatarLetter("   "))
    }

    @Test
    fun appearanceEncodingRoundTripsAndToleratesLegacy() {
        val withSymbol = IdentityAppearance("#1D4ED8", "🦉")
        assertEquals("#1D4ED8|🦉", withSymbol.encode())
        assertEquals(withSymbol, IdentityAppearance.decode("#1D4ED8|🦉"))
        // Legacy colour-only values still decode.
        assertEquals(
            IdentityAppearance("#1D4ED8", null),
            IdentityAppearance.decode("#1D4ED8")
        )
        assertEquals(IdentityAppearance(), IdentityAppearance.decode(null))
        assertEquals(IdentityAppearance(), IdentityAppearance.decode("not-a-color"))
        assertEquals(
            IdentityAppearance("#1D4ED8", "🦉"),
            IdentityAppearance.fromSession(session("1", customColors = "#1D4ED8|🦉"))
        )
    }

    // -- Create draft -------------------------------------------------------------

    @Test
    fun createDraftValidationAndNormalization() {
        assertEquals("اكتب اسمًا للهوية", CreateIdentityDraft(name = "  ").validationErrorAr())
        assertNull(CreateIdentityDraft(name = "Claude حساب 1").validationErrorAr())

        val normalized = CreateIdentityDraft(
            name = "  Claude حساب 1 ",
            groupName = "  شغل ",
            avatarSymbol = " 🦉 ",
            initialRoute = RouteChoice.tor("DE")
        ).normalized()
        assertEquals("Claude حساب 1", normalized.name)
        assertEquals("شغل", normalized.groupName)
        assertEquals("🦉", normalized.avatarSymbol)
        assertEquals(RouteChoice.tor("DE"), normalized.initialRoute)

        assertNull(CreateIdentityDraft(name = "x", groupName = "   ").normalized().groupName)
        assertEquals(
            "${IdentityPalette.default.hex}|🦉",
            CreateIdentityDraft(name = "x", avatarSymbol = "🦉").encodedCustomColors()
        )
    }

    // -- Home list shaping ---------------------------------------------------------

    @Test
    fun groupingPreservesOrderWithUngroupedLast() {
        val sessions = listOf(
            session("1", group = "شغل"),
            session("2"),
            session("3", group = "بحث"),
            session("4", group = "شغل"),
            session("5", group = "  ")
        )
        val grouped = groupVisibleIdentities(sessions)
        assertEquals(listOf("شغل", "بحث", null), grouped.keys.toList())
        assertEquals(listOf("1", "4"), grouped["شغل"]!!.map { it.id })
        assertEquals(listOf("2", "5"), grouped[null]!!.map { it.id })
    }

    @Test
    fun emptyStateResolution() {
        assertEquals(
            IdentitiesEmptyState.NONE,
            identitiesEmptyState(3, 2, "", showArchived = false, archivedCount = 1)
        )
        assertEquals(
            IdentitiesEmptyState.NO_IDENTITIES,
            identitiesEmptyState(0, 0, "", showArchived = false, archivedCount = 0)
        )
        assertEquals(
            IdentitiesEmptyState.NO_SEARCH_RESULTS,
            identitiesEmptyState(3, 0, "لا شيء", showArchived = false, archivedCount = 0)
        )
        assertEquals(
            IdentitiesEmptyState.ALL_ARCHIVED_HIDDEN,
            identitiesEmptyState(2, 0, "", showArchived = false, archivedCount = 2)
        )
        // Showing archived with everything archived is not an empty state.
        assertEquals(
            IdentitiesEmptyState.NONE,
            identitiesEmptyState(2, 2, "", showArchived = true, archivedCount = 2)
        )
    }
}
