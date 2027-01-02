package com.pennywiseai.tracker.aiaccess

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A line the network dropped without saying so is noticed by its missing pong. */
@OptIn(ExperimentalCoroutinesApi::class)
class AiSessionLineTest {
    private val check = Channel<Unit>(Channel.CONFLATED)
    private val pong = Channel<Unit>(Channel.CONFLATED)
    private var pings = 0
    private var answering = true

    private suspend fun watch() = AiSessionService.awaitDeadLine(check, pong) {
        pings++
        if (answering) pong.send(Unit)
    }

    @Test
    fun `an answered line stays up and a quiet one is given up`() = runTest {
        val job = launch { watch() }
        advanceTimeBy(5 * 60_000L)
        assertTrue(job.isActive)
        assertEquals(11, pings)
        answering = false
        advanceTimeBy(36_000)
        assertFalse(job.isActive)
    }

    @Test
    fun `a check pings at once, and a late pong doesn't count for it`() = runTest {
        answering = false
        pong.send(Unit)
        val job = launch { watch() }
        check.send(Unit)
        runCurrent()
        assertEquals(1, pings)
        advanceTimeBy(10_001)
        assertFalse(job.isActive)
    }
}
