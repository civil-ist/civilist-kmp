package ist.civil.app

import mobi.giza.compose.GizaHost
import mobi.giza.compose.HostLegacyNames

/** What civil.ist 0.1.x called the library's on-disk names (giza-kmp #183). */
val CivilistLegacyNames = HostLegacyNames(
    // 0.1.x's single-instance lock, in the same desktop directory: an upgrade and a 0.1.x process
    // still running exclude each other.
    desktopProfileLockFileNames = listOf(".civilist-profile.lock"),
    // aux.db owner of a verified WAL scrub owed after an isolated leave.
    walScrubMarkerOwners = listOf("__civilist_wal_scrub__"),
    // aux.db owner of revoked link-preview broadcast tombstones.
    revokedLinkPreviewOwners = listOf("__civilist_revoked_link_preview__"),
    // Android preferences holding the stay-connected choice.
    androidBackgroundPreferences = listOf("civilist_background"),
)

/**
 * Who civil.ist is, for the launchers to hand the library's runtime (giza-kmp's
 * docs/library/adopting.md, step 2).
 *
 * Every value is the constant the standalone app carried before it built on giza-kmp
 * (docs/civilist-fork.md, Phases 2 and 4), so nothing on the wire or on disk moves:
 *
 * - [GizaHost.clientTag] was `UserAgent.CLIENT_NAME`, the NIP-89 `client` tag and the device
 *   group's client name;
 * - [GizaHost.keyPackageClientName] was `DatabaseMarmotRepository.CLIENT_NAME`, lower case by
 *   Marmot's convention;
 * - the NIP-46 pair was `RemoteSignerSession.CLIENT_NAME` and `CLIENT_URL`;
 * - [GizaHost.desktopDataDirName] was `APP_DIR_NAME`. It holds every desktop install's database,
 *   Marmot state and key store, and must differ from Giza's `giza`. Never change it.
 *
 * [GizaHost.legacyNames] are the on-disk names civil.ist 0.1.x spelled `civilist` and the library
 * spells `giza` (docs/civilist-fork.md, Phase 10, "What moved on disk"): an install upgraded over
 * 0.1.x keeps honouring them. Never remove one while a 0.1.x install could still be upgraded.
 */
val CivilistHost = GizaHost(
    appName = "civil.ist",
    clientTag = "civil.ist",
    keyPackageClientName = "civilist",
    remoteSignerClientName = "civil.ist",
    remoteSignerClientUrl = "https://civil.ist",
    desktopDataDirName = "civilist",
    // docs/civilist-fork.md, Phase 6: extra DM relays from the environment or the Info.plist key
    // CIVILIST_DM_RELAYS. Android passes its build-time value as dmRelayOverrides.
    dmRelayEnvVar = "CIVILIST_DM_RELAYS",
    legacyNames = CivilistLegacyNames,
)
