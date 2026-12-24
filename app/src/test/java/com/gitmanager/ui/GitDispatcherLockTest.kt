package com.gitmanager.ui

import com.gitmanager.git.RepoLocks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * git 执行器与 [RepoLocks] 的关系。
 *
 * 这里钉的是一个**真出过的 bug**：原先锁套在 ThreadFactory 的 Runnable 上，
 * 而那个 Runnable 是线程池的 Worker（run() 里是取任务的无限循环），
 * 于是 jgit-worker 线程从创建起就**一直持锁** ——
 * MCP 那边每次调 git 工具都等满 8 秒超时，报「仓库正被占用」，
 * 而 App 这时其实什么都没在做。
 *
 * 这种错误编译器不管、人手测也看不出来（App 内一切正常，
 * 只有 MCP 挂），只能靠这个测试把它钉住。
 */
class GitDispatcherLockTest {

    @Test
    fun `空闲时不持锁`() = runBlocking {
        val d = lockingSingleThreadDispatcher("test-idle")
        withContext(d) { /* 跑一个空任务 */ }

        // 任务跑完锁就必须放开
        val got = RepoLocks.tryWithLock(1000) { "拿到" }
        assertNotNull("任务空闲时锁必须可用，否则 MCP 的 git 工具全会超时", got)
    }

    @Test
    fun `每个任务都是独立的持锁区间`() = runBlocking {
        val d = lockingSingleThreadDispatcher("test-twice")
        repeat(3) { withContext(d) { } }
        assertNotNull(
            "连跑多个任务后锁仍应释放",
            RepoLocks.tryWithLock(1000) { "拿到" },
        )
    }

    @Test
    fun `任务执行期间确实持锁`() {
        val d = lockingSingleThreadDispatcher("test-busy")
        val scope = CoroutineScope(d)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)

        scope.launch {
            started.countDown()
            // 阻塞在任务里，模拟一次耗时很长的 git 操作
            release.await(5, TimeUnit.SECONDS)
            done.countDown()
        }

        assertTrue("任务该开始跑了", started.await(5, TimeUnit.SECONDS))
        // 任务还在跑 → 别的线程不该拿到锁（这才是互斥该有的样子）
        assertNull(
            "任务执行期间不该让别人拿到锁",
            RepoLocks.tryWithLock(300) { "不该拿到" },
        )

        release.countDown()
        assertTrue("任务该结束了", done.await(5, TimeUnit.SECONDS))
        // 结束之后要放开：等一小会儿让 Executor 的 finally 跑完
        var got: String? = null
        repeat(20) {
            got = RepoLocks.tryWithLock(100) { "拿到" }
            if (got != null) return@repeat
            Thread.sleep(50)
        }
        assertNotNull("任务结束后锁必须释放（实际仍未释放）", got)
    }
}
