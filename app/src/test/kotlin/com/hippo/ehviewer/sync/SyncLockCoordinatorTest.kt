package com.hippo.ehviewer.sync

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class SyncLockCoordinatorTest {
    @Test
    fun unlockedCoordinatorDoesNotDefer() {
        val coordinator = SyncLockCoordinator()
        assertFalse(coordinator.isLocked)
        assertFalse(coordinator.deferIfLocked(resume = false))
        assertFalse(coordinator.consumePending())
    }

    @Test
    fun deferredChangeDuringUploadLockReschedulesAfterUnlock() = runBlocking {
        val coordinator = SyncLockCoordinator()
        val rescheduled = mutableListOf<Boolean>()

        coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
            assertTrue(coordinator.isLocked)
            assertTrue(coordinator.deferIfLocked(resume = false))
            assertTrue(rescheduled.isEmpty())
        }

        assertFalse(coordinator.isLocked)
        assertEquals(listOf(false), rescheduled)
    }

    @Test
    fun deferredResumePreservesResumeFlagUnlessFreshChangeArrives() = runBlocking {
        val coordinator = SyncLockCoordinator()
        val rescheduled = mutableListOf<Boolean>()

        coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
            assertTrue(coordinator.deferIfLocked(resume = true))
        }
        assertEquals(listOf(true), rescheduled)

        rescheduled.clear()
        coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
            assertTrue(coordinator.deferIfLocked(resume = true))
            assertTrue(coordinator.deferIfLocked(resume = false))
        }
        assertEquals(listOf(false), rescheduled)
    }

    @Test
    fun failedOrCancelledLockHolderStillDrainsDeferredChange() = runBlocking {
        val coordinator = SyncLockCoordinator()
        val rescheduled = mutableListOf<Boolean>()

        assertFailsWith<IOException> {
            coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
                assertTrue(coordinator.deferIfLocked(resume = false))
                throw IOException("upload failed")
            }
        }
        assertEquals(listOf(false), rescheduled)

        rescheduled.clear()
        assertFailsWith<CancellationException> {
            coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
                assertTrue(coordinator.deferIfLocked(resume = true))
                throw CancellationException("cancelled")
            }
        }
        assertEquals(listOf(true), rescheduled)
    }

    @Test
    fun consumePendingHandsOffToBackgroundWithoutDuplicateUnlockReschedule() = runBlocking {
        val coordinator = SyncLockCoordinator()
        val rescheduled = mutableListOf<Boolean>()

        coordinator.withLock(onPendingAfterUnlock = { rescheduled += it }) {
            assertTrue(coordinator.deferIfLocked(resume = false))
            assertTrue(coordinator.consumePending())
            assertFalse(coordinator.consumePending())
        }

        assertTrue(rescheduled.isEmpty())
    }
}
