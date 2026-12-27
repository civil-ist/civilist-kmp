package ist.civil.compose.assets

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.phoenix.utils.preferences.InternalPrefs
import fr.acinq.phoenix.utils.preferences.UserPrefs
import mobi.giza.compose.identity.Identity
import mobi.giza.compose.identity.IdentityKind
import mobi.giza.compose.identity.remote.RemoteSignerConfig
import mobi.giza.compose.identity.toWalletId
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import java.nio.file.Files
import okio.Path.Companion.toPath

/** Profiles for the register's tests: throwaway keys and preference files. */
internal object AssetTestSupport {
    private fun prefsFile(name: String) =
        Files.createTempFile(name, ".preferences_pb").also { it.toFile().delete() }.toString().toPath()

    fun key(seed: String): PrivateKey = PrivateKey(Crypto.sha256("asset-test/$seed".encodeToByteArray()))

    fun signingIdentity(seed: String): Identity {
        val key = key(seed)
        return Identity.signing(
            id = key.publicKey().xOnly().toWalletId(),
            kind = IdentityKind.NostrSecret,
            nostrPrivateKey = key,
            userPrefs = UserPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("user") }),
            internalPrefs = InternalPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("internal") }),
        )
    }

    fun readOnlyIdentity(seed: String): Identity {
        val key = key(seed)
        return Identity.readOnly(
            id = key.publicKey().xOnly().toWalletId(),
            nostrPublicKey = signingIdentity(seed).nostrPublicKey,
            userPrefs = UserPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("user") }),
            internalPrefs = InternalPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("internal") }),
        )
    }

    /** A profile whose key is behind a NIP-46 signer: [signer] answers for [seed]'s key. */
    fun remoteIdentity(seed: String, signer: NostrSigner): Identity {
        val key = key(seed)
        val pub = signingIdentity(seed).nostrPublicKey
        return Identity.remoteSigner(
            id = key.publicKey().xOnly().toWalletId(),
            config = RemoteSignerConfig(
                userPublicKey = pub,
                remoteSignerPublicKey = pub,
                relays = listOf("wss://relay.example"),
                clientPrivateKey = key(seed + "/client"),
                hostKeySeed = ByteArray(32) { 4 },
            ),
            signer = signer,
            userPrefs = UserPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("user") }),
            internalPrefs = InternalPrefs(PreferenceDataStoreFactory.createWithPath { prefsFile("internal") }),
        )
    }
}
