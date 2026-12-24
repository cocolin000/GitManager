package com.gitmanager.mcp

import com.gitmanager.git.GitRepo
import java.io.File

/**
 * 本地仓库的接入点（App 侧实现，桌面版不提供）。
 *
 * 为什么是接口而不是直接读 App 的 LocalRepoStore：那个类依赖
 * Android 的 SharedPreferences，而 mcp-server 是纯 JVM 模块。
 * App 侧实现它，测试里用内存列表实现。
 *
 * 除了"读"（最近的仓库、默认身份），还有两个"回写"的钩子：
 * clone 出来的仓库得登记进去，否则下一次调用按名字就找不到它了。
 */
interface LocalRepos {
    /** 最近打开过的仓库路径，最近的在最前 */
    fun recent(): List<String>

    /**
     * App 里当前打开的仓库路径。
     *
     * 默认取最近一条 —— 两者在 App 里基本等价，而 AI 说"提交我的改动"
     * 时想要的就是那个"刚才在看"的仓库。
     */
    fun current(): String? = recent().firstOrNull()

    /**
     * 兜底的提交者身份（用户在 App 里上次填的名字/邮箱）。
     *
     * 没有它的话，AI 每次 commit 都得先问用户"你叫什么" —— 而 App 里
     * 早就记住了。仓库自己配的 user.name 优先，这里只是兜底。
     */
    fun defaultIdentity(): Pair<String, String>? = null

    /**
     * 把仓库登记进"最近"列表（clone 完、或手动 connect 时调）。
     *
     * 不登记的话，这个仓库对 AI 来说只认绝对路径 —— 下一次
     * `list_local_repos` 里看不到它，按名字解析也会失败。
     */
    fun remember(path: String) {}

    /**
     * clone 的默认父目录（不传 parent_dir 时落在这里）。
     *
     * App 里是 Download/GitManager（用户能用文件管理器取走）。
     * 默认值给临时目录只是为了让实现方不写也能编译。
     */
    fun defaultCloneParent(): File =
        File(System.getProperty("java.io.tmpdir") ?: "/tmp")
}

/**
 * 把工具参数里的 `repo` 解析成一个真实的仓库目录。
 *
 * 参数可以是：绝对路径、最近列表里的仓库名（目录名）。不传则用当前仓库。
 *
 * 为什么要支持"不传"：AI 大多数时候只是对着"用户正在看的那个仓库"操作，
 * 每次都让它先查一遍路径再调是没必要的往返。
 */
object RepoTarget {

    fun resolve(arg: String?, source: LocalRepos): File {
        val recent = source.recent()

        if (arg.isNullOrBlank()) {
            val def = source.current()?.takeIf { it.isNotBlank() }
                ?: throw ToolException(
                    "不知道要操作哪个仓库：App 里还没有打开过本地仓库。" +
                        "请让用户先在 App 的「本地仓库」页打开一个仓库，" +
                        "或者在参数里显式传 repo（仓库的绝对路径）。"
                )
            return requireRepo(File(def), recent)
        }

        val raw = arg.trim()

        // 1) 绝对路径：直接认（AI 可能知道路径而 App 没记录过它）
        val asPath = File(raw)
        if (asPath.isAbsolute) {
            if (GitRepo.isRepo(asPath)) return asPath
            throw ToolException(
                "「$raw」不是一个 git 仓库（目录里没有 .git）。" + hint(recent)
            )
        }

        // 2) 最近列表里的名字（目录名）或完整路径
        recent.firstOrNull { it == raw }?.let { return requireRepo(File(it), recent) }
        recent.firstOrNull { File(it).name == raw }?.let { return requireRepo(File(it), recent) }

        throw ToolException("找不到仓库「$raw」。" + hint(recent))
    }

    private fun requireRepo(dir: File, recent: List<String>): File {
        if (!dir.isDirectory) {
            throw ToolException(
                "仓库目录已不存在：${dir.absolutePath}。" +
                    "可能被删除或移动了。" + hint(recent)
            )
        }
        if (!GitRepo.isRepo(dir)) {
            throw ToolException("$dir 不是一个 git 仓库（目录里没有 .git）。" + hint(recent))
        }
        return dir
    }

    private fun hint(recent: List<String>): String =
        if (recent.isEmpty()) " App 里没有打开过任何仓库。"
        else "可用的仓库：" + recent.take(10).joinToString("、") { File(it).name }
}

/**
 * 高危操作要不要二次验证。
 *
 * MCP 没有弹窗能力，"验证"在这里的意思只能是**直接拒绝**：
 * App 里需要输安全密码的操作，从 MCP 通道一律不给做 ——
 * 否则"需要密码"的防护等于对 AI 敞开。
 *
 * 判定口径与 App 内完全一致（见 app 的 DangerGuard.effective），
 * 用户把安全等级调成「不验证」或在 App 里关掉密码，MCP 这边也就放行。
 */
fun interface DangerPolicy {
    /** @param isDelete 这次操作是否不可恢复（删除类） */
    fun requiresVerification(isDelete: Boolean): Boolean

    companion object {
        /** 桌面版 / 测试：不拦。 */
        val Allow: DangerPolicy = DangerPolicy { false }
    }
}
