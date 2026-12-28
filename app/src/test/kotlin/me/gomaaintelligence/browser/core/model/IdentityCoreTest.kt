package me.gomaaintelligence.browser.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IdentityCoreTest {

    private fun session(
        id: String,
        name: String = id,
        pinned: Boolean = false,
        archived: Boolean = false,
        group: String? = null,
        lastAccessed: Long = 0
    ) = Session(
        id = id,
        serviceId = "svc",
        accountName = name,
        isPinned = pinned,
        isArchived = archived,
        groupName = group,
        lastAccessed = lastAccessed
    )

    @Test
    fun hundredIdentitiesSearchPinArchive() {
        val sessions = (1..100).map { i ->
            session(
                id = "id-$i",
                name = if (i % 10 == 0) "Claude حساب $i" else "هوية $i",
                pinned = i == 50,
                archived = i == 60,
                group = if (i % 2 == 0) "شغل" else null,
                lastAccessed = i.toLong()
            )
        }
        val visible = IdentityCatalog.visible(sessions)
        assertEquals(99, visible.size)
        assertEquals("id-50", visible.first().id) // pinned first
        // 10 Claude identities minus archived id-60.
        assertEquals(9, IdentityCatalog.visible(sessions, "Claude").size)
        assertEquals(49, IdentityCatalog.visible(sessions, "شغل").size)
        assertEquals(100, IdentityCatalog.visible(sessions, includeArchived = true).size)
        val groups = IdentityCatalog.grouped(sessions)
        assertEquals(listOf("شغل", null), groups.keys.toList())
    }

    @Test
    fun countrySwitchBumpsEpochAndKeepsIdentity() {
        val direct = IdentityRoute()
        val germany = direct.switchedTo(RouteKind.TOR, "de")
        assertEquals("DE", germany.country)
        assertEquals(1L, germany.epoch)
        val netherlands = germany.switchedTo(RouteKind.TOR, "NL")
        assertEquals(2L, netherlands.epoch)
        assertEquals("r:tor:nl:2:id-1", netherlands.socksUsername("id-1"))
        val backDirect = netherlands.switchedTo(RouteKind.DIRECT, null)
        assertEquals(3L, backDirect.epoch)
        assertEquals(null, backDirect.country)
    }

    @Test
    fun invalidRoutesRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            IdentityRoute(RouteKind.TOR, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityRoute(RouteKind.DIRECT, "DE")
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityRoute(RouteKind.TOR, "DEU")
        }
    }

    @Test
    fun gateBlocksUnknownAndStaleRoutes() {
        val route = IdentityRoute(RouteKind.TOR, "DE", epoch = 2)
        assertEquals(
            NavigationDecision.ALLOW,
            RouteGate.decide(route, guardReady = true, tabBoundToIdentity = true, pushedEpoch = 2)
        )
        // Guard down, unbound tab, stale epoch, never pushed: all block.
        assertEquals(
            NavigationDecision.BLOCK,
            RouteGate.decide(route, guardReady = false, tabBoundToIdentity = true, pushedEpoch = 2)
        )
        assertEquals(
            NavigationDecision.BLOCK,
            RouteGate.decide(route, guardReady = true, tabBoundToIdentity = false, pushedEpoch = 2)
        )
        assertEquals(
            NavigationDecision.BLOCK,
            RouteGate.decide(route, guardReady = true, tabBoundToIdentity = true, pushedEpoch = 1)
        )
        assertEquals(
            NavigationDecision.BLOCK,
            RouteGate.decide(route, guardReady = true, tabBoundToIdentity = true, pushedEpoch = null)
        )
    }

    @Test
    fun directRouteIsChosenExitNotProxyFallback() {
        // Direct identities open any site even while the guard warms up;
        // routed identities above still block until fully proven.
        val direct = IdentityRoute(RouteKind.DIRECT, null, epoch = 3)
        assertEquals(
            NavigationDecision.ALLOW,
            RouteGate.decide(direct, guardReady = false, tabBoundToIdentity = false, pushedEpoch = null)
        )
    }

    @Test
    fun routeFromSessionRoundTrip() {
        val s = session("id-9").copy(routeKind = "TOR", routeCountry = "NL", routeEpoch = 5)
        val route = IdentityRoute.fromSession(s)
        assertEquals(RouteKind.TOR, route.kind)
        assertEquals("NL", route.country)
        assertEquals(5L, route.epoch)
    }
}
