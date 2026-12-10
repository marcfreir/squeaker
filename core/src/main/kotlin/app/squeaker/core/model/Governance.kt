package app.squeaker.core.model

/**
 * The rules of a Squeaker community. Every member's app runs [check] on every new version of a
 * community, so the rules hold without any server: a version that breaks them is simply ignored.
 *
 * | Role        | May                                                                                   |
 * |-------------|---------------------------------------------------------------------------------------|
 * | Owner       | everything: invite, remove, strike, ban/unban, clear strikes, make/unmake admins, edit |
 * |             | settings, and transfer ownership (the old owner becomes an admin)                      |
 * | Admin       | invite people, edit name/description/channels, and strike, remove or ban **members**  |
 * |             | (never other admins or the owner)                                                      |
 * | Member      | leave                                                                                  |
 * | Invited     | accept (become a member) or decline                                                    |
 *
 * Always true: exactly one owner; nobody is both a member and banned; banned people can't be
 * invited; anyone reaching [STRIKES_TO_BAN] strike points is banned in that same version;
 * new strikes and bans name the person who made them.
 */
object Governance {
    const val STRIKES_TO_BAN = 3
    const val MAX_REASON = 200

    /** Returns null if [next] is a valid successor of [prev] (or a valid first version when [prev] is null), else why not. */
    fun check(prev: CommunityDescriptor?, next: CommunityDescriptor): String? {
        if (!next.isSignatureValid()) return "Bad signature"
        invariants(next)?.let { return it }
        val signerId = next.signer.id

        if (prev == null) {
            if (next.version != 1L) return "A community starts at version 1"
            val only = next.members.singleOrNull() ?: return "A new community has exactly one member"
            if (only.id != signerId || only.role != Role.OWNER || !only.isActive) return "The creator must be the owner"
            if (next.banned.isNotEmpty()) return "A new community has no bans"
            return null
        }

        if (next.id != prev.id || next.createdAt != prev.createdAt) return "Different community"
        if (next.version != prev.version + 1) return "Versions must go up by one"

        val signer = prev.member(signerId) ?: return "Only members can change a community"
        val prevById = prev.members.associateBy { it.id }
        val nextById = next.members.associateBy { it.id }

        // Consent: nobody is added straight in, and only the invited person can accept their invitation.
        for (m in next.members) {
            val old = prevById[m.id]
            if (old == null && m.status != MemberStatus.INVITED) return "New people must be invited, then accept"
            if (old != null && old.status == MemberStatus.INVITED && m.isActive && m.id != signerId) {
                return "Only the invited person can accept an invitation"
            }
        }

        // New strikes and bans must name the person who signed this version.
        for (m in next.members) {
            val old = prevById[m.id]?.strikes?.map { it.id }?.toSet() ?: emptySet()
            for (s in m.strikes) if (s.id !in old) {
                if (s.by != signerId) return "A strike must be signed by whoever gave it"
                if (s.reason.length > MAX_REASON) return "Strike reason too long"
            }
        }
        val prevBans = prev.banned.map { it.id }.toSet()
        for (b in next.banned) if (b.id !in prevBans && b.by != signerId) return "A ban must be signed by whoever gave it"

        // ---- invited: accept or decline their own invitation, nothing else ----
        if (!signer.isActive) {
            if (!sameSettings(prev, next) || prev.banned != next.banned) return "An invitation can only be accepted or declined"
            if (!othersUnchanged(prevById, nextById, signerId)) return "An invitation can only be accepted or declined"
            val mine = nextById[signerId] ?: return null // declined
            val expected = signer.copy(status = MemberStatus.ACTIVE, displayName = mine.displayName, endpoints = mine.endpoints)
            return if (mine == expected) null else "An invitation can only be accepted or declined"
        }

        return when (signer.role) {
            Role.OWNER -> null // the invariants are the only limits for the owner
            Role.MEMBER -> {
                // Members may leave, and update their own name and addresses.
                when {
                    !sameSettings(prev, next) || prev.banned != next.banned -> "Members can't change the community"
                    !othersUnchanged(prevById, nextById, signerId) -> "Members can't change other people"
                    else -> {
                        val mine = nextById[signerId]
                        if (mine == null || mine == signer.copy(displayName = mine.displayName, endpoints = mine.endpoints)) null
                        else "Members can't change their own role"
                    }
                }
            }
            Role.ADMIN -> checkAdmin(prev, next, prevById, nextById, signer)
        }
    }

