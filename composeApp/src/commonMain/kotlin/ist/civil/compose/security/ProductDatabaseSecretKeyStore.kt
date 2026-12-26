package ist.civil.compose.security

import mobi.giza.compose.security.HostDatabaseKeyFiles.withDatabaseKeyDirectoryLock
import mobi.giza.compose.security.HostDatabaseKeyFiles.sealDatabaseDekAead
import mobi.giza.compose.security.HostDatabaseKeyFiles.openDatabaseDekAead
import mobi.giza.compose.security.HostDatabaseKeyFiles.ensurePlatformKeyStorePersisted
import mobi.giza.compose.security.HostDatabaseKeyFiles.verifyPlatformKeyStoreBeforeRead
import mobi.giza.compose.security.HostDatabaseKeyFiles.hardenDatabaseKeyDirectory
import mobi.giza.compose.security.HostDatabaseKeyFiles.verifyDatabaseKeyFileBeforeRead
import mobi.giza.compose.security.HostDatabaseKeyFiles.readDatabaseKeyFileNoFollow
import mobi.giza.compose.security.HostDatabaseKeyFiles.writeDatabaseKeyFileDurably
import mobi.giza.compose.security.HostDatabaseKeyFiles.hardenDatabaseKeyFile
import mobi.giza.compose.security.DatabaseSecretKeyException
import mobi.giza.compose.security.DatabaseSecretCipher
import mobi.giza.compose.security.DatabaseSecretKeyStore
import com.vitorpamplona.crypto.random.RandomInstance
import fr.acinq.phoenix.security.KeyStoreNames
import mobi.giza.compose.extensions.toHex
import okio.Buffer
import okio.FileSystem
import okio.Path
import okio.SYSTEM

/**
 * Platform-KeyStore-wrapped Data Encryption Key (DEK) persisted in `civilist-product-dek.enc`
 * for [ist.civil.compose.database.CivilistProductDatabase].
 *
 * Uses the same platform-hardened, symlink-safe, OS-locked storage primitives as
 * [DatabaseSecretKeyStore], while keeping the Civilist product DEK and envelope completely
 * independent of `aux-db-dek.enc`.
 */
object ProductDatabaseSecretKeyStore {
    const val FILE_NAME: String = "civilist-product-dek.enc"
    const val TEMP_FILE_NAME: String = "civilist-product-dek.enc.tmp"
    internal const val VERSION_V1: Byte = 1
    private const val AEAD_DOMAIN_V1: String = "civilist-product-db-dek-v1"
    private const val MAX_CIPHERTEXT_BYTES: Int = 4096

    /**
     * Loads and authenticates an existing `civilist-product-dek.enc`, returning `null` ONLY if the
     * file does not exist. Any corruption, symlink, authentication failure, or locked/wrong
     * platform KeyStore fails closed with [DatabaseSecretKeyException] without modifying disk state.
     */
    fun loadExisting(
        dir: Path,
        keyName: String = KeyStoreNames.KEY_NO_AUTH,
    ): ByteArray? {
        return try {
            withDatabaseKeyDirectoryLock(dir) {
                val file = dir.resolve(FILE_NAME)
                val serialized = try {
                    verifyDatabaseKeyFileBeforeRead(file)
                    readDatabaseKeyFileNoFollow(file) ?: return@withDatabaseKeyDirectoryLock null
                } catch (err: DatabaseSecretKeyException) {
                    throw err
                } catch (err: Exception) {
                    throw DatabaseSecretKeyException("Failed to read product database key file", err)
                }
                if (serialized.isEmpty()) {
                    throw DatabaseSecretKeyException("Product database key file is empty")
                }

                try {
                    verifyPlatformKeyStoreBeforeRead(dir)
                    deserializeAndDecrypt(serialized, keyName, dir)
                } catch (err: DatabaseSecretKeyException) {
                    throw err
                } catch (_: Exception) {
                    throw DatabaseSecretKeyException("Product database key file authentication failed")
                }
            }
        } catch (err: DatabaseSecretKeyException) {
            throw err
        } catch (err: Exception) {
            throw DatabaseSecretKeyException("Failed to read product database key file", err)
        }
    }

