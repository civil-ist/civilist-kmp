package mobi.giza.compose.bunker

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import mobi.giza.compose.extensions.toNpub
import mobi.giza.compose.identity.remote.RemoteSignerConfig

/**
 * Pure NIP-34 repository state parser, ref-diff engine, and Layer 2 advisory PR/patch/attestation
 * matcher for Group FROST signing approval screens.
 *
 * Security notes:
 * - Every string sourced from external events or bunker proposals passes through [BunkerSanitizer]
 *   to strip control characters and Unicode bidi overrides before UI rendering.
 * - Fetched relay events (kind 1617/1618/1619/31980/30617/30618) must pass BIP-340 [Event.verify]
 *   and match the exact proposed repo coordinates / commit SHAs before being shown.
 * - Layer 2 matches are strictly advisory context (PR title/link/review attestation); commit
 *   messages/trees are never fetched blindly or treated as proven equal to raw git bytes without
 *   out-of-band object verification.
 */
object Nip34RepositoryState {
    const val KIND_REPO_ANNOUNCEMENT = 30617
    const val KIND_REPO_STATE = 30618
    const val KIND_PATCH = 1617
    const val KIND_PR = 1618
    const val KIND_PR_UPDATE = 1619
    const val KIND_PR_ATTESTATION = 31980

    val EMPTY_CONTENT_KINDS: Set<Int> = setOf(KIND_REPO_STATE, 27235)

    private val COMMIT_SHA_REGEX = Regex("^[0-9a-f]{40}$")
    private val SAFE_REPO_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

    enum class RefKind {
        BRANCH,
        TAG,
        OTHER,
    }

    enum class RefChangeType {
        ADDED,
        UPDATED,
        POSSIBLE_FORCE_PUSH,
        DELETED,
        UNCHANGED,
    }

    data class Nip34RefEntry(
        val ref: String,
        val shortRef: String,
        val kind: RefKind,
        val commitSha: String,
        val ancestors: List<String> = emptyList(),
    )

    data class Nip34ParsedState(
        val repoId: String,
        val ownerPubKey: HexKey,
        val headRef: String?,
        val refs: List<Nip34RefEntry>,
        val hasNonEmptyContent: Boolean,
    ) {
        val shortHeadRef: String?
            get() = headRef?.let(::shortenRef)

        val targetCommitShas: Set<String>
            get() = refs.mapTo(linkedSetOf()) { it.commitSha }
    }

    data class Nip34RefDiff(
        val ref: String,
        val shortRef: String,
        val kind: RefKind,
        val changeType: RefChangeType,
        val previousSha: String?,
        val newSha: String?,
        val isHead: Boolean,
    )

    data class Nip34RepoMetadata(
        val repoId: String,
        val name: String? = null,
        val description: String? = null,
        val webUrls: List<String> = emptyList(),
        val cloneUrls: List<String> = emptyList(),
        val relays: List<String> = emptyList(),
    )

    data class Nip34MatchedPr(
        val eventId: HexKey,
        val subject: String?,
        val authorPubKey: HexKey,
        val branchName: String?,
        val commitSha: String,
        val matchedViaUpdate: Boolean,
        val createdAt: Long,
    )

    data class Nip34MatchedPatch(
        val eventId: HexKey,
        val subject: String?,
        val authorPubKey: HexKey,
        val commitSha: String,
        val previewSnippet: String?,
        val createdAt: Long,
    )

    data class Nip34MatchedAttestation(
        val eventId: HexKey,
        val signerPubKey: HexKey,
        val repo: String?,
        val pr: String?,
        val commitSha: String,
        val verdict: String,
        val createdAt: Long,
    )

    data class Nip34LookupResult(
        val matchedPrs: List<Nip34MatchedPr> = emptyList(),
        val matchedPatches: List<Nip34MatchedPatch> = emptyList(),
        val matchedAttestations: List<Nip34MatchedAttestation> = emptyList(),
        val queriedRelays: List<String> = emptyList(),
        val isLoading: Boolean = false,
        val isComplete: Boolean = false,
        val errorMessage: String? = null,
    ) {
        val hasAnyMatch: Boolean
            get() = matchedPrs.isNotEmpty() || matchedPatches.isNotEmpty() || matchedAttestations.isNotEmpty()
    }

