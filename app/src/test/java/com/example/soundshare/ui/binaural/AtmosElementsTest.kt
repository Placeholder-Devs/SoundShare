package com.example.soundshare.ui.binaural

import org.junit.Assert.assertEquals
import org.junit.Test

class AtmosElementsTest {

    private val bed = AtmosObjectState(objectId = 1, x = 0f, y = 0f, z = 0f, kind = AtmosElementKind.BED)
    private val static = AtmosObjectState(objectId = 2, x = 0.3f, y = 0.4f, z = 0.5f, kind = AtmosElementKind.STATIC_OBJECT)
    private val moving = AtmosObjectState(objectId = 3, x = 0.8f, y = 0.9f, z = 0.2f)
    private val idle = AtmosObjectState(objectId = 4, x = 0f, y = 0f, z = 0f)
    private val inactive = AtmosObjectState(objectId = 5, x = 0.5f, y = 0.5f, z = 0f, active = false)
    private val all = listOf(bed, static, moving, idle, inactive)

    @Test
    fun bedIsVisibleUntilMuteBedThenOnlyObjectsRemain() {
        assertEquals(listOf(bed, static, moving, idle), all.visibleAtmosElements(muteBedActive = false))
        assertEquals(listOf(static, moving, idle), all.visibleAtmosElements(muteBedActive = true))
    }

    @Test
    fun countsSplitActiveElementsByDolbyCategory() {
        assertEquals(AtmosElementCounts(objects = 2, staticObjects = 1, bed = 1), all.atmosElementCounts())
    }

    @Test
    fun glyphFollowsCategoryAndIdleParking() {
        assertEquals(AtmosGlyph.BED, bed.glyph())
        assertEquals(AtmosGlyph.STATIC_OBJECT, static.glyph())
        assertEquals(AtmosGlyph.OBJECT, moving.glyph())
        assertEquals(AtmosGlyph.IDLE_OBJECT, idle.glyph())
    }
}
