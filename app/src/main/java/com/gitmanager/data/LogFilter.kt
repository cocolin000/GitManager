package com.gitmanager.data

/**
 * 运行日志的筛选（日志页顶部那一行 chip）。
 *
 * 一行四档：全部 / Info / 错误 / MCP。
 * 前三档按**级别**筛（≥ 该级别），最后一档按**来源**筛（只看 MCP 相关日志）。
 *
 * # 为什么能塞进一行
 *
 * 本来想做成「级别一行 + 分类一行」两层筛选，但两层会组合出 4×2=8 种状态，
 * 其中大部分没人会用（"警告+ 且 只看 MCP"？）。而这个 App 的日志只用到
 * Info/Warn/Error，Debug/Verbose 一条都没有 —— 「全部」和「Info」本来就重合，
 * 干脆把两种轴合成一行：三档级别 + 一档来源。
 */
enum class LogFilter(val label: String) {
    /** 不筛（所有级别、所有来源） */
    All("全部"),

    /** Info 及以上 */
    Info("Info"),

    /** Error 及以上 */
    Error("错误"),

    /** 只看 MCP 相关（生命周期 / HTTP 访问 / 工具调用），Info 及以上 */
    Mcp("MCP"),
    ;

    /**
     * 从缓冲里取日志时用的最低级别。
     *
     * 取少了后面再筛就晚了（拿不到已经被过滤掉的条目）。
     */
    val minLevel: LogLevel
        get() = when (this) {
            All -> LogLevel.Verbose
            Info, Mcp -> LogLevel.Info
            Error -> LogLevel.Error
        }

    fun matches(entry: LogEntry): Boolean = when (this) {
        All -> true
        Info -> entry.level.ordinal >= LogLevel.Info.ordinal
        Error -> entry.level.ordinal >= LogLevel.Error.ordinal
        Mcp -> isMcpTag(entry.tag) && entry.level.ordinal >= LogLevel.Info.ordinal
    }

    companion object {
        /**
         * MCP 侧的 tag 前缀：`McpHost`（生命周期）、`McpHttp`（访问日志）、
         * `McpTool`（工具调用）。
         *
         * 用前缀而不是白名单：以后 MCP 那边新增日志 tag 不用回来改这里。
         */
        const val MCP_TAG_PREFIX = "Mcp"

        fun isMcpTag(tag: String): Boolean = tag.startsWith(MCP_TAG_PREFIX)

        /** 筛选条里的选项，顺序就是展示顺序。 */
        val options: List<LogFilter> = listOf(All, Info, Error, Mcp)
    }
}
