package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class LiveprogEngineLifetimeTest {
    @Test(timeout = 15000) fun heldPrepareIsDiscardedAndOutputDrainedBeforeOwnedRelease() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val entered = CountDownLatch(1); val prepareRelease = CountDownLatch(1)
        val frees = AtomicInteger(); val releasedThread = AtomicReference<Thread>(); val prepareThread = AtomicReference<Thread>()
        val calls = object : Calls() {
            override fun prepare(handle: Long, source: ByteArray): LiveprogNativePrepared {
                prepareThread.set(Thread.currentThread())
                entered.countDown(); check(prepareRelease.await(5, TimeUnit.SECONDS))
                return prepared()
            }
            override fun discard(handle: Long, candidate: Long): Int { events.add("discard"); return 1 }
            override fun drainOutput(handle: Long): Long { events.add("drain"); return 0 }
        }
        val adapter = LiveprogNativeAdapter(123, calls) {
            events.add("free"); frees.incrementAndGet()
            releasedThread.set(Thread.currentThread())
        }
        val coordinator = LiveprogCoordinator(adapter) { events.add("terminal:${it.terminal}") }
        try {
            coordinator.submit(byteArrayOf(1), "/held.eel", true)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            coordinator.requestClose()
            assertThrows(IllegalStateException::class.java) { coordinator.submit(byteArrayOf(2), "late", true) }
            assertEquals(0, frees.get())
            prepareRelease.countDown(); coordinator.close()
            assertEquals(1, frees.get())
            assertSame(prepareThread.get(), releasedThread.get())
            assertNotSame(Thread.currentThread(), releasedThread.get())
            assertTrue(events.indexOf("discard") < events.indexOf("terminal:CANCELLED"))
            assertTrue(events.indexOf("terminal:CANCELLED") < events.lastIndexOf("drain"))
            assertTrue(events.lastIndexOf("drain") < events.indexOf("free"))
            coordinator.close(); assertEquals(1, frees.get())
        } finally { prepareRelease.countDown(); coordinator.close() }
    }

    @Test(timeout = 15000) fun callbackCloseReleasesOnlyAfterCallbackAndFinalDrain() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val callbackDone = CountDownLatch(1); val freed = CountDownLatch(1)
        val calls = object : Calls() {
            override fun drainOutput(handle: Long): Long { events.add("drain"); return 0 }
        }
        val adapter = LiveprogNativeAdapter(123, calls) { events.add("free"); freed.countDown() }
        lateinit var coordinator: LiveprogCoordinator
        coordinator = LiveprogCoordinator(adapter) {
            events.add("callback-start"); coordinator.close()
            assertEquals(1L, freed.count)
            events.add("callback-end"); callbackDone.countDown()
        }
        try {
            coordinator.submit(byteArrayOf(1), "/callback.eel", true)
            assertTrue(callbackDone.await(5, TimeUnit.SECONDS)); coordinator.close()
            assertEquals(0L, freed.count)
            assertTrue(events.indexOf("callback-end") < events.lastIndexOf("drain"))
            assertTrue(events.lastIndexOf("drain") < events.indexOf("free"))
        } finally { coordinator.close() }
    }

    @Test(timeout = 15000) fun nonJoiningCloseLetsWorkerFinishCallbackAfterProcessingMonitorIsReleased() {
        val monitor = Any(); val enteringCallback = CountDownLatch(1); val frees = AtomicInteger()
        val calls = object : Calls() {
            override fun drainOutput(handle: Long): Long {
                enteringCallback.countDown()
                synchronized(monitor) { return 0 }
            }
        }
        val coordinator = LiveprogCoordinator(LiveprogNativeAdapter(123, calls) { frees.incrementAndGet() }) {}
        try {
            synchronized(monitor) {
                assertTrue(enteringCallback.await(5, TimeUnit.SECONDS))
                coordinator.requestClose()
                assertEquals(0, frees.get())
            }
            coordinator.close()
            assertEquals(1, frees.get())
        } finally { coordinator.close() }
    }

    @Test fun failingReleaseIsNeverRetried() {
        var releases = 0
        val adapter = LiveprogNativeAdapter(123, Calls()) { releases++; error("Release failed") }
        assertThrows(IllegalStateException::class.java) { adapter.close() }
        adapter.close()
        assertEquals(1, releases)
    }

    // JNI is the external boundary; candidate ownership and the actual worker remain real.
    private open class Calls : LiveprogCandidateCalls {
        override fun prepare(handle: Long, source: ByteArray) = prepared()
        override fun publish(handle: Long, candidate: Long, enabled: Boolean) = 1
        override fun discard(handle: Long, candidate: Long) = 1
    }
    companion object {
        private fun prepared() = LiveprogNativePrepared(7, 1, 1, 1, 0, 0, 0, 0, "")
    }
}
