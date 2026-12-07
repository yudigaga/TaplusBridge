package io.github.yudigaga.taplusbridge.ui

import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ResultWindowPreviewInteractionAndroidTest {
    @Test fun activeContactsKeepPreviewUntilThreeSecondsAfterTheLastRelease() {
        val preview = ResultWindowPreviewInteraction()
        preview.contactStarted()
        preview.adjusted()
        advance(4_000)
        assertTrue(preview.visible)

        preview.contactStarted()
        preview.adjusted()
        preview.contactEnded()
        advance(4_000)
        assertTrue(preview.visible)

        preview.contactEnded()
        advance(2_999)
        assertTrue(preview.visible)
        advance(1)
        assertFalse(preview.visible)
    }

    @Test fun renewedDragCancelsTheEarlierDeadlineAndShowsAgainAfterHiding() {
        val preview = ResultWindowPreviewInteraction()
        preview.contactStarted()
        preview.adjusted()
        preview.contactEnded()
        advance(2_000)

        preview.contactStarted()
        advance(1_001)
        assertTrue(preview.visible)
        preview.adjusted()
        preview.contactEnded()
        advance(2_999)
        assertTrue(preview.visible)
        advance(1)
        assertFalse(preview.visible)

        preview.contactStarted()
        preview.adjusted()
        assertTrue(preview.visible)
        preview.contactEnded()
        preview.clear()
    }

    @Test fun clearingCancelsTheDeadlineAndUntouchedAdjustmentsResetIt() {
        val preview = ResultWindowPreviewInteraction()
        preview.adjusted()
        advance(2_000)
        preview.clear()
        assertFalse(preview.visible)

        preview.adjusted()
        advance(1_500)
        preview.adjusted()
        advance(2_999)
        assertTrue(preview.visible)
        advance(1)
        assertFalse(preview.visible)
    }

    private fun advance(milliseconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))
    }
}
