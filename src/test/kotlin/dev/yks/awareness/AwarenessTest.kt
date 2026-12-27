package dev.yks.awareness

import dev.yks.BinaryEncoder
import dev.yks.YDoc
import dev.yks.YValue
import dev.yks.YksDecodingException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal class AwarenessTest {
    @Test
    fun encodingPairsEachStateWithItsOwnClockDuringAConcurrentEdit() {
        val readingClients = CountDownLatch(1)
        val edited = CountDownLatch(1)
        val clients = object : AbstractList<Long>() {
            override val size = 1
            override fun get(index: Int): Long {
                readingClients.countDown()
                check(edited.await(5, TimeUnit.SECONDS))
                return 1L
            }
        }
        val before = state("before")
        val after = state("after")
        awareness(1, MutableClock(0)).use { source ->
            source.setLocalState(before)
            val pool = Executors.newSingleThreadExecutor()
            val update = try {
                val pending = pool.submit<ByteArray> { source.encodeUpdate(clients) }
                assertTrue(readingClients.await(5, TimeUnit.SECONDS))
                source.setLocalState(after)
                edited.countDown()
                pending.get(5, TimeUnit.SECONDS)
            } finally {
                edited.countDown()
                pool.shutdownNow()
            }
            awareness(2, MutableClock(0)).use { target ->
                target.applyUpdate(update, ProviderOrigin)
                val clock = target.getMeta().getValue(1).clock
                assertEquals(mapOf(1L to before, 2L to after).getValue(clock), target.getStates()[1])
                target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
                assertEquals(after, target.getStates()[1])
            }
        }
    }

    @Test
    fun explicitAwarenessStatesCanStillProjectOrRemoveAClient() {
        awareness(1, MutableClock(0)).use { source ->
            source.setLocalState(state("private"))
            awareness(2, MutableClock(0)).use { target ->
                val projected = encodeAwarenessUpdate(source, states = mapOf(1L to state("public")))
                target.applyUpdate(projected, ProviderOrigin)
                assertEquals(state("public"), target.getStates()[1])
                target.applyUpdate(encodeAwarenessUpdate(source, states = emptyMap()), ProviderOrigin)
                assertFalse(1L in target.getStates())
                assertEquals(state("private"), source.getLocalState())
            }
        }
    }

    @Test
    fun scheduledMaintenanceSurvivesAThrowingUpdateListener() {
        val now = AtomicLong(0)
        val firstHeartbeat = CountDownLatch(1)
        val nextHeartbeat = CountDownLatch(1)
        val timeout = CountDownLatch(1)
        val options = AwarenessOptions(clock = AwarenessClock(now::get), checkIntervalMillis = 10)
        Awareness(YDoc(clientId = 1), options).use { target ->
            awareness(2, MutableClock(0)).use { source ->
                source.setLocalState(state("remote"))
                target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
            }
            target.onUpdate { event ->
                if (1L in event.changes.updated) {
                    if (firstHeartbeat.count > 0) {
                        firstHeartbeat.countDown()
                        error("first heartbeat failed")
                    }
                    nextHeartbeat.countDown()
                }
                if (2L in event.changes.removed) timeout.countDown()
            }
            now.set(15_000)
            assertTrue(firstHeartbeat.await(5, TimeUnit.SECONDS))
            now.set(30_000)
            assertTrue(nextHeartbeat.await(5, TimeUnit.SECONDS))
            assertTrue(timeout.await(5, TimeUnit.SECONDS))
            assertFalse(2L in target.getStates())
        }
    }

    @Test
    fun concurrentFieldEditsPreserveEveryIndependentAdditionAndRemoval() {
        val fields = (0 until 8).map { "field-$it" }
        val value = YValue.Bool(true)
        val initial = AwarenessState(fields.associate { "old-$it" to value })
        val expected = AwarenessState(fields.associateWith { value })
        val start = CyclicBarrier(fields.size)
        val pool = Executors.newFixedThreadPool(fields.size)
        awareness(1, MutableClock(0)).use { awareness ->
            try {
                repeat(20) {
                    awareness.setLocalState(initial)
                    val edits = fields.map { field ->
                        pool.submit {
                            start.await(5, TimeUnit.SECONDS)
                            awareness.setLocalStateField(field, value)
                            awareness.removeLocalStateField("old-$field")
                        }
                    }
                    edits.forEach { it.get(10, TimeUnit.SECONDS) }
                    assertEquals(expected, awareness.getLocalState())
                }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun localStateUsesTypedChangeAndHeartbeatUpdateSemantics() {
        val clock = MutableClock(1_000)
        val awareness = awareness(1, clock)
        val changes = mutableListOf<AwarenessEvent>()
        val updates = mutableListOf<AwarenessEvent>()
        awareness.onChange(changes::add)
        awareness.onUpdate(updates::add)

        assertEquals(AwarenessState.EMPTY, awareness.getLocalState())
        assertEquals(0L, awareness.getMeta().getValue(1).clock)

        awareness.setLocalState(AwarenessState.EMPTY)
        assertTrue(changes.isEmpty())
        assertEquals(AwarenessClientChanges(updated = listOf(1)), updates.single().changes)

        val state = state("Ada")
        awareness.setLocalState(state)
        assertEquals(AwarenessClientChanges(updated = listOf(1)), changes.single().changes)
        assertEquals(2L, awareness.getMeta().getValue(1).clock)

        awareness.setLocalState(null)
        assertNull(awareness.getLocalState())
        assertEquals(AwarenessClientChanges(removed = listOf(1)), changes.last().changes)
        assertEquals(3L, awareness.getMeta().getValue(1).clock)
        awareness.close()
    }

    @Test
    fun remoteClockOrderingMatchesYProtocolsIncludingLocalRemovalDefense() {
        val source = awareness(1, MutableClock(100))
        val target = awareness(2, MutableClock(200))
        val changes = mutableListOf<AwarenessEvent>()
        val updates = mutableListOf<AwarenessEvent>()
        target.onChange(changes::add)
        target.onUpdate(updates::add)

        source.setLocalState(state("Ada"))
        val first = source.encodeUpdate()
        target.applyUpdate(first, ProviderOrigin)
        assertEquals(state("Ada"), target.getStates()[1])
        assertEquals(AwarenessClientChanges(added = listOf(1)), changes.single().changes)

        target.applyUpdate(first, ProviderOrigin)
        assertEquals(1, changes.size)
        assertEquals(1, updates.size)

        source.setLocalState(state("Ada"))
        target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
        assertEquals(1, changes.size)
        assertEquals(AwarenessClientChanges(updated = listOf(1)), updates.last().changes)

        source.setLocalState(null)
        target.applyUpdate(source.encodeUpdate(listOf(1)), ProviderOrigin)
        assertFalse(1L in target.getStates())
        assertEquals(AwarenessClientChanges(removed = listOf(1)), changes.last().changes)

        val localRemoval = BinaryEncoder().apply {
            writeVarUInt(1)
            writeVarUInt(2)
            writeVarUInt(target.getMeta().getValue(2).clock)
            writeString("null")
        }.toByteArray()
        target.applyUpdate(localRemoval, ProviderOrigin)
        assertEquals(AwarenessState.EMPTY, target.getLocalState())
        assertEquals(1L, target.getMeta().getValue(2).clock)
        assertEquals(AwarenessClientChanges(removed = listOf(2)), changes.last().changes)

        source.close()
        target.close()
    }

    @Test
    fun timeoutAndHeartbeatUseTheUpstreamThirtySecondContract() {
        val clock = MutableClock(0)
        val source = awareness(1, clock)
        val target = awareness(2, clock)
        source.setLocalState(state("remote"))
        target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
        val changes = mutableListOf<AwarenessEvent>()
        val updates = mutableListOf<AwarenessEvent>()
        target.onChange(changes::add)
        target.onUpdate(updates::add)

        clock.now = 15_000
        target.runMaintenance()
        assertEquals(1L, target.getMeta().getValue(2).clock)
        assertEquals(AwarenessClientChanges(updated = listOf(2)), updates.single().changes)
        assertTrue(1L in target.getStates())

        clock.now = 30_000
        target.runMaintenance()
        assertFalse(1L in target.getStates())
        assertEquals(AwarenessOrigin.Timeout, changes.single().origin)
        assertEquals(AwarenessClientChanges(removed = listOf(1)), changes.single().changes)

        source.close()
        target.close()
    }

    @Test
    fun modifyUpdatePreservesClientAndClockWhileChangingTypedState() {
        val source = awareness(3, MutableClock(0))
        source.setLocalState(state("before"))

        val modified = modifyAwarenessUpdate(source.encodeUpdate()) { current ->
            current?.withField("name", YValue.StringValue("after"))
        }
        val target = awareness(4, MutableClock(0))
        target.applyUpdate(modified, ProviderOrigin)

        assertEquals(YValue.StringValue("after"), target.getStates().getValue(3)["name"])
        assertEquals(1L, target.getMeta().getValue(3).clock)
        source.close()
        target.close()
    }

    @Test
    fun malformedUpdatesAreRejectedBeforeAnyStateMutation() {
        val target = awareness(5, MutableClock(0))
        val malformed = BinaryEncoder().apply {
            writeVarUInt(2)
            writeVarUInt(7)
            writeVarUInt(1)
            writeString("{\"name\":\"Ada\"}")
        }.toByteArray()

        assertFailsWith<YksDecodingException> {
            target.applyUpdate(malformed, ProviderOrigin)
        }
        assertEquals(setOf(5L), target.getStates().keys)
        target.close()
    }

    @Test
    fun awarenessStateRejectsNonJsonYValues() {
        assertFailsWith<IllegalArgumentException> {
            AwarenessState("binary" to YValue.BinaryValue(byteArrayOf(1)))
        }
        assertFailsWith<IllegalArgumentException> {
            AwarenessState("undefined" to YValue.Undefined)
        }
    }

    @Test
    fun changeListenerFailureDoesNotPreventSendingAnUpdate() {
        awareness(1, MutableClock(0)).use { source ->
            awareness(2, MutableClock(0)).use { target ->
                val failure = IllegalStateException("change")
                val subscription = source.onChange { throw failure }
                source.onUpdate {
                    if (1L in it.changes.updated) target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
                }

                val thrown = assertFailsWith<IllegalStateException> { source.setLocalState(state("Ada")) }
                subscription.close()
                assertSame(failure, thrown)
                assertEquals(state("Ada"), target.getStates()[1])
            }
        }
    }

    @Test
    fun destroySendsOfflineEvenIfDestroyAndChangeListenersThrow() {
        val source = awareness(1, MutableClock(0))
        source.setLocalState(state("Ada"))
        awareness(2, MutableClock(0)).use { target ->
            target.applyUpdate(source.encodeUpdate(), ProviderOrigin)
            val failure = IllegalStateException("destroy")
            source.onDestroy { throw failure }
            source.onChange { error("change") }
            source.onUpdate { target.applyUpdate(source.encodeUpdate(it.changes.removed), ProviderOrigin) }

            val thrown = assertFailsWith<IllegalStateException> { source.doc.destroy() }
            assertSame(failure, thrown)
            assertEquals("change", thrown.suppressed.single().message)
            assertNull(source.getLocalState())
            assertFalse(1L in target.getStates())
            source.close()
        }
    }

    @Test
    fun destroyingTheDocumentDestroysAwarenessAndEmitsTheOfflineUpdate() {
        val doc = YDoc(clientId = 8)
        val awareness = Awareness(doc, AwarenessOptions(autoStart = false))
        val order = mutableListOf<String>()
        awareness.onDestroy { order.add("destroy") }
        awareness.onUpdate { event ->
            if (event.changes.removed == listOf(8L)) order.add("offline")
        }

        doc.destroy()

        assertEquals(listOf("destroy", "offline"), order)
        assertFailsWith<IllegalStateException> { awareness.setLocalState(AwarenessState.EMPTY) }
    }

    private fun awareness(clientId: Long, clock: MutableClock): Awareness = Awareness(
        YDoc(clientId = clientId),
        AwarenessOptions(clock = clock, autoStart = false),
    )

    private fun state(name: String): AwarenessState = AwarenessState(
        "name" to YValue.StringValue(name),
        "cursor" to YValue.ListValue(listOf(YValue.LongNumber(1), YValue.LongNumber(2))),
        "active" to YValue.Bool(true),
    )

    private class MutableClock(var now: Long) : AwarenessClock {
        override fun nowMillis(): Long = now
    }

    private data object ProviderOrigin : AwarenessOrigin
}
