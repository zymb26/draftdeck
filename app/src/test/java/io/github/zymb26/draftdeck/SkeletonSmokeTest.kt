package io.github.zymb26.draftdeck

import org.junit.Assert.assertEquals
import org.junit.Test

class SkeletonSmokeTest {
    @Test
    fun applicationIdMatchesSpec() {
        assertEquals("io.github.zymb26.draftdeck", BuildConfig.APPLICATION_ID)
    }
}
