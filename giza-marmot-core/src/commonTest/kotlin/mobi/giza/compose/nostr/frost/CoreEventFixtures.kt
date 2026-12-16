package mobi.giza.compose.nostr.frost

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.Kind
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync

internal fun signedTestEvent(
    signer: KeyPair,
    kind: Kind,
    tags: Array<Array<String>> = emptyArray(),
    content: String = "",
    createdAt: Long = 1_700_000_000,
): Event = NostrSignerSync(signer).signNormal<Event>(
    createdAt = createdAt,
    kind = kind,
    tags = tags,
    content = content,
)

internal fun copyEvent(
    event: Event,
    id: HexKey = event.id,
    pubKey: HexKey = event.pubKey,
    createdAt: Long = event.createdAt,
    kind: Kind = event.kind,
    tags: Array<Array<String>> = event.tags,
    content: String = event.content,
    sig: String = event.sig,
): Event = Event(id, pubKey, createdAt, kind, tags, content, sig)

internal fun copyGroupEvent(
    event: GroupEvent,
    id: HexKey = event.id,
    pubKey: HexKey = event.pubKey,
    createdAt: Long = event.createdAt,
    tags: Array<Array<String>> = event.tags,
    content: String = event.content,
    sig: String = event.sig,
): GroupEvent = GroupEvent(id, pubKey, createdAt, tags, content, sig)
