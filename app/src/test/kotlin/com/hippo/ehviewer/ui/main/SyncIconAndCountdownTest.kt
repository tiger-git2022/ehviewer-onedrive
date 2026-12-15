package com.hippo.ehviewer.ui.main

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncIconAndCountdownTest {
    @Test
    fun normalSyncStatesTakePriorityOverCloudFavoritesWork() {
        // When normal sync is clean and done, waiting cloud work shows static WAITING (0 redraws)
        assertEquals(
            SyncIconState.WAITING,
            resolveSyncIconState(
                syncing = false,
                manualQueued = false,
                working = false,
                workRunning = false,
                workWaiting = true,
                changesPending = false,
                normalDirty = false,
                indexDirty = true,
                lastSyncFailed = false,
                lastSyncTime = 1_000L,
            ),
        )
        // When normal sync is clean and done, active cloud work shows RUNNING
        assertEquals(
            SyncIconState.RUNNING,
            resolveSyncIconState(
                syncing = false,
                manualQueued = false,
                working = false,
                workRunning = true,
                workWaiting = false,
                changesPending = false,
                normalDirty = false,
                indexDirty = true,
                lastSyncFailed = false,
                lastSyncTime = 1_000L,
            ),
        )
        // New normal changes (countdown / dirty) immediately switch back from waiting or running cloud work to PENDING
        assertEquals(
            SyncIconState.PENDING,
            resolveSyncIconState(
                syncing = false,
                manualQueued = false,
                working = true,
                workRunning = true,
                workWaiting = false,
                changesPending = true,
                normalDirty = true,
                indexDirty = false,
                lastSyncFailed = false,
                lastSyncTime = 1_000L,
            ),
        )
        assertEquals(
            SyncIconState.PENDING,
            resolveSyncIconState(
                syncing = false,
                manualQueued = false,
                working = false,
                workRunning = false,
                workWaiting = true,
                changesPending = false,
                normalDirty = true,
                indexDirty = false,
                lastSyncFailed = false,
                lastSyncTime = 1_000L,
            ),
        )
        // Failed normal sync takes priority over waiting/running cloud work
        assertEquals(
            SyncIconState.FAILED,
            resolveSyncIconState(
                syncing = false,
                manualQueued = false,
                working = false,
                workRunning = false,
                workWaiting = true,
                changesPending = false,
                normalDirty = false,
                indexDirty = false,
                lastSyncFailed = true,
                lastSyncTime = 1_000L,
            ),
        )
        // Active normal sync always shows RUNNING
        assertEquals(
            SyncIconState.RUNNING,
            resolveSyncIconState(
                syncing = true,
                manualQueued = false,
                working = false,
                workRunning = false,
                workWaiting = true,
                changesPending = true,
                normalDirty = true,
                indexDirty = true,
                lastSyncFailed = true,
                lastSyncTime = 1_000L,
            ),
        )
    }

    @Test
    fun countdownTicksSlowlyDuringSteadyDeclineAndAnimatesOnlyDuringRefill() {
        // First sample snaps immediately without refill animation
        val initial = stepCountdown(shownMinute = -1f, shownBatch = -1f, targetMinute = 0.8f, targetBatch = 0.9f)
        assertEquals(0.8f, initial.minute)
        assertEquals(1.0f, initial.batch)
        assertFalse(initial.animating)

        // Steady decline snaps directly to the lower target so the loop sleeps 1000 ms between ticks
        val ticked = stepCountdown(shownMinute = initial.minute, shownBatch = initial.batch, targetMinute = 0.78f, targetBatch = 0.88f)
        assertEquals(0.78f, ticked.minute)
        assertEquals(1.0f, ticked.batch)
        assertFalse(ticked.animating)

        // New change refills the outer ring: animates smoothly and settles in a bounded number of frames
        var frame = stepCountdown(shownMinute = 0.3f, shownBatch = 1.0f, targetMinute = 1.0f, targetBatch = 0.9f)
        assertTrue(frame.animating)
        assertTrue(frame.minute > 0.3f && frame.minute < 1.0f)
        var steps = 1
        while (frame.animating && steps < 30) {
            frame = stepCountdown(shownMinute = frame.minute, shownBatch = frame.batch, targetMinute = 1.0f, targetBatch = 0.9f)
            steps++
        }
        assertFalse(frame.animating)
        assertEquals(1.0f, frame.minute)
    }
}
