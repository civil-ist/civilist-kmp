package ist.civil.compose.managers

import com.vitorpamplona.marmot.GroupEventResult
import com.vitorpamplona.mls.codec.TlsReader
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.tree.Credential
import com.vitorpamplona.mls.tree.RatchetTree
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey

/**
 * Resolves an application message's sender in the tree that signed it.
 *
 * A former epoch's leaf index is not safe to read in the current tree: MLS reuses blank leaf
 * slots, so a remove+add can put a different account at the same index.
 */
fun MlsGroup.applicationSenderIdentity(result: GroupEventResult.ApplicationMessage): HexKey? {
    if (result.epoch >= epoch) return memberIdentityHex(result.senderLeafIndex)

    val retained = retainedEpochs().firstOrNull { it.epoch == result.epoch } ?: return null
    val tree = RatchetTree.decodeTls(TlsReader(retained.treeBytes))
    if (result.senderLeafIndex !in 0 until tree.leafCount) return null
    return (tree.getLeaf(result.senderLeafIndex)?.credential as? Credential.Basic)?.identity?.toHexKey()
}
