package com.aktcl.aron.core.printing.bt

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/**
 * D-PRINT-02: the SPP connect tries secure, insecure, channel 1; every error is kept; a stuck connect really ends.
 *
 * Deterministic (D-QA-CI-07): the timeouts and pauses run on the test scheduler's virtual time, never on the wall clock, and
 * the connector's IO context is [TestIo]: a socket that connects or fails runs inline on the test thread (no thread-start
 * stall can make a 300 ms attempt time out on a loaded runner); only a socket that hangs gets a real thread, which is what a
 * blocked BluetoothSocket.connect() needs, and its timeout then fires at once in virtual time. Assertions are unchanged.
 */
class SppConnectorTest {
    /**
     * Inline for ordinary sockets, a real thread for a hanging one. The choice is made PER ATTEMPT, in order: the socket's create queues it
     * ([plan]) and the connector's one dispatch per attempt takes it, so no flag is shared and overwritten between attempts (the old race).
     */
    private class TestIo : CoroutineDispatcher() {
        private val queue = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "spp-test-io").apply { isDaemon = true } }
        fun plan(onThread: Boolean) { queue.add(onThread) }
        override fun isDispatchNeeded(context: CoroutineContext) = queue.poll() ?: false
        override fun dispatch(context: CoroutineContext, block: Runnable) = pool.execute(block)
        fun close() { pool.shutdownNow() }
    }

    private val io = TestIo()

    /** A socket whose connect fails with [error], succeeds, or (hang) blocks until closed, like BluetoothSocket. */
    private class FakeSocket(val method: SppMethod, val error: String? = null, val hang: Boolean = false, val deaf: Boolean = false) : SppSocket {
        val released = CountDownLatch(1)
        /** Counted down at the start of a hanging connect: the test waits for it, so the timeout is only advanced once the thread is really blocked. */
        val entered = CountDownLatch(1)
        @Volatile var closed = false
        override fun connect() {
            if (hang) {
                entered.countDown()
                // deaf: the Honor behaviour, close() does not let go of the blocked connect (only the test's shutdown does)
                if (deaf) { try { Thread.sleep(60_000) } catch (_: InterruptedException) {}; throw IOException("late") }
                released.await(30, TimeUnit.SECONDS)
                throw IOException("socket closed")
            }
            if (error != null) throw IOException(error)
        }
        override val input = ByteArrayInputStream(ByteArray(0))
        override val output = ByteArrayOutputStream()
        override fun close() { closed = true; released.countDown() }
    }

    @Before fun forget() = SppConnector.resetMemory()

    @After fun stopThreads() = io.close()

    private val connector = SppConnector(attemptTimeoutMs = 300, pauseMs = 1, ioContext = io)

    @Test fun secureRefusedThenInsecureConnectsAndTheErrorTextIsKept() = runTest {
        val made = ArrayList<FakeSocket>()
        val r = connector.connect("AA:BB:CC:DD:EE:01") { m ->
            FakeSocket(m, error = if (m == SppMethod.SECURE) "read failed, socket might closed or timeout, read ret: -1" else null).also { made.add(it) }
        }
        assertNotNull(r.socket)
        assertSame(made[1], r.socket)
        assertEquals(listOf(SppMethod.SECURE, SppMethod.INSECURE), r.attempts.map { it.method })
        assertEquals("IOException: read failed, socket might closed or timeout, read ret: -1", r.attempts[0].error)
        assertNull(r.attempts[1].error)
        assertTrue("the failed secure socket is closed", made[0].closed)
        assertTrue("the live socket stays open", !made[1].closed)
    }

    @Test fun allThreeFailEachWithItsOwnError() = runTest {
        val r = connector.connect("AA:BB:CC:DD:EE:02") { m -> FakeSocket(m, error = "fail ${m.name}") }
        assertNull(r.socket)
        assertEquals(SppMethod.entries, r.attempts.map { it.method })
        assertEquals(SppMethod.entries.map { "IOException: fail ${it.name}" }, r.attempts.map { it.error })
    }

    @Test fun channelOneIsTheLastResortForABrokenSdpRecord() = runTest {
        val r = connector.connect("AA:BB:CC:DD:EE:03") { m -> FakeSocket(m, error = if (m != SppMethod.CHANNEL_1) "Service discovery failed" else null) }
        assertEquals(SppMethod.CHANNEL_1, (r.socket as FakeSocket).method)
    }

    @Test fun aSocketThatCannotBeCreatedIsLoggedAndSkipped() = runTest {
        val r = connector.connect("AA:BB:CC:DD:EE:04") { m ->
            if (m == SppMethod.SECURE) throw SecurityException("Need BLUETOOTH_CONNECT permission") else FakeSocket(m)
        }
        assertEquals("SecurityException: Need BLUETOOTH_CONNECT permission", r.attempts[0].error)
        assertEquals(SppMethod.INSECURE, (r.socket as FakeSocket).method)
    }

    /** Before this fix a timeout around BluetoothSocket.connect() waited for the OS (it ignores interrupts). */
    @Test fun aHangingConnectIsClosedAtTheTimeoutAndTheNextMethodIsTried() = runTest {
        val made = ArrayList<FakeSocket>()
        val t0 = System.nanoTime()
        val call = async { connector.connect("AA:BB:CC:DD:EE:05") { m -> FakeSocket(m, hang = m == SppMethod.SECURE).also { made.add(it); io.plan(it.hang) } } }
        runCurrent() // the first attempt is now on its own thread
        assertTrue("the hanging connect started", made[0].entered.await(10, TimeUnit.SECONDS)) // a real wait until the thread is blocked in connect()
        advanceTimeBy(301) // only now does the 300 ms bound pass
        val r = call.await()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 5_000)
        assertTrue(made[0].closed)
        assertEquals("timeout after 300 ms", r.attempts[0].error)
        assertEquals(SppMethod.INSECURE, (r.socket as FakeSocket).method)
    }

    /** Field finding 2026-12-06: a connect the OS never lets go of (close() does not unblock it) no longer holds the caller for the OS timeout. */
    @Test fun aConnectThatIgnoresCloseStillEndsAtTheTimeoutOfEveryMethod() = runTest {
        val made = ArrayList<FakeSocket>()
        val t0 = System.nanoTime()
        val call = async { connector.connect("AA:BB:CC:DD:EE:0A") { m -> FakeSocket(m, hang = true, deaf = true).also { made.add(it); io.plan(true) } } }
        runCurrent()
        assertTrue("the first connect started", made[0].entered.await(10, TimeUnit.SECONDS))
        for (i in 1..2) {
            advanceTimeBy(301) // this attempt's bound passes: it is given up on although its thread is still stuck
            advanceTimeBy(5) // the pause before the next method
            runCurrent()
            assertTrue("connect ${i + 1} started", made[i].entered.await(10, TimeUnit.SECONDS))
        }
        advanceTimeBy(301)
        val r = call.await()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 5_000)
        assertNull(r.socket)
        assertEquals(3, r.attempts.size)
        assertTrue(r.attempts.all { it.error == "timeout after 300 ms" })
        assertTrue(made.all { it.closed })
    }

    @Test fun cancellingTheCallerClosesTheSocketAtOnce() = runTest {
        val s = FakeSocket(SppMethod.SECURE, hang = true)
        val slow = SppConnector(attemptTimeoutMs = 60_000, pauseMs = 1, ioContext = io)
        val t0 = System.nanoTime()
        val call = async { withTimeoutOrNull(200) { slow.connect("AA:BB:CC:DD:EE:06", listOf(SppMethod.SECURE)) { io.plan(true); s } } }
        runCurrent()
        assertTrue("the hanging connect started", s.entered.await(10, TimeUnit.SECONDS))
        advanceTimeBy(201) // the caller's own 200 ms bound
        val r = call.await()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertNull(r)
        assertTrue(s.closed)
        assertTrue("took $ms ms", ms < 5_000)
    }

    @Test fun anOemRuntimeExceptionFromConnectIsLoggedNotThrown() = runTest {
        val r = connector.connect("AA:BB:CC:DD:EE:09") { m ->
            object : SppSocket by FakeSocket(m) {
                override fun connect() { if (m == SppMethod.SECURE) throw NullPointerException("mSocket is null") }
            }
        }
        assertEquals("NullPointerException: mSocket is null", r.attempts[0].error)
        assertEquals(SppMethod.INSECURE, r.attempts.last().method)
        assertNotNull(r.socket)
    }

    @Test fun aRememberedMethodThatFailsIsForgotten() = runTest {
        val addr = "AA:BB:CC:DD:EE:10"
        connector.connect(addr) { m -> FakeSocket(m, error = if (m != SppMethod.CHANNEL_1) "no" else null) }
        // re-paired: channel 1 now fails, secure works
        val r = connector.connect(addr) { m -> FakeSocket(m, error = if (m == SppMethod.CHANNEL_1) "dead" else null) }
        assertEquals(listOf(SppMethod.CHANNEL_1, SppMethod.SECURE), r.attempts.map { it.method })
        val again = connector.connect(addr) { m -> FakeSocket(m) }
        assertEquals(listOf(SppMethod.SECURE), again.attempts.map { it.method })
    }

    @Test fun theMethodThatWorkedIsTriedFirstNextTime() = runTest {
        val addr = "AA:BB:CC:DD:EE:07"
        connector.connect(addr) { m -> FakeSocket(m, error = if (m != SppMethod.INSECURE) "no" else null) }
        val r = connector.connect(addr) { m -> FakeSocket(m) }
        assertEquals(listOf(SppMethod.INSECURE), r.attempts.map { it.method })
        // another printer still starts with secure
        val other = connector.connect("AA:BB:CC:DD:EE:08") { m -> FakeSocket(m) }
        assertEquals(listOf(SppMethod.SECURE), other.attempts.map { it.method })
    }
}
