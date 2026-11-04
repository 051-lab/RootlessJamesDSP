package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import me.timschneeberger.rootlessjamesdsp.interop.EngineControlAccess
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EngineControlAccessTest {
    @Test fun rejectedConfigurationPreservesMetadataAndCanRetry() {
        val monitor = Any(); val access = EngineControlAccess(monitor) { 123L }
        var reported = 48_000f; var notifications = 0; var attempts = 0
        assertFalse(access.configureAndCommit({ attempts++; false }) { reported = 96_000f; notifications++ })
        assertEquals(48_000f, reported, 0f); assertEquals(0, notifications)
        assertTrue(access.configureAndCommit({ attempts++; true }) { reported = 96_000f; notifications++ })
        assertEquals(96_000f, reported, 0f); assertEquals(1, notifications); assertEquals(2, attempts)
    }

    @Test fun detachedConfigurationCannotPublishEvenAfterNativeAcceptance() {
        val monitor = Any(); var handle = 123L; val access = EngineControlAccess(monitor) { handle }
        var committed = false
        assertFalse(access.configureAndCommit({ synchronized(monitor) { handle = 0L }; true }) { committed = true })
        assertFalse(committed)
    }

    @Test(timeout = 15000) fun waitingNativeControlDoesNotHoldProcessingMonitor() {
        val pcm = Any()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val access = EngineControlAccess(pcm) { 123L }
        try {
            val control = executor.submit<Boolean> {
                access.withHandle(false) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); true }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val processing = executor.submit<Long> { synchronized(pcm) { 123L } }
            // The native control is still held. PCM must reach native admission independently.
            assertEquals(123L, processing.get(1, TimeUnit.SECONDS))
            assertFalse(control.isDone)
            release.countDown(); assertTrue(control.get(5, TimeUnit.SECONDS))
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test(timeout = 15000) fun detachmentRejectsQueuedControlsWhileAdmittedControlFinishes() {
        val pcm = Any(); var handle = 123L
        val access = EngineControlAccess(pcm) { handle }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<Long> {
                access.withHandle(-1L) { current ->
                    assertTrue(access.isHeldByCurrentThread)
                    assertFalse(Thread.holdsLock(pcm))
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); current
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val second = executor.submit<Long> {
                secondStarted.countDown()
                access.withHandle(-1L) { fail("Detached queued control must not enter native code"); it }
            }
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            synchronized(pcm) { handle = 0L }
            release.countDown()
            assertEquals(123L, first.get(5, TimeUnit.SECONDS))
            assertEquals(-1L, second.get(5, TimeUnit.SECONDS))
            assertFalse(access.isHeldByCurrentThread)
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test fun callbackCanRecognizeReentrantControlCloseWithoutHoldingPcmMonitor() {
        val pcm = Any(); val access = EngineControlAccess(pcm) { 123L }
        assertTrue(access.withHandle(false) {
            assertTrue(access.isHeldByCurrentThread)
            assertFalse(Thread.holdsLock(pcm))
            access.withHandle(false) { nested -> nested == 123L && access.isHeldByCurrentThread }
        })
        assertFalse(access.isHeldByCurrentThread)
    }
    @Test(timeout = 15000) fun detachedNativeCompletionCannotPublishLateMetadata() {
        val pcm = Any(); var handle = 123L; var notifications = 0
        val access = EngineControlAccess(pcm) { handle }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val control = executor.submit<Boolean> {
                access.withHandle(false) { current ->
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
                    access.commitIfCurrent(current, false) { notifications++; true }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            synchronized(pcm) { handle = 0L }
            release.countDown()
            assertFalse(control.get(5, TimeUnit.SECONDS)); assertEquals(0, notifications)
            synchronized(pcm) { handle = 456L }
            assertFalse(access.commitIfCurrent(123L, false) { notifications++; true })
            assertTrue(access.commitIfCurrent(456L, false) { notifications++; true })
            assertEquals(1, notifications)
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test(timeout = 15000) fun tryControlReturnsBusyWithoutWaitingForOrdinaryControl() {
        val pcm = Any(); val access = EngineControlAccess(pcm) { 123L }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val held = executor.submit<Int> { access.withHandle(-1) {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); 1
            } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val attempt = executor.submit<Int> { access.tryWithHandle(0, -1) { error("Busy control entered") } }
            assertEquals(0, attempt.get(1, TimeUnit.SECONDS))
            release.countDown(); assertEquals(1, held.get(5, TimeUnit.SECONDS))
            assertEquals(1, access.tryWithHandle(0, -1) { assertTrue(access.isHeldByCurrentThread); 1 })
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test(timeout = 15000) fun tryControlUsesVolatileIdentityWithoutWaitingForPcmMonitor() {
        val pcm = Any(); val identity = java.util.concurrent.atomic.AtomicLong(123L)
        val access = EngineControlAccess(pcm, identity::get)
        val executor = Executors.newSingleThreadExecutor()
        try {
            synchronized(pcm) {
                val attempt = executor.submit<Long> { access.tryWithHandle(0L, -1L) { it } }
                assertEquals(123L, attempt.get(1, TimeUnit.SECONDS))
            }
            identity.set(0)
            assertEquals(-1L, access.tryWithHandle(0L, -1L) { error("Retired control entered") })
        } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

}
