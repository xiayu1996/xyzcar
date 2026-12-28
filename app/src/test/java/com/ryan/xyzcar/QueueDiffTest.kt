package com.ryan.xyzcar

import com.ryan.xyzcar.data.CloudQueue
import com.ryan.xyzcar.data.QueueDiff
import com.ryan.xyzcar.data.QueueOp
import com.ryan.xyzcar.data.QueuePatchResult
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueDiffTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun diffRoundTripsForRandomLists() {
        val rnd = Random(20261228)
        repeat(3000) {
            val pool = (0 until rnd.nextInt(0, 14)).map { "e$it" }
            val old = pool.shuffled(rnd).take(rnd.nextInt(0, pool.size + 1))
            val new = pool.shuffled(rnd).take(rnd.nextInt(0, pool.size + 1))
            assertEquals(new, QueueDiff.apply(old, QueueDiff.diff(old, new)))
        }
    }

    @Test fun moveToTopTouchesOnlyThatItem() {
        assertEquals(
            listOf(QueueOp(false, "c", 2), QueueOp(true, "c", 0)),
            QueueDiff.diff(listOf("a", "b", "c", "d"), listOf("c", "a", "b", "d")),
        )
        assertTrue(QueueDiff.diff(listOf("a", "b"), listOf("a", "b")).isEmpty())
    }

    @Test fun malformedQueueIsAnErrorNotEmpty() {
        assertEquals(CloudQueue("s", emptyList()), XyzParser.parseCloudQueue(obj("""{"sha":"s","list":[]}""")))
        assertEquals(listOf("a", "b"), XyzParser.parseCloudQueue(obj("""{"sha":"s","list":["a","b","a"]}""")).eids)
        for (bad in listOf("""{}""", """{"sha":"s"}""", """{"list":["a"]}""", """{"sha":"s","list":[{"eid":"a"}]}""")) {
            assertThrows(ResponseFormatException::class.java) { XyzParser.parseCloudQueue(obj(bad)) }
        }
        assertThrows(ResponseFormatException::class.java) { XyzParser.parseCloudQueue(null) }
    }

    @Test fun patchResultKinds() {
        assertEquals(QueuePatchResult.Accepted("n"), XyzParser.parseQueuePatch(obj("""{"id":"1","sha":"n"}""")))
        assertEquals(QueuePatchResult.Merged, XyzParser.parseQueuePatch(obj("""{"id":"1","sha":"n","patch":{"base":"b","ops":[]}}""")))
        assertEquals(QueuePatchResult.Rejected(CloudQueue("n", listOf("a"))), XyzParser.parseQueuePatch(obj("""{"sha":"n","list":["a"]}""")))
        assertThrows(ResponseFormatException::class.java) { XyzParser.parseQueuePatch(obj("{}")) }
    }
}
