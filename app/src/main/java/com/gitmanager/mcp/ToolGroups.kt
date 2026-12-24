package com.gitmanager.mcp

/**
 * 工具分组（界面用）。
 *
 * # 为什么分组定义放在 App 而不是 mcp-server 模块
 *
 * `mcp-server` 里的工具是按**功能模块**注册的
 * （AccountTools / RepoTools / RepoContentTools / IssueTools / ReleaseTools /
 * PagesTools / GitReadTools / GitWriteTools），
 * 但注册顺序不等于展示顺序，`Tool` 本身也没有「分组」字段（桌面版不需要）。
 *
 * 放在 App 侧就只是一张常量表，改动不会波及桌面端。
 *
 * ⚠️ 加新工具忘记在这里登记，`ToolGroupsTest` 会失败 ——
 * 否则那个工具在界面上就点不到（开关不出现，等于永远启用）。
 */
object ToolGroups {

    data class Spec(val title: String, val toolNames: List<String>)

    /** 只读工具分组（默认展示）。*/
    val SPECS: List<Spec> = listOf(
        Spec("账号", listOf("get_current_user", "get_rate_limit")),
        Spec("仓库", listOf("list_repos", "search_repos", "list_starred")),
        Spec(
            "内容",
            listOf("list_branches", "list_commits", "get_readme", "list_files", "read_file")
        ),
        Spec("Issue", listOf("list_issues", "get_issue")),
        Spec("发布", listOf("list_releases")),
        Spec("Pages", listOf("get_pages_status")),
    )

    /**
     * 本地仓库（git）的只读工具。
     *
     * 单独一张表是因为它们的**存在条件不同** —— 只有给了 LocalRepos
     * （App 里）才注册；桌面 stdio 版没有这些工具，界面上也不该出现。
     */
    val LOCAL_READ_SPECS: List<Spec> = listOf(
        Spec(
            "本地仓库（只读）",
            listOf(
                "list_local_repos",
                "repo_status",
                "repo_diff",
                "repo_log",
                "repo_list_branches",
                "file_list",
                "file_read",
            ),
        ),
    )

    /**
     * 本地仓库的写操作（只有在「允许写操作」打开时才注册、才展示）。
     *
     * 单独一张表而不是混进 SPECS：这批工具的**存在与否**取决于一个
     * 开关，界面要能整组隐藏它们。
     */
    val WRITE_SPECS: List<Spec> = listOf(
        Spec(
            "本地仓库（写）",
            listOf(
                "git_stage",
                "git_unstage",
                "git_commit",
                "git_create_branch",
                "git_checkout_branch",
                "git_fetch",
                "git_push",
            ),
        ),
        Spec(
            "仓库创建与克隆",
            listOf("create_repo", "clone_repo", "repo_connect", "repo_set_remote"),
        ),
        Spec("写入文件", listOf("file_write", "file_delete")),
        Spec(
            "发布",
            listOf("git_tag_create", "git_push_tags", "create_release", "upload_asset"),
        ),
    )

    /** 所有写工具名。*/
    val WRITE_TOOL_NAMES: Set<String> = WRITE_SPECS.flatMap { it.toolNames }.toSet()

    /** 所有已登记的工具名（含本地仓库与写操作）。*/
    val registeredNames: Set<String> =
        (SPECS + LOCAL_READ_SPECS + WRITE_SPECS).flatMap { it.toolNames }.toSet()

    /** 界面上头一组（不含写操作）。*/
    val READ_SPECS: List<Spec> = SPECS + LOCAL_READ_SPECS

    fun titleOf(toolName: String): String? =
        (SPECS + LOCAL_READ_SPECS + WRITE_SPECS)
            .firstOrNull { toolName in it.toolNames }?.title

    /**
     * 把工具描述压成一行（列表里展示用）。
     *
     * 工具描述是给模型看的，是多行的完整句子；界面里一行放不下，
     * 只取第一句。
     */
    fun oneLine(description: String, maxChars: Int = 46): String {
        val first = description.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return if (first.length <= maxChars) first else first.take(maxChars - 1) + "…"
    }
}
