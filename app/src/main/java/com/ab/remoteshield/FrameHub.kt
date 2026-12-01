package com.ab.remoteshield

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Latest screen frame + a sequence number so browsers can long-poll for new frames. */
object FrameHub {
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private var frame: ByteArray? = null
    private var seq = 0L

    fun publish(b: ByteArray) = lock.withLock { frame = b; seq++; cond.signalAll() }

    fun clear() = lock.withLock { frame = null; seq = 0; cond.signalAll() }

    /** Waits up to 1.5s for a frame newer than [last]. Returns (frame, seq). */
    fun await(last: Long): Pair<ByteArray?, Long> = lock.withLock {
        val eff = if (last > seq) -1L else last
        if (seq <= eff) cond.await(1500, TimeUnit.MILLISECONDS)
        Pair(frame, seq)
    }
}