    data class Nip34SigningPreview(
        val state: Nip34ParsedState,
        val previousStateFound: Boolean,
        val previousStateTimestamp: Long?,
        val refDiffs: List<Nip34RefDiff>,
        val repoMetadata: Nip34RepoMetadata?,
        val repoWebUrl: String?,
        val lookup: Nip34LookupResult = Nip34LookupResult(),
    ) {
        fun commitWebUrl(sha: String): String? {
            val base = repoWebUrl?.trimEnd('/') ?: return null
            if (!isValidCommitSha(sha)) return base
            return if (base.startsWith("https://gitworkshop.dev/", ignoreCase = true)) {
                "$base/commits/${sha.lowercase()}"
            } else {
                base
            }
        }
    }

    fun isValidCommitSha(sha: String?): Boolean =
        sha != null && COMMIT_SHA_REGEX.matches(sha.trim().lowercase())

    fun parseState(event: Event, fallbackOwnerPubKey: HexKey = ""): Nip34ParsedState? {
        if (event.kind != KIND_REPO_STATE) return null
        val repoId = tagValue(event.tags, "d")?.let { BunkerSanitizer.cleanBound(it, 128) }?.takeIf { it.isNotEmpty() }
            ?: return null
        val owner = event.pubKey.ifBlank { fallbackOwnerPubKey }.trim().lowercase()

        var headRef: String? = null
        val refs = ArrayList<Nip34RefEntry>()
        val seenRefs = HashSet<String>()

        for (tag in event.tags) {
            if (tag.size < 2) continue
            val key = tag[0]
            if (key == "HEAD" && headRef == null) {
                val rawHead = tag[1].trim()
                val parsedHead = if (rawHead.startsWith("ref:")) rawHead.removePrefix("ref:").trim() else rawHead
                headRef = BunkerSanitizer.cleanBound(parsedHead, 256).takeIf { it.isNotEmpty() }
                continue
            }
            if (!key.startsWith("refs/")) continue
            val refName = BunkerSanitizer.cleanBound(key, 256)
            val sha = tag[1].trim().lowercase()
            if (refName.isEmpty() || !isValidCommitSha(sha) || !seenRefs.add(refName)) continue
            val ancestors = tag.drop(2)
                .map { it.trim().lowercase() }
                .filter(::isValidCommitSha)
                .distinct()
            refs += Nip34RefEntry(
                ref = refName,
                shortRef = shortenRef(refName),
                kind = classifyRef(refName),
                commitSha = sha,
                ancestors = ancestors,
            )
        }

        return Nip34ParsedState(
            repoId = repoId,
            ownerPubKey = owner,
            headRef = headRef,
            refs = refs,
            hasNonEmptyContent = event.content.isNotBlank(),
        )
    }

    fun parseAnnouncement(event: Event): Nip34RepoMetadata? {
        if (event.kind != KIND_REPO_ANNOUNCEMENT) return null
        val repoId = tagValue(event.tags, "d")?.let { BunkerSanitizer.cleanBound(it, 128) }?.takeIf { it.isNotEmpty() }
            ?: return null
        val name = tagValue(event.tags, "name")?.let { BunkerSanitizer.cleanBound(it, 96) }?.takeIf { it.isNotEmpty() }
        val description = tagValue(event.tags, "description")?.let { BunkerSanitizer.cleanBound(it, 240) }?.takeIf { it.isNotEmpty() }

        val webUrls = event.tags
            .filter { it.size >= 2 && it[0] == "web" }
            .flatMap { it.drop(1) }
            .mapNotNull(::sanitizePublicHttpsUrl)
            .distinct()

        val cloneUrls = event.tags
            .filter { it.size >= 2 && it[0] == "clone" }
            .flatMap { it.drop(1) }
            .mapNotNull(::sanitizePublicHttpsUrl)
            .distinct()

        val rawRelays = event.tags
            .filter { it.size >= 2 && it[0] == "relays" }
            .flatMap { it.drop(1) }
            .take(GroupBunkerManager.MAX_BUNKER_RELAYS)
        val relays = if (rawRelays.isEmpty()) {
            emptyList()
        } else {
            GroupBunkerManager.validateBunkerRelays(rawRelays).getOrNull()?.map { it.url }.orEmpty()
        }

        return Nip34RepoMetadata(
            repoId = repoId,
            name = name,
            description = description,
            webUrls = webUrls,
            cloneUrls = cloneUrls,
            relays = relays,
        )
    }

