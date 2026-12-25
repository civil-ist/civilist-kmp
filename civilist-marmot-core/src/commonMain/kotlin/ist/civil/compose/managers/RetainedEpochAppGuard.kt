package ist.civil.compose.managers

import com.vitorpamplona.marmot.GroupEventResult
import com.vitorpamplona.marmot.MarmotInboundProcessor
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.groups.MlsGroupManager
import com.vitorpamplona.marmot.mip03GroupMessages.GroupEventEncryption
import com.vitorpamplona.marmot.protocolCore.ConvergenceResolution
import com.vitorpamplona.mls.codec.TlsReader
import com.vitorpamplona.mls.framing.ContentType
import com.vitorpamplona.mls.framing.MlsMessage
import com.vitorpamplona.mls.framing.PrivateMessage
import com.vitorpamplona.mls.framing.WireFormat
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.group.MlsGroupState
import com.vitorpamplona.mls.schedule.StaleGenerationException
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ist.civil.compose.extensions.exporterSecret

/**
 * Guards [MarmotInboundProcessor.processGroupEvent] against convergence-context and sender
 * confusion without disabling legitimate former-epoch messages.
 *
 * mls-kmp 1.5.0+ verifies a former epoch's complete `FramedContentTBS` against that epoch's
 * tree and GroupContext; marmot-kmp 3.3.0+ also authenticates the inner author against the
 * identity the sender leaf held then. Giza therefore delegates former-epoch delivery to that
 * verified path rather than retaining the older blanket rejection.
 *
 * The remaining race is the current epoch: `MarmotInboundProcessor.processGroupEvent` can
 * settle a convergence pass while it reads, changing which branch is canonical between a
 * pre-inbound probe and post-inbound attribution. This guard enforces:
 * 1. Reference-counted per-group serialization across settlement, canonical snapshot/probe,
 *    inbound processing, and post-inbound canonical-context verification.
 * 2. Due convergence passes settle before snapshotting canonical state, failing closed on
 *    non-cancellation settlement errors.
 * 3. A current-epoch `APPLICATION` frame must pass a non-mutating `MlsGroup.decrypt` probe
 *    against the canonical snapshot before reaching the inbound processor.
 * 4. A former-epoch result is accepted only through the verified former-epoch path. A
 *    current-epoch result must match the probed sender and the exact unchanged canonical
 *    context (`epoch`, `exporterSecret`, `treeHash`, `confirmedTranscriptHash`).
 * 5. `COMMIT`, `PROPOSAL`, and candidate-branch results continue unaffected. In particular,
 *    `AppMessageOnCandidateBranch` is not a delivery and must not be rendered as one.
 */
object RetainedEpochAppGuard {
    const val REJECTION_REASON =
        "Application message failed sender, epoch, or convergence-context verification"

    private class GroupLockEntry(
        val mutex: Mutex = Mutex(),
        var waiters: Int = 0,
    )

    private val lockTableMutex = Mutex()
    private val groupLocks = LinkedHashMap<String, GroupLockEntry>()

    private suspend inline fun <T> withGroupLock(groupId: String, block: () -> T): T {
        val key = groupId.lowercase()
        val entry = lockTableMutex.withLock {
            val existing = groupLocks.getOrPut(key) { GroupLockEntry() }
            existing.waiters += 1
            existing
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            lockTableMutex.withLock {
                entry.waiters -= 1
                if (entry.waiters == 0 && groupLocks[key] === entry) {
                    groupLocks.remove(key)
                }
            }
        }
    }

    private class GroupSnapshot(
        val epoch: Long,
        val exporterSecret: ByteArray,
        val treeHash: ByteArray,
        val confirmedTranscriptHash: ByteArray,
        val state: MlsGroupState,
    ) {
        fun sameContextAs(other: GroupSnapshot): Boolean =
            epoch == other.epoch &&
                exporterSecret.contentEquals(other.exporterSecret) &&
                treeHash.contentEquals(other.treeHash) &&
                confirmedTranscriptHash.contentEquals(other.confirmedTranscriptHash)
    }

    private suspend fun snapshotGroup(
        groupManager: MlsGroupManager,
        groupId: String,
    ): GroupSnapshot? = groupManager.readGroup(groupId) { group ->
        val state = group.saveState()
        GroupSnapshot(
            epoch = group.epoch,
            exporterSecret = group.exporterSecret(),
            treeHash = state.groupContext.treeHash,
            confirmedTranscriptHash = state.groupContext.confirmedTranscriptHash,
            state = state,
        )
    }

