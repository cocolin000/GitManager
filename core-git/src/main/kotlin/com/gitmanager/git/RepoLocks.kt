package com.gitmanager.git

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 同一个 App 进程内，所有 JGit 访问的互斥锁。
 *
 * # 为什么需要
 *
 * JGit 的 Repository / Git 对象**不是线程安全的**。App 里本来靠
 * 「单线程 dispatcher」串行（见 LocalRepoViewModel 的 gitThread）。
 * 但 MCP 服务是从 HTTP 线程池里调进来的 —— 那是一条**新的**入口，
 * 和 gitThread 之间没有任何同步。两个线程同时写 index，
 * 典型表现是 `index.lock exists` 或读到半个 index。
 *
 * 所以：两边都取同一把锁。谁拿着，另一边等。
 *
 * # 为什么是全局一把而不是每个仓库一把
 *
 * - App 那边本来就是单线程串行，多仓库并行实际拿不到收益；
 * - 多把锁要按路径排序获取才不会死锁，而这里没有那么多并行度值得换复杂度。
 *
 * # 用 tryLock 而不是死等
 *
 * MCP 的调用方是模型。App 里如果正在 clone/push（要几十秒），
 * 死等会把工具调用一直挂住直至超时，模型只会看到「调用超时」这个
 * 没有信息量的结果。宁可立刻回一句「仓库正被 App 占用」。
 */
object RepoLocks {

    private val lock = ReentrantLock()

    /** 持锁执行（阻塞）。App 自身路径用它 —— 用户点的操作等一等没关系。 */
    fun <T> withLock(block: () -> T): T = lock.withLock(block)

    /**
     * 持锁执行，最多等 [timeoutMs] 毫秒。
     *
     * @return 拿到锁并执行完的返回值；等不到锁返回 null
     */
    fun <T : Any> tryWithLock(timeoutMs: Long, block: () -> T): T? {
        if (!lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) return null
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
