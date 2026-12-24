package com.gitmanager.mcp

import com.gitmanager.github.GithubApiClient
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.IssueApi
import com.gitmanager.github.PagesApi
import com.gitmanager.github.RepoDetailApi
import okhttp3.OkHttpClient

/**
 * 工具运行环境：把 core-github 的四个 API 客户端组装好。
 *
 * 与 App 的区别只有一处：**令牌来源**。
 * App 里是 EncryptedSharedPreferences（Android），这里读环境变量 ——
 * 桌面 JVM 读不到前者，也读不到手机上的加密存储。
 */
class ToolEnv(
    /** GitHub 令牌。push/clone 私有仓库时也要用它。 */
    val token: String,
    private val config: GithubConfig = GithubConfig(),
    private val httpClient: OkHttpClient,
    /**
     * 本地仓库来源。 = 不注册 git 工具。
     *
     * 桌面 stdio 版传 null：那个进程跑在电脑上，和手机里的仓库不是一回事，
     * 挂上去只会让人以为"能操作手机上的仓库"。
     */
    val repos: LocalRepos? = null,
    /** 高危操作策略。默认不拦（桌面版/测试）。 */
    val danger: DangerPolicy = DangerPolicy.Allow,
) {
    val github = GithubApiClient(config, { token }, httpClient)
    val detail = RepoDetailApi(config, { token }, httpClient)
    val issues = IssueApi(config, { token }, httpClient)
    val pages = PagesApi(config, { token }, httpClient)
}

/**
 * 工具上下文。
 *
 * 让每个工具文件只拿到它需要的东西，也便于测试时替换工具集。
 */
class ToolContext(
    val env: ToolEnv,
) {
    /**
     * @param includeWrites 是否注册会改动仓库的写操作（stage/commit/push 等）。
     *
     * 默认 false。App 里要用户在「MCP 服务」页明确打开「允许写操作」
     * 才传 true；不开就只给读，AI 最多能看，改不了任何东西。
     */
    fun registry(includeWrites: Boolean = false): ToolRegistry = ToolRegistry().apply {
        registerAccountTools(env, this)
        registerRepoTools(env, this)
        registerRepoContentTools(env, this)
        registerIssueTools(env, this)
        registerReleaseTools(env, this)
        registerPagesTools(env, this)

        // 本地仓库的工具：只有拿得到 LocalRepos 才注册
        if (env.repos != null) {
            registerGitReadTools(env, this)
            registerRepoFileReadTools(env, this)
            if (includeWrites) {
                registerGitWriteTools(env, this)
                // 仓库生命周期（建远端仓库 / clone / 连接 / 设 remote）
                registerLocalRepoTools(env, this)
                // 工作区文件写入（没有它 AI 改不了任何文件）
                registerRepoFileWriteTools(env, this)
                // 发布：打标签 / 推标签 / 建 Release / 传附件
                registerPublishTools(env, this)
            }
        }
    }
}