    /**
     * Wraps [dek] under [keyName], verifies a KeyStore decrypt round-trip BEFORE touching disk,
     * writes `civilist-product-dek.enc` crash-durably under [withDatabaseKeyDirectoryLock], and
     * verifies no-follow read-back + decrypt round-trip.
     */
    fun write(
        dir: Path,
        dek: ByteArray,
        keyName: String = KeyStoreNames.KEY_NO_AUTH,
    ) {
        require(dek.size == DatabaseSecretCipher.KEY_BYTES) {
            "Product database DEK must be ${DatabaseSecretCipher.KEY_BYTES} bytes"
        }
        try {
            withDatabaseKeyDirectoryLock(dir) {
                val bytes = try {
                    ensurePlatformKeyStorePersisted(keyName, dir)
                    val serialized = encryptAndSerialize(dek, keyName, dir)
                    verifyRoundTrip(serialized, dek, keyName, dir)
                    serialized
                } catch (err: DatabaseSecretKeyException) {
                    throw err
                } catch (err: Exception) {
                    throw DatabaseSecretKeyException("Failed to wrap product database key under platform KeyStore", err)
                }

                try {
                    hardenDatabaseKeyDirectory(dir)
                    if (!FileSystem.SYSTEM.exists(dir)) {
                        FileSystem.SYSTEM.createDirectories(dir)
                    }
                    hardenDatabaseKeyDirectory(dir)
                    val target = dir.resolve(FILE_NAME)
                    verifyDatabaseKeyFileBeforeRead(target)
                    verifyDatabaseKeyFileBeforeRead(dir.resolve(TEMP_FILE_NAME))
                    writeDatabaseKeyFileDurably(
                        dir = dir,
                        fileName = FILE_NAME,
                        temporaryFileName = uniqueTempFileName(TEMP_FILE_NAME),
                        bytes = bytes,
                    )
                    hardenDatabaseKeyFile(target)
                    val readBack = readDatabaseKeyFileNoFollow(target)
                        ?: throw DatabaseSecretKeyException("Product database key file missing after durable write")
                    if (!readBack.contentEquals(bytes)) {
                        throw DatabaseSecretKeyException("Product database key write verification failed")
                    }
                    verifyRoundTrip(readBack, dek, keyName, dir)
                } catch (err: DatabaseSecretKeyException) {
                    throw err
                } catch (err: Exception) {
                    throw DatabaseSecretKeyException("Failed to persist product database key file", err)
                }
            }
        } catch (err: DatabaseSecretKeyException) {
            throw err
        } catch (err: Exception) {
            throw DatabaseSecretKeyException("Failed to persist product database key file", err)
        }
    }

    /** Explicit destructive helper for recovery flows that wipe encrypted local storage. */
    fun deleteForRecovery(dir: Path) {
        withDatabaseKeyDirectoryLock(dir) {
            val file = dir.resolve(FILE_NAME)
            val tmp = dir.resolve(TEMP_FILE_NAME)
            if (FileSystem.SYSTEM.exists(file)) {
                FileSystem.SYSTEM.delete(file)
            }
            if (FileSystem.SYSTEM.exists(tmp)) {
                FileSystem.SYSTEM.delete(tmp)
            }
        }
    }

    internal fun encryptAndSerialize(
        dek: ByteArray,
        keyName: String,
        dir: Path,
    ): ByteArray {
        val header = byteArrayOf(VERSION_V1)
        val aad = buildV1Aad(header)
        val sealed = sealDatabaseDekAead(keyName, dir, aad, dek)
        require(sealed.size in 1..MAX_CIPHERTEXT_BYTES) { "Unexpected AEAD product DEK payload length" }
        return Buffer()
            .write(header)
            .writeInt(sealed.size)
            .write(sealed)
            .readByteArray()
    }

    internal fun deserializeAndDecrypt(
        serialized: ByteArray,
        keyName: String,
        dir: Path,
    ): ByteArray {
        if (serialized.size < 1 + 4 + 1) {
            throw DatabaseSecretKeyException("Product database key file is truncated")
        }
        val stream = Buffer().write(serialized)
        val version = stream.readByte()
        if (version != VERSION_V1) {
            throw DatabaseSecretKeyException(
                "Unsupported product database key file version=${version.toInt() and 0xff}",
            )
        }
        val sealedLen = stream.readInt()
        if (sealedLen !in 1..MAX_CIPHERTEXT_BYTES || stream.size != sealedLen.toLong()) {
            throw DatabaseSecretKeyException("Product database key file has inconsistent ciphertext lengths")
        }
        val sealed = stream.readByteArray(sealedLen.toLong())
        val aad = buildV1Aad(byteArrayOf(version))
        val dek = try {
            openDatabaseDekAead(keyName, dir, aad, sealed)
        } catch (err: DatabaseSecretKeyException) {
            throw err
        } catch (_: Exception) {
            throw DatabaseSecretKeyException("Product database key file authentication failed")
        }
        if (dek.size != DatabaseSecretCipher.KEY_BYTES) {
            dek.fill(0)
            throw DatabaseSecretKeyException("Unwrapped product database DEK has invalid length")
        }
        return dek
    }

    private fun verifyRoundTrip(
        serialized: ByteArray,
        expectedDek: ByteArray,
        keyName: String,
        dir: Path,
    ) {
        val loaded = deserializeAndDecrypt(serialized, keyName, dir)
        try {
            if (!constantTimeEquals(loaded, expectedDek)) {
                throw DatabaseSecretKeyException("Platform KeyStore round-trip verification failed for product database")
            }
        } finally {
            loaded.fill(0)
        }
    }

    private fun uniqueTempFileName(baseTempFileName: String): String {
        val suffix = RandomInstance.bytes(8).toHex()
        return "$baseTempFileName.$suffix"
    }

    private fun buildV1Aad(header: ByteArray): ByteArray =
        Buffer()
            .writeUtf8(AEAD_DOMAIN_V1)
            .write(header)
            .readByteArray()

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }
}
