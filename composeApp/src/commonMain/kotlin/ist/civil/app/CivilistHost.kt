package ist.civil.app

import mobi.giza.compose.GizaHost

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
)
