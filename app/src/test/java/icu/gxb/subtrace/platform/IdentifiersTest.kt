package icu.gxb.subtrace.platform

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentifiersTest {
    @Test fun newlyGeneratedIdentitiesAreUniqueFullTimeOrderedUuids() {
        val labels = List(100) { newId() }
        val ids = labels.map(UUID::fromString)
        assertEquals(100, ids.toSet().size)
        assertTrue(ids.all { it.version() == 7 && it.variant() == 2 })
        assertEquals(labels, ids.map(UUID::toString))
    }
}
