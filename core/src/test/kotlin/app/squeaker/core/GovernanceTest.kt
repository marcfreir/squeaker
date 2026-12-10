package app.squeaker.core

import app.squeaker.core.crypto.Identity
import app.squeaker.core.model.Ban
import app.squeaker.core.model.CommunityDescriptor
import app.squeaker.core.model.Governance
import app.squeaker.core.model.Member
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.Role
import app.squeaker.core.model.Strike
import app.squeaker.core.model.StrikeLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GovernanceTest {
    private val eric = Identity.create("Eric")
    private val liam = Identity.create("Liam")
    private val jimmy = Identity.create("Jimmy")
    private val sophie = Identity.create("Sophie")
    private val outsider = Identity.create("Mallory")

    private fun member(i: Identity, role: Role = Role.MEMBER, status: MemberStatus = MemberStatus.ACTIVE, by: String? = null) =
        Member(i.public, i.displayName, role, emptyList(), status, by)

    private val genesis = CommunityDescriptor(
        id = "c1", name = "Garage Band", description = "", version = 1, members = listOf(member(eric, Role.OWNER)),
        banned = emptyList(), channels = listOf("general"), createdAt = 1, signer = eric.public,
    ).sign(eric)

    /** Makes the next version: [edit] it and sign as [by]. */
    private fun CommunityDescriptor.next(by: Identity, edit: CommunityDescriptor.() -> CommunityDescriptor) =
        edit().copy(version = version + 1).sign(by)

    private fun ok(prev: CommunityDescriptor?, next: CommunityDescriptor) = assertNull(Governance.check(prev, next), "should be allowed")
    private fun no(prev: CommunityDescriptor?, next: CommunityDescriptor) = assertNotNull(Governance.check(prev, next), "should be refused")

    /** Owner + liam Liam + members Jimmy and Sophie, all active. */
    private val full: CommunityDescriptor by lazy {
        var c = genesis
        for (p in listOf(liam, jimmy, sophie)) {
            val inv = c.next(eric) { copy(members = members + member(p, by = eric.id, status = MemberStatus.INVITED)) }
            ok(c, inv)
            val acc = inv.next(p) { copy(members = members.map { if (it.id == p.id) it.copy(status = MemberStatus.ACTIVE) else it }) }
            ok(inv, acc)
            c = acc
        }
        c.next(eric) { copy(members = members.map { if (it.id == liam.id) it.copy(role = Role.ADMIN) else it }) }.also { ok(c, it) }
    }

    @Test fun `genesis must be a single owner`() {
        ok(null, genesis)
        no(null, genesis.copy(members = listOf(member(eric, Role.OWNER), member(jimmy))).sign(eric))
        no(null, genesis.copy(version = 2).sign(eric))
        no(null, genesis.sign(jimmy)) // signer isn't the eric listed
    }

    @Test fun `people are invited, never added`() {
        no(genesis, genesis.next(eric) { copy(members = members + member(jimmy)) })
        val invited = genesis.next(eric) { copy(members = members + member(jimmy, status = MemberStatus.INVITED, by = eric.id)) }
        ok(genesis, invited)
        // Only Jimmy can accept his invitation.
        no(invited, invited.next(eric) { copy(members = members.map { if (it.id == jimmy.id) it.copy(status = MemberStatus.ACTIVE) else it }) })
        ok(invited, invited.next(jimmy) { copy(members = members.map { if (it.id == jimmy.id) it.copy(status = MemberStatus.ACTIVE) else it }) })
        // Declining = removing himself.
        ok(invited, invited.next(jimmy) { copy(members = members.filter { it.id != jimmy.id }) })
        // Accepting can't sneak in a promotion.
        no(invited, invited.next(jimmy) { copy(members = members.map { if (it.id == jimmy.id) it.copy(status = MemberStatus.ACTIVE, role = Role.ADMIN) else it }) })
    }

    @Test fun `outsiders and members cannot change the community`() {
        no(full, full.next(outsider) { copy(name = "Hacked") })
        no(full, full.next(jimmy) { copy(name = "Jimmy's band") })
        no(full, full.next(jimmy) { copy(members = members.filter { it.id != sophie.id }) })
        no(full, full.next(jimmy) { copy(members = members.map { if (it.id == jimmy.id) it.copy(role = Role.ADMIN) else it }) })
        ok(full, full.next(jimmy) { copy(members = members.filter { it.id != jimmy.id }) }) // leaving is fine
    }

    @Test fun `admins moderate members but not admins or the owner`() {
        ok(full, full.next(liam) { copy(members = members.filter { it.id != jimmy.id }) })
        ok(full, full.next(liam) { copy(name = "Garage Band 2") })
        no(full, full.next(liam) { copy(members = members.filter { it.id != eric.id }) })
        no(full, full.next(liam) { copy(members = members.map { if (it.id == jimmy.id) it.copy(role = Role.ADMIN) else it }) })
        no(full, full.next(liam) { copy(members = members.map { if (it.id == eric.id) it.copy(role = Role.ADMIN) else it }) })
        val banned = full.next(liam) {
            copy(members = members.filter { it.id != jimmy.id }, banned = banned + Ban(jimmy.public, "Jimmy", liam.id, "spam", 2))
        }
        ok(full, banned)
        no(banned, banned.next(liam) { copy(banned = emptyList()) }) // only the eric unbans
        ok(banned, banned.next(eric) { copy(banned = emptyList()) })
        // A banned person can't be invited back.
        no(banned, banned.next(eric) { copy(members = members + member(jimmy, status = MemberStatus.INVITED, by = eric.id)) })
    }

    @Test fun `strikes add up to a ban and must be signed by their giver`() {
        fun strike(by: Identity, level: StrikeLevel) = Strike("s${System.nanoTime()}", by.id, level, "rude", 3)
        val one = full.next(liam) { copy(members = members.map { if (it.id == jimmy.id) it.copy(strikes = it.strikes + strike(liam, StrikeLevel.MINOR)) else it }) }
        ok(full, one)
        // Can't attribute a strike to someone else.
        no(full, full.next(liam) { copy(members = members.map { if (it.id == jimmy.id) it.copy(strikes = listOf(strike(eric, StrikeLevel.MINOR))) else it }) })
        // Admins can't erase strikes; the eric can.
        no(one, one.next(liam) { copy(members = members.map { if (it.id == jimmy.id) it.copy(strikes = emptyList()) else it }) })
        ok(one, one.next(eric) { copy(members = members.map { if (it.id == jimmy.id) it.copy(strikes = emptyList()) else it }) })
        // Reaching 3 points without banning is refused...
        no(one, one.next(liam) { copy(members = members.map { if (it.id == jimmy.id) it.copy(strikes = it.strikes + strike(liam, StrikeLevel.MAJOR)) else it }) })
        // ...banning in the same version is accepted.
        ok(one, one.next(liam) { copy(members = members.filter { it.id != jimmy.id }, banned = banned + Ban(jimmy.public, "Jimmy", liam.id, "3 strike points", 4)) })
        // Admins can't strike other admins.
        no(full, full.next(liam) { copy(members = members.map { if (it.id == eric.id) it.copy(strikes = listOf(strike(liam, StrikeLevel.MINOR))) else it }) })
    }

    @Test fun `ownership moves to exactly one person`() {
        val moved = full.next(eric) {
            copy(members = members.map {
                when (it.id) { jimmy.id -> it.copy(role = Role.OWNER); eric.id -> it.copy(role = Role.ADMIN); else -> it }
            })
        }
        ok(full, moved)
        assertEquals(jimmy.id, moved.owner.id)
        no(full, full.next(eric) { copy(members = members.map { if (it.id == jimmy.id) it.copy(role = Role.OWNER) else it }) }) // two owners
        no(full, full.next(eric) { copy(members = members.filter { it.id != eric.id }) }) // no eric
        // The new eric can now remove the old one.
        ok(moved, moved.next(jimmy) { copy(members = members.filter { it.id != eric.id }) })
    }

    @Test fun `versions are consecutive and signatures checked`() {
        no(full, full.next(eric) { copy(name = "x") }.copy(version = full.version + 2).sign(eric))
        val forged = full.next(eric) { copy(name = "x") }.copy(name = "y") // changed after signing
        no(full, forged)
    }

    @Test fun `ui actions match the rules`() {
        val forOwner = Governance.actionsFor(full, eric.id, jimmy.id)
        assertTrue(Governance.Action.MAKE_ADMIN in forOwner && Governance.Action.TRANSFER_OWNERSHIP in forOwner)
        assertEquals(listOf(Governance.Action.STRIKE, Governance.Action.REMOVE, Governance.Action.BAN), Governance.actionsFor(full, liam.id, jimmy.id))
        assertTrue(Governance.actionsFor(full, liam.id, eric.id).isEmpty())
        assertTrue(Governance.actionsFor(full, jimmy.id, sophie.id).isEmpty())
    }
}
