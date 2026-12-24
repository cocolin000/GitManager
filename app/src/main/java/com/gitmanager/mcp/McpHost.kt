package com.gitmanager.mcp

import android.content.Context
import com.gitmanager.data.AppLog
import com.gitmanager.data.LocalRepoStore
import com.gitmanager.data.SettingsStore
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.SharedHttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

/** MCP 本地服务的状态。*/
sealed interface McpState {
    data object Stopped : McpState

    data object Starting : McpState

    /** @param urls 第一个永远是 127.0.0.1，其后是本机局域网地址 */
    data class Running(val port: Int, val urls: List<String>) : McpState

    data class Failed(val message: String) : McpState
}

/**
 * App 内 MCP 服务的主机：状态机 + 接线。
 *
 * 生命周期挂在 Application 上（不是 Activity）：Activity 因旋转/配置变化重建时
 * 服务不应该断。
 */
class McpHost(
    private val appContext: Context,
    private val settings: SettingsStore,
    private val tokenStore: TokenStore,
) {

    private val _state = MutableStateFlow<McpState>(McpState.Stopped)
    val state: StateFlow<McpState> = _state.asStateFlow()

    /**
     * 被停用的工具集合（界面用）。
     *
     * 为什么要有这个 Flow：设置项本身是 SharedPreferences，**不可观察** ——
     * 界面上拨一下开关后不改这份 Flow，Switch 的视觉状态不会变
     * （用户看到"点了没反应"）。
     */
    private val _disabledTools = MutableStateFlow(settings.mcpDisabledTools)
    val disabledTools: StateFlow<Set<String>> = _disabledTools.asStateFlow()

    /**
     * 是否允许写操作（本地仓库的 stage/commit/分支/push）。
     *
     * **故意不持久化**：写权限不该在用户没注意的时候一直开着。
     * App 重启、或服务被关掉，都回到"只读"。
     */
    private val _writeEnabled = MutableStateFlow(false)
    val writeEnabled: StateFlow<Boolean> = _writeEnabled.asStateFlow()

    /**
     * 本地仓库的来源：AI 能操作的就是用户在 App 里打开过的那些仓库。
     *
     * 直接读 LocalRepoStore（最近列表）。不读 ViewModel 的"当前仓库"：
     * 那个只在本地仓库页活着，而 MCP 的调用方随时会来。
     */
    private val repoSource = object : LocalRepos {
        private val store = LocalRepoStore(appContext)

        override fun recent(): List<String> = store.recent()

        override fun defaultIdentity(): Pair<String, String>? {
            val n = store.lastName
            val e = store.lastEmail
            return if (!n.isNullOrBlank() && !e.isNullOrBlank()) n to e else null
        }

        // clone 完 / 手动 connect 之后要登记进来，否则下次按名字就找不到它
        override fun remember(path: String) {
            store.remember(path)
            AppLog.i(TAG, "MCP 登记的本地仓库：$path")
        }

        // 和 App 里「克隆」用的是同一个默认目录（Download/GitManager）
        override fun defaultCloneParent(): java.io.File =
            com.gitmanager.ui.defaultCloneParent()
    }

    /**
     * 高危操作的判定，口径与 App 内完全一致（DangerGuard.effective）。
     *
     * MCP 没有弹窗能力，所以"需要验证"在这里只能是**直接拒绝** ——
     * 否则设了安全密码的操作反而对 AI 敞开。
     */
    private val dangerPolicy = DangerPolicy { isDelete ->
        settings.dangerGuard.effective(settings.hasSafetyPassword, isDelete)
    }

    private var http: McpHttpServer? = null

    /**
     * 用户按下总开关。
     *
     * @return 是否成功启动
     */
    @Synchronized
    fun start(): Boolean {
        if (_state.value is McpState.Running) return true
        _state.value = McpState.Starting

        val port = settings.mcpPort
        val server = McpHttpServer(
            port = port,
            tokenProvider = { settings.mcpToken },
            serverProvider = { buildMcpServer() },
            // 每次请求实时读：用户在设置里关掉令牌后立刻生效，不用重启服务
            authEnabled = { settings.mcpRequireToken },
            // 传输层的访问日志单独一个 tag：和「每次工具调用的执行日志」分开，
            // 运行日志页里一眼能分清是"连上了"还是"调了什么"
            log = { AppLog.i(TAG_HTTP, it) },
        )

        return try {
            server.start()
            http = server
            _state.value = McpState.Running(port, McpAddresses.urls(port))
            // 保活失败不能算启动失败：服务本身已经在跑了，
            // 只是"容易被系统干掉"而已
            runCatching { startKeepAlive() }
                .onFailure { AppLog.w(TAG, "保活启动失败（服务仍在运行）", it) }
            AppLog.i(TAG, "MCP 服务已启动，端口 $port")
            true
        } catch (e: Exception) {
            val msg = describeBindError(e, port)
            _state.value = McpState.Failed(msg)
            AppLog.w(TAG, "MCP 服务启动失败：$msg", e)
            false
        }
    }

    @Synchronized
    fun stop() {
        http?.stop()
        http = null
        _state.value = McpState.Stopped
        settings.mcpEnabled = false
        // 写权限跟着服务一起收回：服务都没了，不该还留着"允许写"的状态
        if (_writeEnabled.value) {
            _writeEnabled.value = false
            AppLog.i(TAG, "服务停止，写操作权限已收回")
        }
        runCatching { stopKeepAlive() }
        AppLog.i(TAG, "MCP 服务已停止")
    }

    /** 开关切换。*/
    @Synchronized
    fun setEnabled(enabled: Boolean): Boolean {
        settings.mcpEnabled = enabled
        return if (enabled) start() else { stop(); settings.mcpEnabled = false; true }
    }

    /**
     * App 启动时调用：开关是开着的就自动把服务拉起来。
     *
     * 只在 **Activity 可见时** 调用（不要放在 Application.onCreate）：
     * Android 12+ 禁止后台启动前台服务，从 Application 启会被系统拒绝。
     */
    @Synchronized
    fun ensureRunningIfEnabled() {
        if (!settings.mcpEnabled) return
        if (_state.value is McpState.Running) return
        start()
    }

    /** 改端口后重启（先停再起）。*/
    @Synchronized
    fun restart() {
        http?.stop()
        http = null
        _state.value = McpState.Stopped
        if (settings.mcpEnabled) start()
    }

    /**
     * 开关写操作。开启前是否验过安全密码由界面负责（见 McpServerScreen）。
     */
    fun setWriteEnabled(enabled: Boolean) {
        _writeEnabled.value = enabled
        AppLog.i(TAG, if (enabled) "已允许写操作（仅本次）" else "已关闭写操作")
    }

    /**
     * 开关访问令牌校验。
     *
     * 不需要重启服务：[McpHttpServer] 每次请求实时读 settings，改完立刻生效。
     */
    fun setRequireToken(enabled: Boolean) {
        settings.mcpRequireToken = enabled
        AppLog.i(
            TAG,
            if (enabled) "已开启访问令牌校验"
            else "已关闭访问令牌校验：任何能连到端口的设备都可以调用工具",
        )
    }

    /** 某个工具被停用/启用。*/
    fun setToolEnabled(toolName: String, enabled: Boolean) {
        val disabled = settings.mcpDisabledTools.toMutableSet()
        if (enabled) disabled.remove(toolName) else disabled.add(toolName)
        settings.mcpDisabledTools = disabled
        _disabledTools.value = disabled
        // 不需要重启服务：serverProvider 每次请求都重建 McpServer，
        // settings 已经改了，下一次 tools/list 或 tools/call 立即生效
        AppLog.i(TAG, "工具 $toolName ${if (enabled) "已启用" else "已停用"}")
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 按当前配置构建一个 [McpServer]。
     *
     * 每次请求都重建：令牌可能因切换账号/自动续期而变化，
     * 工具开关也可能刚被改过。构建只是对象分配，不发网络请求。
     */
    private fun buildMcpServer(): McpServer {
        val registry = filteredRegistry(
            allTools(includeWrites = _writeEnabled.value),
            settings.mcpDisabledTools,
        )
        val writeNote = if (_writeEnabled.value) "写操作已放开（stage/commit/分支/push）。" else "只读：不含写操作。"
        return McpServer(
            registry = registry,
            serverName = "gitmanager-android",
            serverVersion = com.gitmanager.BuildConfig.VERSION_NAME,
            instructions = "手机上的 Git 管理器：可读 GitHub 仓库信息，" +
                "并可在**本地仓库**里做完整的版本管理：建远端仓库、clone、读/改文件、" +
                "看状态/改动/历史、暂存、提交、切分支、推送、打标签、建 Release 传附件。" +
                "操作本地仓库前先调 list_local_repos 确定是哪个仓库。" + writeNote,
            // 协议/工具调用日志
            log = { AppLog.i(TAG_TOOL, it) },
            errorMapper = ::appErrorText,
        )
    }

    /**
     * 全部工具，用于界面展示。
     *
     * 令牌实时取：切账号/续期后描述不变，但工具背后的凭据要是最新的。
     */
    fun allTools(includeWrites: Boolean = false): List<Tool> =
        ToolContext(toolEnv()).registry(includeWrites = includeWrites).all()

    private fun toolEnv() = ToolEnv(
        token = tokenStore.token().orEmpty(),
        config = GithubConfig(),
        httpClient = SharedHttpClient.get(),
        repos = repoSource,
        danger = dangerPolicy,
    )

    private fun startKeepAlive() {
        McpService.start(appContext)
        val shown = FloatingBadge.show(appContext)
        if (!shown) AppLog.i(TAG, "悬浮窗未显示（缺少悬浮窗权限）")
    }

    private fun stopKeepAlive() {
        FloatingBadge.hide(appContext)
        McpService.stop(appContext)
    }

    private fun describeBindError(e: Exception, port: Int): String = when {
        e.message?.contains("EADDRINUSE", ignoreCase = true) == true ||
            e.message?.contains("Address already in use", ignoreCase = true) == true ->
            "端口 $port 已被占用，请换一个端口"

        else -> "端口 $port 无法监听：${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private const val TAG = "McpHost"

        /** 传输层：每次 HTTP 调用的访问日志（方法/路径/状态码/耗时/来源）。*/
        private const val TAG_HTTP = "McpHttp"

        /** 协议层：initialize / tools list / 每次工具调用的执行日志。*/
        private const val TAG_TOOL = "McpTool"
    }
}

/**
 * 工具过滤：把停用的工具从注册表里去掉。
 *
 * 抽成纯函数才能单测 —— 这是"停用某个工具"是否真的生效的唯一判定点。
 */
internal fun filteredRegistry(
    all: List<Tool>,
    disabled: Set<String>,
): ToolRegistry = ToolRegistry().apply {
    all.filter { it.name !in disabled }.forEach { register(it) }
}

/**
 * 错误文案（面向 App 用户，不是桌面 jar）。
 *
 * 桌面版会说「请检查 GITHUB_TOKEN 环境变量」—— 在 App 里这句话是错的，
 * 这里的令牌来自登录状态。
 */
internal fun appErrorText(e: Throwable): String = when (e) {
    is AuthError.BadCredentials -> "未登录或登录已失效，请在 App 内重新登录后再试。"
    is AuthError.RateLimited -> "GitHub API 限额已用尽，请稍后再试。"
    is AuthError.InsufficientScope -> e.message ?: "当前账号没有访问该资源的权限。"
    is AuthError.Network -> "网络错误：${e.message}"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "执行失败（${e.javaClass.simpleName}）"
}

/** 拼出可访问的 URL 列表。*/
object McpAddresses {

    fun urls(port: Int, lanIps: List<String> = localIpv4Addresses()): List<String> {
        val list = mutableListOf("http://127.0.0.1:$port/mcp")
        lanIps.forEach { list += "http://$it:$port/mcp" }
        return list
    }

    /**
     * 本机 IPv4 地址（排除回环）。
     *
     * 只取私有网段（192.168./10./172.16-31.）—— 公网 IP 不是我们想暴露的，
     * 而且 App 监听的就是本机所有网卡。
     */
    fun localIpv4Addresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces()
            ?.toList()
            .orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())
}
