package dev.yks

import kotlin.test.assertContentEquals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal class RelativePositionTest {
    @Test
    fun snapshotRenderersRetainCursorOffsetsInsideDeletedNodes() {
        val doc = YDoc(clientId = 1, gc = false)
        val root = doc.getArray("nodes")
        val child = YText()
        root.push(child)
        child.insert(0, "abc")
        val renderer = createSnapshotRenderer(snapshot(doc))
        val positions = (-1..1).map { assoc -> createRelativePositionFromTypeIndex(child, 1, assoc) }
        root.delete(0, 1)

        positions.forEach { position ->
            assertEquals(0, createAbsolutePositionFromRelativePosition(position, doc)?.index)
            val rendered = assertNotNull(createAbsolutePositionFromRelativePosition(position, doc, renderer = renderer))
            assertEquals(child, rendered.type)
            assertEquals(1, rendered.index)
            assertEquals(position.assoc, rendered.assoc)
        }
    }

    @Test
    fun relativePositionRoundTripsAcrossUpstreamFragmentedInsertCases() {
        val cases = listOf<(YText) -> Unit>(
            { text ->
                text.insert(0, "1")
                text.insert(0, "abc")
                text.insert(0, "z")
                text.insert(0, "y")
                text.insert(0, "x")
            },
            { text -> text.insert(0, "abc") },
            { text ->
                text.insert(0, "abc")
                text.insert(0, "1")
                text.insert(0, "xyz")
            },
            { text -> text.insert(0, "1") },
            { text ->
                text.insert(0, "2")
                text.insert(0, "1")
            },
            { _ -> },
        )

        cases.forEachIndexed { caseIndex, buildText ->
            val doc = YDoc(clientId = caseIndex + 1L)
            val text = doc.getText("")
            buildText(text)

            for (index in 0 until text.length) {
                for (assoc in -1..1) {
                    val position = createRelativePositionFromTypeIndex(text, index, assoc)
                    val decoded = decodeRelativePosition(encodeRelativePosition(position))
                    val absolute = assertNotNull(createAbsolutePositionFromRelativePosition(decoded, doc))

                    assertEquals(index, absolute.index, "case=$caseIndex index=$index assoc=$assoc")
                    assertEquals(assoc, absolute.assoc, "case=$caseIndex index=$index assoc=$assoc")
                }
            }
        }
    }

    @Test
    fun relativePositionTracksInsertionBeforeAnchor() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "12")

        val rightAssociated = createRelativePositionFromTypeIndex(text, 1, assoc = 0)
        val leftAssociated = createRelativePositionFromTypeIndex(text, 1, assoc = -1)

        text.insert(1, "x")

        assertEquals(2, createAbsolutePositionFromRelativePosition(rightAssociated, doc)?.index)
        assertEquals(1, createAbsolutePositionFromRelativePosition(leftAssociated, doc)?.index)
    }

    @Test
    fun relativePositionCreatedAfterDeletionAnchorsToVisibleContent() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "abc")
        text.delete(0)

        val rightAssociated = createRelativePositionFromTypeIndex(text, 0, assoc = 0)
        val leftAssociated = createRelativePositionFromTypeIndex(text, 0, assoc = -1)

        text.insert(0, "x")

        assertEquals("xbc", text.toString())
        assertEquals(1, createAbsolutePositionFromRelativePosition(rightAssociated, doc)?.index)
        assertEquals(0, createAbsolutePositionFromRelativePosition(leftAssociated, doc)?.index)
    }

    @Test
    fun relativePositionResolvesInsideGarbageCollectedPackedDeleteRange() {
        val doc = YDoc(clientId = 1, gc = true)
        val text = doc.getText("text")
        text.insert(0, "ab")
        val anchoredInsideFutureRange = createRelativePositionFromTypeIndex(text, 1)

        text.delete(0, 2)

        assertEquals(listOf(Id(1, 0) to 2L), doc.store.clients.getValue(1).map { item -> item.id to item.length })
        assertEquals(0, createAbsolutePositionFromRelativePosition(anchoredInsideFutureRange, doc)?.index)
    }

    @Test
    fun endpointRelativePositionsResolveToBeginningAndEnd() {
        val doc = YDoc(clientId = 1)
        val array = doc.getArray("items")
        array.push(listOf("a", "b"))

        val beginning = createRelativePositionFromTypeIndex(array, 0, assoc = -1)
        val end = createRelativePositionFromTypeIndex(array, 2)

        assertEquals(0, createAbsolutePositionFromRelativePosition(beginning, doc)?.index)
        assertEquals(2, createAbsolutePositionFromRelativePosition(end, doc)?.index)
    }

    @Test
    fun relativePositionBinaryAndJsonRoundTrip() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "abc")
        val original = createRelativePositionFromTypeIndex(text, 2, assoc = -1)

        val decoded = decodeRelativePosition(encodeRelativePosition(original))
        val fromJson = createRelativePositionFromJSON(relativePositionToJSON(original))

        assertTrue(compareRelativePositions(original, fromJson))
        assertEquals(original.item, decoded.item)
        assertEquals(original.assoc, decoded.assoc)
        assertEquals(2, assertNotNull(createAbsolutePositionFromRelativePosition(decoded, doc)).index)
    }

    @Test
    fun relativePositionAssocUsesUpstreamLib0SignedVarInt() {
        val position = RelativePosition(tname = "relative", assoc = -1)
        val upstreamBytes = byteArrayOf(
            0x01,
            0x08,
            'r'.code.toByte(),
            'e'.code.toByte(),
            'l'.code.toByte(),
            'a'.code.toByte(),
            't'.code.toByte(),
            'i'.code.toByte(),
            'v'.code.toByte(),
            'e'.code.toByte(),
            0x41,
        )

        assertContentEquals(upstreamBytes, encodeRelativePosition(position))
        assertEquals(position, decodeRelativePosition(upstreamBytes))
    }

    @Test
    fun relativePositionHelpersHonorRendererContentLength() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "abc")
        val renderer = object : BaseRenderer() {
            override val attributed: IdSet = createIdSet().also { it.add(1, 0, 1) }

            override fun contentLength(item: ItemStruct): Long =
                if (item.id == Id(1, 0)) 0 else super.contentLength(item)
        }

        val renderedStart = createRelativePositionFromTypeIndex(text, 0, renderer = renderer)
        val renderedEnd = createRelativePositionFromTypeIndex(text, 2, renderer = renderer)
        val beyondEnd = createRelativePositionFromTypeIndex(text, 3, renderer = renderer)
        val beyondLeftAssociated = createRelativePositionFromTypeIndex(text, 3, assoc = -1, renderer = renderer)

        assertEquals(Id(1, 1), renderedStart.item)
        assertEquals(0, createAbsolutePositionFromRelativePosition(renderedStart, doc, renderer = renderer)?.index)
        assertEquals(1, createAbsolutePositionFromRelativePosition(renderedStart, doc)?.index)
        assertEquals(null, renderedEnd.item)
        assertEquals(2, createAbsolutePositionFromRelativePosition(renderedEnd, doc, renderer = renderer)?.index)
        assertEquals(null, beyondEnd.item)
        assertEquals(2, createAbsolutePositionFromRelativePosition(beyondEnd, doc, renderer = renderer)?.index)
        assertEquals(Id(1, 2), beyondLeftAssociated.item)
        assertEquals(2, createAbsolutePositionFromRelativePosition(beyondLeftAssociated, doc, renderer = renderer)?.index)
    }

    @Test
    fun relativePositionJsonMirrorsUpstreamNullAndEmptyRootShape() {
        val empty = createRelativePositionFromJSON(emptyMap())
        val emptyRootEndpoint = RelativePosition(tname = "")

        assertEquals(RelativePosition(), empty)
        assertEquals(mapOf("assoc" to 0), relativePositionToJSON(empty))
        assertEquals(mapOf("assoc" to 0), relativePositionToJSON(emptyRootEndpoint))
        assertEquals(
            RelativePosition(tname = "", assoc = -1),
            createRelativePositionFromJSON(mapOf("tname" to "", "assoc" to -1)),
        )
    }

    @Test
    fun allNullRelativePositionFailsWhenResolvedOrEncoded() {
        val doc = YDoc(clientId = 1)
        val relativePosition = RelativePosition()

        assertFailsWith<IllegalStateException> {
            createAbsolutePositionFromRelativePosition(relativePosition, doc)
        }
        assertFailsWith<IllegalStateException> {
            encodeRelativePosition(relativePosition)
        }
    }

    @Test
    fun idAndRelativePositionLowLevelCodecsRoundTrip() {
        val idEncoder = BinaryEncoder()
        writeID(idEncoder, Id(7, 9))
        val idDecoder = BinaryDecoder(idEncoder.toByteArray())

        assertEquals(Id(7, 9), readID(idDecoder))
        assertFalse(idDecoder.hasRemaining())

        val relativePosition = RelativePosition(tname = "text", assoc = -1)
        val positionEncoder = BinaryEncoder()
        writeRelativePosition(positionEncoder, relativePosition)
        val positionDecoder = BinaryDecoder(positionEncoder.toByteArray())

        assertEquals(relativePosition, readRelativePosition(positionDecoder))
        assertFalse(positionDecoder.hasRemaining())

        val wrappedPositionEncoder = UpdateEncoderV2()
        writeRelativePosition(wrappedPositionEncoder, relativePosition)

        assertEquals(relativePosition, readRelativePosition(UpdateDecoderV2(wrappedPositionEncoder.toByteArray())))

        val legacyEncoder = BinaryEncoder()
        legacyEncoder.writeVarUInt(1)
        legacyEncoder.writeString("legacy")

        assertEquals(RelativePosition(tname = "legacy"), readRelativePosition(BinaryDecoder(legacyEncoder.toByteArray())))
    }

    @Test
    fun absoluteAndRelativePositionConstructorsMirrorUpstreamHelpers() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "ab")

        val absolute = createAbsolutePosition(text, 1, assoc = -1)
        val uncheckedAbsolute = createAbsolutePosition(text, -1, assoc = 1)
        val relative = createRelativePosition(text, Id(1, 0), assoc = -1)

        assertEquals(AbsolutePosition(text, 1, -1), absolute)
        assertEquals(AbsolutePosition(text, -1, 1), uncheckedAbsolute)
        assertEquals(RelativePosition(tname = "text", item = Id(1, 0), assoc = -1), relative)
        assertEquals(1, createAbsolutePositionFromRelativePosition(relative, doc)?.index)
    }

    @Test
    fun relativePositionCanFollowTextRestoredByUndo() {
        val doc = YDoc(clientId = 1)
        val text = doc.getText("text")
        text.insert(0, "hello world")
        val position = createRelativePositionFromTypeIndex(text, 1)
        val undoManager = UndoManager(text, UndoManagerOptions(captureTimeoutMillis = 0))

        text.delete(0, 6)

        assertEquals("world", text.toString())
        assertEquals(0, createAbsolutePositionFromRelativePosition(position, doc)?.index)

        undoManager.undo()

        assertEquals("hello world", text.toString())
        assertEquals(1, createAbsolutePositionFromRelativePosition(position, doc)?.index)
        assertEquals(
            6,
            createAbsolutePositionFromRelativePosition(position, doc, followUndoneDeletions = false)?.index,
        )

        val cloned = createDocFromUpdate(doc.encodeStateAsUpdate())
        assertEquals("hello world", cloned.getText("text").toString())
        assertEquals(6, createAbsolutePositionFromRelativePosition(position, cloned)?.index)
        assertEquals(
            6,
            createAbsolutePositionFromRelativePosition(position, cloned, followUndoneDeletions = false)?.index,
        )
    }

    @Test
    fun relativePositionResolvesInsideNestedText() {
        val doc = YDoc(clientId = 1)
        val root = doc.getArray("root")
        val nested = doc.createText()
        nested.insert(0, "abc")
        root.push(nested)
        val position = createRelativePositionFromTypeIndex(nested, 2)

        nested.insert(1, "x")

        assertEquals("axbc", nested.toString())
        assertEquals(3, createAbsolutePositionFromRelativePosition(position, doc)?.index)

        val cloned = createDocFromUpdate(doc.encodeStateAsUpdate())
        assertEquals("axbc", (cloned.getArray("root").get(0) as YText).toString())
        assertEquals(3, createAbsolutePositionFromRelativePosition(position, cloned)?.index)
    }

    @Test
    fun relativePositionTypeIdResolvesNestedTypeEndpoints() {
        val doc = YDoc(clientId = 1)
        val root = doc.getArray("root")
        val nested = doc.createText()
        nested.insert(0, "abc")
        root.push(nested)
        val typeId = decodeUpdate(doc.encodeStateAsUpdate()).structs.single {
            it.parent == "root" && it.parentSub == null
        }.id

        val beginning = RelativePosition(type = typeId, assoc = -1)
        val end = RelativePosition(type = typeId)
        val createdBeginning = createRelativePositionFromTypeIndex(nested, 0, assoc = -1)
        val createdEnd = createRelativePositionFromTypeIndex(nested, nested.length)

        assertEquals(0, createAbsolutePositionFromRelativePosition(beginning, doc)?.index)
        assertEquals(3, createAbsolutePositionFromRelativePosition(end, doc)?.index)
        assertEquals(typeId, createdBeginning.type)
        assertEquals(null, createdBeginning.tname)
        assertEquals(typeId, createdEnd.type)
        assertEquals(null, createdEnd.tname)

        val cloned = createDocFromUpdate(doc.encodeStateAsUpdate())
        assertEquals(0, createAbsolutePositionFromRelativePosition(beginning, cloned)?.index)
        assertEquals(3, createAbsolutePositionFromRelativePosition(end, cloned)?.index)
        assertEquals(0, createAbsolutePositionFromRelativePosition(createdBeginning, cloned)?.index)
        assertEquals(3, createAbsolutePositionFromRelativePosition(createdEnd, cloned)?.index)
    }

    @Test
    fun relativePositionFromNestedTypeIndexUsesTypeIdForItemAnchors() {
        val doc = YDoc(clientId = 1)
        val root = doc.getArray("root")
        val nested = doc.createText()
        nested.insert(0, "abc")
        root.push(nested)
        val typeId = decodeUpdate(doc.encodeStateAsUpdate()).structs.single {
            it.parent == "root" && it.parentSub == null
        }.id

        val position = createRelativePositionFromTypeIndex(nested, 1)
        val json = relativePositionToJSON(position)

        assertEquals(typeId, position.type)
        assertEquals(null, position.tname)
        assertNotNull(position.item)
        assertEquals(mapOf("client" to typeId.client, "clock" to typeId.clock), json["type"])
        assertFalse(json.containsKey("tname"))
        assertEquals(1, createAbsolutePositionFromRelativePosition(position, doc)?.index)
    }

    @Test
    fun relativePositionResolvesAgainstRemoteUnopenedRootWithoutGuessingItsType() {
        val source = YDoc(clientId = 1)
        val sourceText = source.getText("body")
        sourceText.insert(0, "abc")
        val position = createRelativePositionFromTypeIndex(sourceText, 1)
        val target = YDoc(clientId = 2)
        target.applyUpdate(source.encodeStateAsUpdate())

        val unopened = assertNotNull(target.getOrNull("body"))
        val absolute = assertNotNull(createAbsolutePositionFromRelativePosition(position, target))
        val unopenedPosition = createRelativePositionFromTypeIndex(unopened, 1)
        val unopenedAbsolute = assertNotNull(createAbsolutePositionFromRelativePosition(unopenedPosition, target))

        assertTrue(unopened is YUnopenedRoot)
        assertSame(unopened, absolute.type)
        assertEquals(1, absolute.index)
        assertEquals(0, absolute.assoc)
        assertSame(unopened, unopenedAbsolute.type)
        assertEquals(1, unopenedAbsolute.index)
    }
}