    fun diffStates(
        proposed: Nip34ParsedState,
        previous: Nip34ParsedState?,
    ): List<Nip34RefDiff> {
        val prevByRef = previous?.refs?.associateBy { it.ref }.orEmpty()
        val proposedByRef = proposed.refs.associateBy { it.ref }
        val diffs = ArrayList<Nip34RefDiff>()

        for (entry in proposed.refs) {
            val prev = prevByRef[entry.ref]
            val change = when {
                prev == null -> RefChangeType.ADDED
                prev.commitSha == entry.commitSha -> RefChangeType.UNCHANGED
                entry.ancestors.isNotEmpty() && prev.commitSha !in entry.ancestors -> RefChangeType.POSSIBLE_FORCE_PUSH
                else -> RefChangeType.UPDATED
            }
            diffs += Nip34RefDiff(
                ref = entry.ref,
                shortRef = entry.shortRef,
                kind = entry.kind,
                changeType = change,
                previousSha = prev?.commitSha,
                newSha = entry.commitSha,
                isHead = entry.ref == proposed.headRef,
            )
        }

        if (previous != null) {
            for (prev in previous.refs) {
                if (prev.ref in proposedByRef) continue
                diffs += Nip34RefDiff(
                    ref = prev.ref,
                    shortRef = prev.shortRef,
                    kind = prev.kind,
                    changeType = RefChangeType.DELETED,
                    previousSha = prev.commitSha,
                    newSha = null,
                    isHead = prev.ref == proposed.headRef,
                )
            }
        }

        return diffs.sortedWith(
            compareBy<Nip34RefDiff> { changePriority(it.changeType) }
                .thenByDescending { it.isHead }
                .thenBy { it.kind.ordinal }
                .thenBy { it.shortRef },
        )
    }

    fun buildRepoWebUrl(
        ownerPubKey: HexKey,
        repoId: String,
        metadata: Nip34RepoMetadata?,
    ): String? {
        metadata?.webUrls?.firstOrNull()?.let { return it }
        if (!RemoteSignerConfig.isValidPublicKey(ownerPubKey)) return null
        if (!SAFE_REPO_SEGMENT_REGEX.matches(repoId)) return null
        val npub = runCatching { ownerPubKey.lowercase().hexToByteArray().toNpub() }.getOrNull() ?: return null
        return "https://gitworkshop.dev/$npub/$repoId"
    }

    fun buildPreview(
        proposed: Event,
        previousState: Event?,
        repoAnnouncement: Event?,
        lookup: Nip34LookupResult = Nip34LookupResult(),
        fallbackOwnerPubKey: HexKey = "",
    ): Nip34SigningPreview? {
        val state = parseState(proposed, fallbackOwnerPubKey = fallbackOwnerPubKey) ?: return null
        val previousParsed = previousState?.let { parseState(it, fallbackOwnerPubKey = state.ownerPubKey) }
            ?.takeIf { it.repoId == state.repoId }
        val metadata = repoAnnouncement?.let(::parseAnnouncement)?.takeIf { it.repoId == state.repoId }
        val refDiffs = diffStates(state, previousParsed)
        val repoWebUrl = buildRepoWebUrl(state.ownerPubKey, state.repoId, metadata)

        return Nip34SigningPreview(
            state = state,
            previousStateFound = previousParsed != null,
            previousStateTimestamp = if (previousParsed != null) previousState?.createdAt else null,
            refDiffs = refDiffs,
            repoMetadata = metadata,
            repoWebUrl = repoWebUrl,
            lookup = lookup,
        )
    }

