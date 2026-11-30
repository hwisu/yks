package dev.yks

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

internal class GarbageCollectionDeleteSetTest {
    @Test
    fun locallyCollectedNestedTypeEncodesTheStateUpstreamEncodes() {
        val doc = YDoc(clientId = 1)
        val root = doc.getMap("m")
        doc.transact {
            val nested = doc.createMap()
            root.set("k", nested)
            nested.set("a", 1)
            nested.set("b", 2)
            nested.set("c", 3)
        }
        root.delete("k")

        // Yjs 13.6.33 for the same edits: the deleted type as an item, its three entries as one GC.
        val upstream = hex("010201002101016d016b0100030101010004")
        assertContentEquals(upstream, encodeStateAsUpdate(doc))
        assertContentEquals(upstream, convertUpdateFormatV2ToV1(encodeStateAsUpdateV2(doc)))
        val peer = YDoc(clientId = 2)
        applyUpdate(peer, encodeStateAsUpdate(doc))
        assertEquals(0, peer.getMap("m").size)
        assertContentEquals(doc.encodeStateVector(), peer.encodeStateVector())
    }

    @Test
    fun childrenWrittenUnderATypeNameByEarlierReleasesLoadAsGc() {
        // States encoded by 0.2.18 after collecting a nested type, and what Yjs encodes for them.
        val states = mapOf(
            "map values" to (
                "010401002101016d016b012101165f5f796b735f796a735f6e65737465645f5f3a313a300161012101165f5f796b73" +
                    "5f796a735f6e65737465645f5f3a313a300162012101165f5f796b735f796a735f6e65737465645f5f3a313a3001" +
                    "63010101010004" to "010201002101016d016b0100030101010004"
                ),
            "sibling chain" to (
                "010201002101016d016b010101165f5f796b735f796a735f6e65737465645f5f3a313a30040101010005" to
                    "010201002101016d016b0100040101010005"
                ),
            "xml element" to (
                "010501002101016d016b012101165f5f796b735f796a735f6e65737465645f5f3a313a300161010101165f5f796b73" +
                    "5f796a735f6e65737465645f5f3a313a30010101165f5f796b735f796a735f6e65737465645f5f3a313a32028101" +
                    "02010101010006" to "010201002101016d016b0100050101010006"
                ),
            "child of a second client" to (
                "020202002101165f5f796b735f796a735f6e65737465645f5f3a313a3001620128000100046c617465017d03020100" +
                    "2101016d016b012101165f5f796b735f796a735f6e65737465645f5f3a313a30016101020201000101010002" to
                    "0201020000020201002101016d016b010001020201000201010002"
                ),
        )
        for ((name, state) in states) {
            val (written, upstream) = state
            for (gc in listOf(true, false)) {
                val doc = YDoc(clientId = 9, gc = gc)
                applyUpdate(doc, hex(written))
                val encoded = encodeStateAsUpdate(doc)
                assertFalse(encoded.namesAnInternalType(), "$name gc=$gc")
                assertFalse(encodeStateAsUpdateV2(doc).namesAnInternalType(), "$name gc=$gc")
                assertEquals(describeClocks(hex(upstream)), describeClocks(encoded), "$name gc=$gc")
                assertEquals(0, doc.getMap("m").size)
            }
        }
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }

    @Test
    fun deleteSetConstructorInputsAndPublicViewsCannotCorruptNormalizedState() {
        val sourceRanges = mutableListOf(DeleteRange(5, 1), DeleteRange(0, 2))
        val source = mutableMapOf<Long, List<DeleteRange>>(1L to sourceRanges)
        val deleteSet = DeleteSet(source)

        sourceRanges.clear()
        source.clear()
        @Suppress("UNCHECKED_CAST")
        (deleteSet.clients as MutableMap<Long, List<DeleteRange>>).clear()

        assertEquals(listOf(DeleteRange(0, 2), DeleteRange(5, 1)), deleteSet.rangesFor(1))
        assertTrue(deleteSet.contains(Id(1, 5)))
    }