    suspend fun processGroupEventVerified(
        groupManager: MlsGroupManager,
        inbound: MarmotInboundProcessor,
        groupEvent: GroupEvent,
        onSettledResolutions: ((List<ConvergenceResolution>) -> Unit)? = null,
    ): GroupEventResult {
        val groupId = groupEvent.groupId()
            ?: return inbound.processGroupEvent(groupEvent)

        return withGroupLock(groupId) {
            val prevResolution = inbound.lastContestedResolution(groupId)
            val settled = ArrayList<ConvergenceResolution>()
            // Settle any due convergence branch switches BEFORE snapshotting canonical
            // state so our probe binds to the exact post-settlement canonical group context.
            try {
                settled.addAll(inbound.settleDueConvergence())
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return@withGroupLock GroupEventResult.Error(groupId, REJECTION_REASON)
            }

            try {
                val snapshot = snapshotGroup(groupManager, groupId)
                    ?: return@withGroupLock inbound.processGroupEvent(groupEvent)

                val encryptedContent = groupEvent.encryptedContent()
                var probedSenderLeafIndex: Int? = null
                var outerPrivateEpoch: Long? = null

                val currentOuterBytes = runCatching {
                    GroupEventEncryption.decrypt(encryptedContent, snapshot.exporterSecret)
                }.getOrNull()

                if (currentOuterBytes != null) {
                    val privApp = decodePrivateApplicationOrNull(currentOuterBytes)
                    if (privApp != null) {
                        outerPrivateEpoch = privApp.epoch
                        if (privApp.epoch > snapshot.epoch) {
                            return@withGroupLock GroupEventResult.Error(groupId, REJECTION_REASON)
                        }
                        if (privApp.epoch == snapshot.epoch) {
                            val probeResult = runCatching {
                                MlsGroup.restore(snapshot.state, MarmotGroupPolicy).decrypt(currentOuterBytes)
                            }

                            if (probeResult.isSuccess) {
                                probedSenderLeafIndex = probeResult.getOrThrow().senderLeafIndex
                            } else {
                                val failure = probeResult.exceptionOrNull()
                                if (failure !is StaleGenerationException) {
                                    return@withGroupLock GroupEventResult.Error(groupId, REJECTION_REASON)
                                }
                                // A consumed generation is expected when a previously processed
                                // current-epoch event is redelivered. Only pass through to let
                                // inbound's dedup table answer Duplicate if no retained epoch
                                // shares the current exporter secret (which could only happen
                                // from a crash-stale retained row).
                                val hasMatchingRetainedKey = groupManager.retainedExporterSecrets(groupId)
                                    .any { it.contentEquals(snapshot.exporterSecret) }
                                if (hasMatchingRetainedKey) {
                                    return@withGroupLock GroupEventResult.Error(groupId, REJECTION_REASON)
                                }
                            }
                        }
                        // An older frame takes mls-kmp's verified former-epoch path below.
                    }
                }
                if (outerPrivateEpoch == null) {
                    for (retainedKey in groupManager.retainedExporterSecrets(groupId)) {
                        val retainedBytes = runCatching {
                            GroupEventEncryption.decrypt(encryptedContent, retainedKey)
                        }.getOrNull() ?: continue
                        outerPrivateEpoch = decodePrivateApplicationOrNull(retainedBytes)?.epoch ?: continue
                        break
                    }
                }

                val result = inbound.processGroupEvent(groupEvent)

                if (result is GroupEventResult.ApplicationMessage) {
                    val postSnapshot = snapshotGroup(groupManager, result.groupId)
                        ?: return@withGroupLock GroupEventResult.Error(result.groupId, REJECTION_REASON)
                    // FramedContent.epoch is sender-controlled. It must agree with the outer
                    // PrivateMessage header we actually opened, not merely claim an older epoch.
                    if (result.epoch != outerPrivateEpoch) {
                        return@withGroupLock GroupEventResult.Error(result.groupId, REJECTION_REASON)
                    }

                    val verified =
                        if (result.epoch < snapshot.epoch) {
                            // decryptFormerEpoch verified the complete sender signature against the
                            // epoch's own tree and GroupContext, and decryptAndAttribute checked the
                            // inner author against that leaf's identity in the same epoch.
                            true
                        } else {
                            result.epoch == snapshot.epoch &&
                                probedSenderLeafIndex != null &&
                                postSnapshot.sameContextAs(snapshot) &&
                                result.senderLeafIndex == probedSenderLeafIndex
                        }
                    if (!verified) {
                        return@withGroupLock GroupEventResult.Error(result.groupId, REJECTION_REASON)
                    }
                }

                result
            } finally {
                val postResolution = runCatching { inbound.lastContestedResolution(groupId) }.getOrNull()
                if (postResolution != null && postResolution !== prevResolution && settled.none { it === postResolution }) {
                    settled.add(postResolution)
                }
                if (settled.isNotEmpty()) {
                    onSettledResolutions?.invoke(settled)
                }
            }
        }
    }

    internal fun decodePrivateApplicationOrNull(mlsBytes: ByteArray): PrivateMessage? =
        runCatching {
            val mlsMessage = MlsMessage.decodeTls(TlsReader(mlsBytes))
            if (mlsMessage.wireFormat != WireFormat.PRIVATE_MESSAGE) return null
            val privMsg = PrivateMessage.decodeTls(TlsReader(mlsMessage.payload))
            if (privMsg.contentType == ContentType.APPLICATION) privMsg else null
        }.getOrNull()
}
