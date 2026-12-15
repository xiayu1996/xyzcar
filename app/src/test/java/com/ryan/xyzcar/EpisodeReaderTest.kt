package com.ryan.xyzcar

import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.player.EpisodeReader
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class EpisodeReaderTest {
    @Test fun metadataChangesAreNeverHiddenByMatchingIdsOrProgressTicks() {
        val reader = EpisodeReader()
        repeat(100) { index ->
            val ep = Episode("e${index / 3}", "p", "title $index", shownotes = "文".repeat(index * 20))
            val raw = Json.encodeToString(Episode.serializer(), ep)
            val decoded = reader.decode(raw)
            assertEquals(ep, decoded)
            repeat(120) { assertSame(decoded, reader.decode(raw)) }
            assertSame(decoded, reader.decode(String(raw.toCharArray())))
            if (index % 3 == 0) {
                assertNull(reader.decode(null))
                assertNull(reader.decode("bad"))
                assertEquals(ep, reader.decode(raw))
            }
        }
    }
}