    @Test
    fun automaticGcRunsAfterTransactionObserversAndBeforeCleanupObservers() {
        val doc = YDoc(clientId = 1, gc = true)
        val text = doc.getText("body")
        text.insert(0, "x")
        val phases = mutableListOf<String>()

        doc.observeAfterTransactions { event ->
            if (!event.deleteSet.isEmpty) {
                phases.add("after")
                assertIs<ContentString>(doc.store.getItem(Id(1, 0)).content)
            }
        }
        doc.observeAfterTransactionCleanup { event ->
            if (!event.deleteSet.isEmpty) {
                phases.add("cleanup")
                assertIs<ContentDeleted>(doc.store.getItem(Id(1, 0)).content)
            }
        }

        text.delete(0, 1)

        assertEquals(listOf("after", "cleanup"), phases)
        assertIs<ContentDeleted>(doc.store.getItem(Id(1, 0)).content)
    }

    @Test
    fun automaticGcRespectsGcFilterAndKeep() {
        val filtered = YDoc(clientId = 1, gc = true, gcFilter = { false })
        filtered.getText("body").apply {
            insert(0, "f")
            delete(0, 1)
        }
        assertIs<ContentString>(filtered.store.getItem(Id(1, 0)).content)

        val kept = YDoc(clientId = 2, gc = true)
        val keptText = kept.getText("body")
        keptText.insert(0, "k")
        keepItem(kept, kept.store.getItem(Id(2, 0)))
        keptText.delete(0, 1)

        assertIs<ContentString>(kept.store.getItem(Id(2, 0)).content)
    }

    @Test
    fun gcDoesNotDestroyTheTransactionUpdateNeededByRelays() {
        val source = YDoc(clientId = 1, gc = true)
        val updates = mutableListOf<ByteArray>()
        source.observeUpdates { update, _ -> updates.add(update) }

        source.transact {
            source.getText("body").apply {
                insert(0, "x")
                delete(0, 1)
            }
        }

        val update = updates.single()
        val target = YDoc(clientId = 2, gc = true)
        target.applyUpdate(update)

        assertEquals("", target.getText("body").toString())
        assertEquals(source.stateVector(), target.stateVector())
        assertTrue(target.deleteSet().contains(Id(1, 0)))
        assertIs<ContentDeleted>(target.store.getItem(Id(1, 0)).content)
    }

    @Test
    fun idSetIterationVisitsLargeRangeStructsOnceInsteadOfEnumeratingClocks() {
        val length = (1L shl 32) + 1
        val update = BinaryEncoder().apply {
            writeVarUInt(1) // clients
            writeVarUInt(1) // structs
            writeVarUInt(1) // client
            writeVarUInt(0) // clock
            writeByte(structGCRefNumber)
            writeVarUInt(length)
            writeVarUInt(0) // delete-set clients
        }.toByteArray()
        val doc = YDoc(clientId = 2, gc = false)
        doc.applyUpdate(update)
        val selected = createIdSet().also { it.add(1, 0, length) }
        val visited = mutableListOf<Pair<Id, Long>>()

        iterateStructsByIdSet(doc, selected) { struct, _, coveredLength ->
            visited.add(struct.id to coveredLength)
        }

        assertEquals(listOf(Id(1, 0) to length), visited)
    }

    @Test
    fun deleteSetPublicHelpersNormalizeCompareMergeAndIterate() {
        val left = createDeleteSet().also {
            it.add(Id(1, 0), 2)
            it.add(Id(1, 4), 1)
        }
        val right = createDeleteSet().also {
            it.add(Id(1, 2), 2)
            it.add(Id(2, 1), 1)
        }
        val merged = mergeDeleteSets(listOf(left, right))
        val expected = createDeleteSet().also {
            it.add(Id(1, 0), 5)
            it.add(Id(2, 1), 1)
        }

        assertTrue(equalDeleteSets(expected, merged))
        assertEquals(5L, merged.clients.getValue(1).single().len)
        assertTrue(isDeleted(merged, Id(1, 3)))
        assertTrue(isDeleted(merged, 2, 1))
        assertFalse(isDeleted(merged, Id(2, 2)))

        val doc = YDoc(clientId = 7, gc = false)
        val text = doc.getText("body")
        text.insert(0, "abc")
        text.delete(1, 2)
        val fromStore = createDeleteSetFromStructStore(doc.store)
        val visited = mutableListOf<Id>()

        doc.transact(block = { transaction: YTransaction ->
            iterateDeletedStructs(transaction, fromStore) { struct -> visited.add(struct.id) }
        })

        assertEquals(listOf(Id(7, 1)), visited)
        assertTrue(equalDeleteSets(doc.deleteSet(), fromStore))
    }
}
