package com.music.bitchord

import android.content.Context
import android.content.ContextWrapper
import com.music.bitchord.playback.smart.AutomixModels
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies [AutomixModels.install] handles unattached Service contexts safely.
 *
 * Regression guard for the v1.0.12/v1.0.13 launch crash where [com.music.bitchord.playback.smart.TrackAnalyzer]
 * (a field initializer on PlaybackService) ran before Service.attachBaseContext(),
 * causing `context.applicationContext` to throw NullPointerException.
 */
class AutomixModelsTest {

    @Test
    fun `install tolerates unattached ContextWrapper throwing on getApplicationContext`() {
        val unattachedService = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context {
                throw NullPointerException("Attempt to invoke virtual method on a null object reference")
            }
        }

        AutomixModels.install(unattachedService)
        assertEquals(AutomixModels.State.Missing, AutomixModels.state.value)
    }

    @Test
    fun `install tolerates unattached ContextWrapper with null base context`() {
        val unattachedService = object : ContextWrapper(null) {}

        AutomixModels.install(unattachedService)
        assertEquals(AutomixModels.State.Missing, AutomixModels.state.value)
    }
}