    private fun checkAdmin(
        prev: CommunityDescriptor,
        next: CommunityDescriptor,
        prevById: Map<String, Member>,
        nextById: Map<String, Member>,
        signer: Member,
    ): String? {
        val signerId = signer.id
        // Admins can't unban (only the owner can).
        val nextBans = next.banned.map { it.id }.toSet()
        if (prev.banned.any { it.id !in nextBans }) return "Only the owner can unban"

        for (old in prev.members) {
            val now = nextById[old.id]
            if (old.role != Role.MEMBER) {
                // Owner and admins are off-limits to admins (an admin may still update their own name/addresses or leave).
                if (old.id == signerId) {
                    if (now != null && now != old.copy(displayName = now.displayName, endpoints = now.endpoints)) return "Admins can't change their own role"
                    continue
                }
                if (now != old) return "Admins can't change the owner or other admins"
                continue
            }
            if (now == null) continue // removed or banned
            if (now.role != Role.MEMBER) return "Only the owner can make admins"
            if (now.status != old.status) return "Only the invited person can accept"
            // Only new strikes may be added; existing ones stay (only the owner clears strikes).
            if (now.strikes.take(old.strikes.size) != old.strikes) return "Only the owner can clear strikes"
            if (now.copy(strikes = old.strikes, displayName = old.displayName, endpoints = old.endpoints) != old) return "Not allowed"
        }
        for (m in next.members) if (m.id !in prevById) {
            if (m.status != MemberStatus.INVITED || m.role != Role.MEMBER || m.strikes.isNotEmpty() || m.invitedBy != signerId) {
                return "New people must be invited as members"
            }
        }
        // New bans may only hit regular members (or people who aren't in the community).
        val prevBans = prev.banned.map { it.id }.toSet()
        for (b in next.banned) if (b.id !in prevBans) {
            val target = prevById[b.id]
            if (target != null && target.role != Role.MEMBER) return "Admins can't ban admins or the owner"
        }
        return null
    }

    /** Rules every version must follow, whoever signed it. */
    private fun invariants(d: CommunityDescriptor): String? {
        val owners = d.members.filter { it.role == Role.OWNER }
        if (owners.size != 1 || !owners[0].isActive) return "A community has exactly one owner"
        if (d.members.map { it.id }.toSet().size != d.members.size) return "Duplicate member"
        if (d.members.any { d.isBanned(it.id) }) return "Banned people can't be members"
        if (d.members.any { it.strikePoints >= STRIKES_TO_BAN }) return "$STRIKES_TO_BAN strike points means a ban"
        if (d.members.any { it.status == MemberStatus.INVITED && it.role != Role.MEMBER }) return "Invited people are members until they accept"
        if (d.channels.isEmpty() || d.channels.size > 50) return "A community needs 1 to 50 channels"
        if (d.name.isBlank() || d.name.length > 64) return "Bad name"
        return null
    }

    private fun sameSettings(a: CommunityDescriptor, b: CommunityDescriptor) =
        a.name == b.name && a.description == b.description && a.channels == b.channels

    private fun othersUnchanged(prevById: Map<String, Member>, nextById: Map<String, Member>, except: String): Boolean =
        prevById.filterKeys { it != except } == nextById.filterKeys { it != except }

    // ---- what the UI may offer --------------------------------------------------------------

    enum class Action { MAKE_ADMIN, REMOVE_ADMIN, TRANSFER_OWNERSHIP, STRIKE, CLEAR_STRIKES, REMOVE, BAN }

    /** The actions [me] may take on [target] in [c] (mirrors [check], so the UI never offers a change others would reject). */
    fun actionsFor(c: CommunityDescriptor, me: String, target: String): List<Action> {
        if (me == target) return emptyList()
        val my = c.active(me) ?: return emptyList()
        val t = c.member(target) ?: return emptyList()
        return when (my.role) {
            Role.OWNER -> buildList {
                if (t.isActive && t.role == Role.MEMBER) add(Action.MAKE_ADMIN)
                if (t.role == Role.ADMIN) add(Action.REMOVE_ADMIN)
                if (t.isActive) add(Action.TRANSFER_OWNERSHIP)
                add(Action.STRIKE)
                if (t.strikes.isNotEmpty()) add(Action.CLEAR_STRIKES)
                add(Action.REMOVE)
                add(Action.BAN)
            }
            Role.ADMIN -> if (t.role == Role.MEMBER) listOf(Action.STRIKE, Action.REMOVE, Action.BAN) else emptyList()
            Role.MEMBER -> emptyList()
        }
    }

    fun canInvite(c: CommunityDescriptor, me: String) = c.active(me)?.role.let { it == Role.OWNER || it == Role.ADMIN }
    fun canUnban(c: CommunityDescriptor, me: String) = c.active(me)?.role == Role.OWNER
    fun canEditSettings(c: CommunityDescriptor, me: String) = canInvite(c, me)
}