    fun extractMatches(
        proposed: Nip34ParsedState,
        fetchedEvents: List<Event>,
        queriedRelays: List<String>,
    ): Nip34LookupResult {
        val verifiedEvents = fetchedEvents.filter { event ->
            runCatching { event.verify() }.getOrDefault(false)
        }.distinctBy { it.id }

        val targetShas = proposed.targetCommitShas
        if (targetShas.isEmpty()) {
            return Nip34LookupResult(
                queriedRelays = queriedRelays,
                isLoading = false,
                isComplete = true,
            )
        }

        val expectedCoord = if (RemoteSignerConfig.isValidPublicKey(proposed.ownerPubKey)) {
            "$KIND_REPO_ANNOUNCEMENT:${proposed.ownerPubKey.lowercase()}:${proposed.repoId}"
        } else {
            null
        }

        val prById = verifiedEvents
            .filter { it.kind == KIND_PR }
            .associateBy { it.id }

        val matchedPrs = ArrayList<Nip34MatchedPr>()
        val seenPrCommitPairs = HashSet<Pair<HexKey, String>>()

        for (pr in prById.values) {
            if (!matchesRepoCoordinate(pr, expectedCoord)) continue
            val prShas = tagValues(pr.tags, "c").map { it.lowercase() }.filter(::isValidCommitSha)
            val matchedSha = prShas.firstOrNull { it in targetShas } ?: continue
            if (!seenPrCommitPairs.add(pr.id to matchedSha)) continue
            val subject = tagValue(pr.tags, "subject")
                ?.let { BunkerSanitizer.cleanBound(it, 140) }
                ?.takeIf { it.isNotEmpty() }
                ?: pr.content.lineSequence().firstOrNull()?.let { BunkerSanitizer.cleanBound(it, 140) }?.takeIf { it.isNotEmpty() }
            val branch = tagValue(pr.tags, "branch-name")
                ?.let { BunkerSanitizer.cleanBound(it, 96) }
                ?.takeIf { it.isNotEmpty() }
            matchedPrs += Nip34MatchedPr(
                eventId = pr.id,
                subject = subject,
                authorPubKey = pr.pubKey.lowercase(),
                branchName = branch,
                commitSha = matchedSha,
                matchedViaUpdate = false,
                createdAt = pr.createdAt,
            )
        }

        for (update in verifiedEvents.filter { it.kind == KIND_PR_UPDATE }) {
            if (!matchesRepoCoordinate(update, expectedCoord)) continue
            val updateShas = tagValues(update.tags, "c").map { it.lowercase() }.filter(::isValidCommitSha)
            val matchedSha = updateShas.firstOrNull { it in targetShas } ?: continue
            val rootPrId = tagValue(update.tags, "E") ?: tagValue(update.tags, "e") ?: update.id
            if (!seenPrCommitPairs.add(rootPrId to matchedSha)) continue
            val rootPr = prById[rootPrId]
            val subject = (rootPr?.let { tagValue(it.tags, "subject") } ?: tagValue(update.tags, "subject"))
                ?.let { BunkerSanitizer.cleanBound(it, 140) }
                ?.takeIf { it.isNotEmpty() }
                ?: rootPr?.content?.lineSequence()?.firstOrNull()?.let { BunkerSanitizer.cleanBound(it, 140) }?.takeIf { it.isNotEmpty() }
            val branch = (rootPr?.let { tagValue(it.tags, "branch-name") } ?: tagValue(update.tags, "branch-name"))
                ?.let { BunkerSanitizer.cleanBound(it, 96) }
                ?.takeIf { it.isNotEmpty() }
            matchedPrs += Nip34MatchedPr(
                eventId = rootPr?.id ?: update.id,
                subject = subject,
                authorPubKey = (rootPr?.pubKey ?: update.pubKey).lowercase(),
                branchName = branch,
                commitSha = matchedSha,
                matchedViaUpdate = true,
                createdAt = update.createdAt,
            )
        }

        val matchedPatches = verifiedEvents
            .filter { it.kind == KIND_PATCH && matchesRepoCoordinate(it, expectedCoord) }
            .mapNotNull { patch ->
                val shas = (tagValues(patch.tags, "commit") + tagValues(patch.tags, "c"))
                    .map { it.lowercase() }
                    .filter(::isValidCommitSha)
                val matchedSha = shas.firstOrNull { it in targetShas } ?: return@mapNotNull null
                val subject = tagValue(patch.tags, "subject")
                    ?.let { BunkerSanitizer.cleanBound(it, 140) }
                    ?.takeIf { it.isNotEmpty() }
                val preview = patch.content.lineSequence()
                    .take(6)
                    .joinToString("\n")
                    .let { BunkerSanitizer.cleanBound(it, 280) }
                    .takeIf { it.isNotEmpty() }
                Nip34MatchedPatch(
                    eventId = patch.id,
                    subject = subject,
                    authorPubKey = patch.pubKey.lowercase(),
                    commitSha = matchedSha,
                    previewSnippet = preview,
                    createdAt = patch.createdAt,
                )
            }
            .sortedByDescending { it.createdAt }

        val matchedAttestations = verifiedEvents
            .filter { it.kind == KIND_PR_ATTESTATION }
            .mapNotNull { att ->
                val verdict = tagValue(att.tags, "verdict")?.lowercase()
                if (verdict != "approve") return@mapNotNull null
                val commit = tagValue(att.tags, "commit")?.lowercase()?.takeIf { isValidCommitSha(it) && it in targetShas }
                    ?: return@mapNotNull null
                Nip34MatchedAttestation(
                    eventId = att.id,
                    signerPubKey = att.pubKey.lowercase(),
                    repo = tagValue(att.tags, "repo")?.let { BunkerSanitizer.cleanBound(it, 128) }?.takeIf { it.isNotEmpty() },
                    pr = tagValue(att.tags, "pr")?.let { BunkerSanitizer.cleanBound(it, 32) }?.takeIf { it.isNotEmpty() },
                    commitSha = commit,
                    verdict = "approve",
                    createdAt = att.createdAt,
                )
            }
            .sortedByDescending { it.createdAt }

        return Nip34LookupResult(
            matchedPrs = matchedPrs.sortedByDescending { it.createdAt },
            matchedPatches = matchedPatches,
            matchedAttestations = matchedAttestations,
            queriedRelays = queriedRelays,
            isLoading = false,
            isComplete = true,
        )
    }

