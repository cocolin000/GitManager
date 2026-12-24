package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 互斥锁的行为。
 *
 * 这把锁是 App 的 gitThread 与 MCP 的 HTTP 线程之间唯一的同步点 ——
 * 它要是没互斥，两个线程同时写 index 就是 `index.lock exists`。
 */
class RepoLocksTest {

    @Test
    fun `withLock 排他执行`() {
        val inside = AtomicInteger(0)
        val maxSeen = AtomicInteger(0)
        val threads = 8
        val done = CountDownLatch(threads)

        repeat(threads) {
            Thread {
                RepoLocks.withLock {
                    maxSeen.updateAndGet { maxOf(it, inside.incrementAndGet()) }
                    Thread.sleep(5)
                    inside.decrementAndGet()
                }
                done.countDown()
            }.start()
        }

        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals("同一时刻只能有一个线程在里面", 1, maxSeen.get())
    }

    @Test
    fun `tryWithLock 等不到锁时返回 null 而不是死等`() {
        val hold = CountDownLatch(1)
        val release = CountDownLatch(1)
        Thread {
            RepoLocks.withLock {
                hold.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }.start()
        assertTrue(hold.await(5, TimeUnit.SECONDS))

        // App 正在做长操作（clone/push）时，MCP 侧必须能快速失败，
        // 而不是把调用挂到超时 —— 那样模型只会看到「超时」这个没信息量的结果
        val result = RepoLocks.tryWithLock(50) { "拿到了" }
        assertNull("拿不到锁应返回 null", result)

        release.countDown()
        // 释放之后要能立刻拿到
        assertEquals("拿到了", RepoLocks.tryWithLock(2000) { "拿到了" })
    }
}
