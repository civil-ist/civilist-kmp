package ist.civil.bridge.e2e

import com.vitorpamplona.marmot.mip03GroupMessages.GroupEventEncryption
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Multi-client scenarios over the [RelayBus]. Each client is the real
 * [ist.civil.bridge.BridgeProfileEngine] with durable state on disk, so these exercise the
 * product runtime rather than a mock: MLS join, chat convergence, dedup, partition catch-up
 * and restart.
 */
class MultiClientScenariosTest {

    @Test
    fun threeClientsConvergeOnGroupChat() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(3)
            val clients = joined.clients

            scenario.bus.inject(chatEvent(scenario.human, joined.group, joined.routingId, "hello from the human"))
            clients.forEach { client ->
                scenario.awaitUntil(description = "${client.name} received the human message") {
                    client.messageTexts().contains("hello from the human")
                }
            }

            clients[0].engine.sendMessage(joined.roomId, "reply from client-0")
            listOf(clients[1], clients[2]).forEach { client ->
                scenario.awaitUntil(description = "${client.name} received client-0's reply") {
                    client.messageTexts().contains("reply from client-0")
                }
            }
        }
    }

    @Test
    fun addingAMemberAdvancesEveryClient() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(2)
            val late = scenario.newClients(1, allowedGroups = setOf(joined.roomId)).single()
            val expanded = scenario.addMember(joined, late)

            scenario.deliver(chatEvent(scenario.human, expanded.group, expanded.routingId, "hello new member"))
            expanded.clients.forEach { client ->
                scenario.awaitUntil(description = "${client.name} received the post-add message") {
                    client.messageTexts().contains("hello new member")
                }
            }
        }
    }

    @Test
    fun duplicateRelayDeliveryIsAppliedOnce() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(2)

            scenario.bus.fault.duplicateCopies = 3
            scenario.bus.inject(chatEvent(scenario.human, joined.group, joined.routingId, "delivered thrice"))

            scenario.awaitUntil(description = "both clients applied the message") {
                joined.clients.all { it.messageTexts().contains("delivered thrice") }
            }
            joined.clients.forEach { client ->
                assertEquals(
                    1,
                    client.messageTexts().count { it == "delivered thrice" },
                    "${client.name} must de-duplicate relay redelivery",
                )
            }
        }
    }

    @Test
    fun partitionedClientCatchesUpInOrderAfterHealing() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(3)
            val cutOff = joined.clients[2]

            scenario.bus.partition(cutOff.name)
            scenario.bus.inject(chatEvent(scenario.human, joined.group, joined.routingId, "while you were away 1"))
            scenario.bus.inject(chatEvent(scenario.human, joined.group, joined.routingId, "while you were away 2"))

            scenario.awaitUntil(description = "connected clients saw both messages") {
                listOf(joined.clients[0], joined.clients[1]).all { client ->
                    client.messageTexts().containsAll(
                        listOf("while you were away 1", "while you were away 2"),
                    )
                }
            }
            assertTrue(cutOff.messageTexts().isEmpty(), "a partitioned client must not apply queued deliveries")
            assertTrue(scenario.bus.bufferedCount(cutOff.name) >= 2, "the relay must have queued both events")

            scenario.bus.heal(cutOff.name)
            scenario.awaitUntil(description = "partitioned client caught up") {
                cutOff.messageTexts().containsAll(
                    listOf("while you were away 1", "while you were away 2"),
                )
            }
            val caughtUp = cutOff.messageTexts().filter { it.startsWith("while you were away") }
            assertEquals(
                listOf("while you were away 1", "while you were away 2"),
                caughtUp,
                "catch-up must preserve relay order",
            )
        }
    }

    @Test
    fun lateMessageKeepsRemovedSenderAcrossLeafReuseRestartAndRedelivery() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(2)
            val observer = joined.clients[0]
            val departed = joined.clients[1]
            val departedLeaf = joined.group.members().first {
                joined.group.memberIdentityHex(it.first).equals(departed.pubkeyHex, ignoreCase = true)
            }.first
            // Encrypt with the departed client's own MLS leaf, then hold the event back from
            // every subscriber so it can arrive genuinely late after removal and replacement.
            scenario.bus.fault.dropWhen = { _, event -> event.kind == GroupEvent.KIND }
            val late = departed.engine.sendMessage(joined.roomId, "late from the removed sender")
            scenario.bus.fault.dropWhen = { _, _ -> false }

            val removal = joined.group.removeMember(departedLeaf)
            scenario.deliver(
                NostrSignerInternal(KeyPair()).sign(
                    GroupEvent.build(
                        encryptedContentBase64 = GroupEventEncryption.encrypt(
                            removal.framedCommitBytes,
                            removal.preCommitExporterSecret,
                        ),
                        nostrGroupId = joined.routingId,
                    ),
                ),
            )
            scenario.awaitUntil(description = "observer applied the removal") {
                observer.engine.status().joinedRooms.single().members == 2
            }

            val replacement = scenario.newClients(1, allowedGroups = setOf(joined.roomId)).single()
            val expanded = scenario.addMember(joined, replacement, awaitClients = listOf(observer, replacement))
            val replacementLeaf = expanded.group.members().first {
                expanded.group.memberIdentityHex(it.first).equals(replacement.pubkeyHex, ignoreCase = true)
            }.first
            assertEquals(departedLeaf, replacementLeaf, "the fixture did not recycle the departed leaf")

            observer.restart()
            scenario.bus.fault.duplicateCopies = 2
            scenario.deliver(late)
            scenario.bus.fault.duplicateCopies = 1
            // The per-client relay queue is ordered. A later sentinel proves both copies
            // have settled, rather than letting the count assertion race the second copy.
            scenario.deliver(chatEvent(scenario.human, expanded.group, expanded.routingId, "after the late duplicates"))
            scenario.awaitUntil(description = "restarted observer settled both late copies") {
                observer.messageTexts().contains("after the late duplicates")
            }
            val deliveries = observer.inbox.filter { it.text == "late from the removed sender" }
            assertEquals(1, deliveries.size, "relay redelivery must not duplicate the late message")
            assertEquals(departed.pubkeyHex, deliveries.single().senderPubkey)
            assertTrue(observer.messagesFrom(replacement.pubkeyHex).isEmpty(), "the replacement leaf inherited the late message")
        }
    }

    @Test
    fun restartReopensDurableStateAndKeepsReceiving() = runBlocking {
        withScenario { scenario ->
            val joined = scenario.joinAll(2)
            val restarted = joined.clients[0]

            restarted.restart()
            assertEquals(
                1,
                restarted.engine.status().joinedRooms.size,
                "the room must survive an engine restart",
            )

            scenario.bus.inject(chatEvent(scenario.human, joined.group, joined.routingId, "after the restart"))
            scenario.awaitUntil(description = "restarted client received the message") {
                restarted.messageTexts().contains("after the restart")
            }
        }
    }
}