    fun summarizeState(event: Event): String {
        val state = parseState(event) ?: return BunkerSanitizer.cleanBound(tagValue(event.tags, "d") ?: event.content, 160)
        val primaryRef = state.refs.firstOrNull { it.ref == state.headRef } ?: state.refs.firstOrNull()
        return if (primaryRef != null) {
            BunkerSanitizer.cleanBound(
                "${state.repoId} · ${primaryRef.shortRef} → ${primaryRef.commitSha.take(7)}",
                160,
            )
        } else {
            state.repoId
        }
    }

    private fun shortenRef(ref: String): String = when {
        ref.startsWith("refs/heads/") -> ref.removePrefix("refs/heads/")
        ref.startsWith("refs/tags/") -> "tag:${ref.removePrefix("refs/tags/")}"
        else -> ref.removePrefix("refs/")
    }

    private fun classifyRef(ref: String): RefKind = when {
        ref.startsWith("refs/heads/") -> RefKind.BRANCH
        ref.startsWith("refs/tags/") -> RefKind.TAG
        else -> RefKind.OTHER
    }

    private fun changePriority(changeType: RefChangeType): Int = when (changeType) {
        RefChangeType.POSSIBLE_FORCE_PUSH -> 0
        RefChangeType.DELETED -> 1
        RefChangeType.UPDATED -> 2
        RefChangeType.ADDED -> 3
        RefChangeType.UNCHANGED -> 4
    }

    private fun matchesRepoCoordinate(event: Event, expectedCoord: String?): Boolean {
        if (expectedCoord == null) return false
        return tagValues(event.tags, "a").any { it.lowercase() == expectedCoord }
    }

    private fun sanitizePublicHttpsUrl(raw: String): String? {
        val cleaned = BunkerSanitizer.cleanBound(raw.trim(), 256)
        if (!cleaned.startsWith("https://", ignoreCase = true)) return null
        val host = GroupBunkerManager.extractHost(cleaned) ?: return null
        if (!GroupBunkerManager.isPublicRelayHost(host)) return null
        return cleaned
    }

    private fun tagValue(tags: Array<Array<String>>, name: String): String? =
        tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun tagValues(tags: Array<Array<String>>, name: String): List<String> =
        tags.filter { it.size >= 2 && it[0] == name }.mapNotNull { it[1].trim().takeIf { v -> v.isNotEmpty() } }
}
