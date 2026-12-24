package com.gitmanager.git

/**
 * 工作区里一个文件的 git 状态。
 *
 * 对应 `git status --porcelain` 的两列（暂存区状态 / 工作区状态），
 * 但简化成一个枚举 —— 手机上用户只关心「这个文件现在是什么情况」，
 * 不关心它在哪一列。需要分列信息时用 [isStaged] / [hasUnstaged]。
 */
enum class FileState(val label: String) {
    /** 未跟踪：新文件，git 还不知道它 */
    Untracked("未跟踪"),

    /** 已修改：已跟踪且内容变了 */
    Modified("已修改"),

    /** 已删除：工作区删了但没 stage */
    Deleted("已删除"),

    /** 新增并已暂存 */
    Added("已新增"),

    /** 重命名 */
    Renamed("已重命名"),

    /** 冲突：合并时两边都改了同一个文件 */
    Conflicting("冲突"),

    /** 已暂存（内容与 HEAD 相同，只改了索引） */
    Staged("已暂存"),
}

/**
 * 一个待提交/待处理的文件。
 *
 * @param path 相对仓库根的路径，git 里永远用 `/` 分隔
 * @param state 主要状态
 * @param staged 是否已在暂存区
 * @param hasUnstaged 是否还有未暂存的改动（暂存后又改了）
 */
data class FileStatus(
    val path: String,
    val state: FileState,
    val staged: Boolean,
    val hasUnstaged: Boolean = false,
) {
    val fileName: String get() = path.substringAfterLast('/')
    val dirName: String get() = path.substringBeforeLast('/', "")
}

/**
 * 一次提交的摘要（列表用，不含 diff 正文）。
 *
 * @param sha 完整哈希
 * @param shortSha 7 位短哈希，界面上显示这个
 */
data class CommitSummary(
    val sha: String,
    val shortSha: String,
    val message: String,
    val authorName: String,
    val authorEmail: String,
    val timeMillis: Long,
) {
    /** 提交标题（message 第一行） */
    val subject: String get() = message.lineSequence().firstOrNull()?.trim().orEmpty()

    /** 提交正文（标题之后的内容） */
    val body: String
        get() = message.lineSequence().drop(1).joinToString("\n").trim()
}

/** 一个文件在某个提交里的改动统计 */
data class FileDiffStat(
    val path: String,
    val changeType: ChangeType,
    val additions: Int,
    val deletions: Int,
    val binary: Boolean = false,
) {
    val displayPath: String
        get() = when (changeType) {
            ChangeType.Renamed, ChangeType.Copied -> path
            else -> path
        }
}

enum class ChangeType(val label: String) {
    Added("新增"),
    Modified("修改"),
    Deleted("删除"),
    Renamed("重命名"),
    Copied("复制"),
}

/** 一次提交的完整改动 */
data class CommitDetail(
    val summary: CommitSummary,
    val files: List<FileDiffStat>,
) {
    val totalAdditions: Int get() = files.sumOf { it.additions }
    val totalDeletions: Int get() = files.sumOf { it.deletions }
}

/**
 * 工作区未提交改动的 diff 结果。
 *
 * @param text unified diff 文本；没有改动时为空串
 * @param truncated 是否因为超过上限被截断（调用方必须把这句告诉模型，
 *   否则它会把"只看到前半段"当成"改动就这么多"）
 */
data class WorkingDiff(
    val text: String,
    val truncated: Boolean,
)

/**
 * 仓库基本状态。
 *
 * @param head 当前 HEAD 指向的提交；空仓库为 null
 * @param branch 当前分支名；游离 HEAD 时为 null
 * @param empty 是否为「刚 init，没有任何提交」的全新仓库
 */
data class RepoStatus(
    val path: String,
    val head: String?,
    val branch: String?,
    val empty: Boolean,
    val files: List<FileStatus>,
) {
    val stagedFiles: List<FileStatus> get() = files.filter { it.staged }
    val unstagedFiles: List<FileStatus> get() = files.filter { !it.staged || it.hasUnstaged }
    val canCommit: Boolean get() = stagedFiles.isNotEmpty()
}

/** init/打开仓库时校验出来的仓库健康状态 */
sealed interface OpenResult {
    data class Ok(val repo: RepoStatus) : OpenResult

    /** 目录里没有 .git */
    data object NotARepo : OpenResult

    /** 有 .git 但关键文件缺失 —— 真损坏，提示用户可重建 */
    data class Corrupt(val missing: List<String>) : OpenResult

    /** 没有存储权限 */
    data object NoPermission : OpenResult

    data class Failed(val message: String) : OpenResult
}

// ============================================================ 二期：分支/标签/储藏

/**
 * 一个分支。
 *
 * @param isRemote 是否远程分支（refs/remotes/ 下）
 * @param isCurrent 是否当前所在分支
 * @param upstream 上游追踪分支名（如 origin/main），没有则 null
 * @param ahead/behind 相对上游的领先/落后提交数；无上游时为 0
 */
data class BranchInfo(
    val name: String,
    val isRemote: Boolean,
    val isCurrent: Boolean,
    val sha: String,
    val upstream: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
) {
    /** 远程分支显示成 origin/main 这种短名 */
    val displayName: String
        get() = if (isRemote) name.substringAfter('/', name) else name
}

/** 一个标签 */
data class TagInfo(
    val name: String,
    val sha: String,
    /** 附注标签为 true（轻量标签 false） */
    val annotated: Boolean,
    val message: String? = null,
)

/** 一条储藏记录 */
data class StashEntry(
    /** stash@{n} 里的 n，用于 apply/drop */
    val index: Int,
    val message: String,
    val sha: String,
) {
    val ref: String get() = "stash@{$index}"
}

/** 一个远程地址 */
data class RemoteInfo(
    val name: String,
    val url: String,
)

/** .gitignore 预设，按项目类型区分 */
enum class IgnoreProfile(val label: String) {
    Android("Android 工程"),
    Node("Node / 前端"),
    Python("Python"),
    Minimal("通用最小集"),
}

// ============================================================ 三期：合并/变基/冲突

/**
 * 仓库当前所处的多步操作状态。
 *
 * 这个状态必须显式建模：处在合并/变基中途时，大部分普通操作（切分支、
 * 再合并）都应该被禁止，否则会把索引搞成难以恢复的中间态。
 */
enum class RepoOperation(val label: String) {
    /** 空闲，可以自由操作 */
    None("就绪"),

    /** 合并中（有冲突待解决） */
    Merging("合并中"),

    /** 变基中 */
    Rebasing("变基中"),

    /** 拣选中 */
    CherryPicking("拣选中"),

    /** 存在未合并路径（冲突） */
    ConflictsPending("有待解决的冲突"),
}

/**
 * 一个冲突文件。
 *
 * 冲突无法自动合并时，git 会往索引里写三个 stage：
 *   stage 1 = base（共同祖先）
 *   stage 2 = ours（当前分支）
 *   stage 3 = theirs（被合入的分支）
 * 缺哪个就说明那一侧没有该文件（比如对方新增、我方没有）。
 */
data class ConflictFile(
    val path: String,
    /** 是否有我方版本（stage 2） */
    val hasOurs: Boolean,
    /** 是否有对方版本（stage 3） */
    val hasTheirs: Boolean,
) {
    val fileName: String get() = path.substringAfterLast('/')
    val dirName: String get() = path.substringBeforeLast('/', "")
}

/**
 * 一次合并/变基/CherryPick 的结果。
 *
 * 用统一的 sealed 结构表达，避免上层为三个命令写三套判断。
 */
/**
 * 版本切换（reset）时工作区 / 暂存区怎么处理。
 *
 * 三档对应 git reset 的三种模式。差别只在于"HEAD 之后的那些改动留在哪儿"：
 *
 * | 模式 | HEAD | 暂存区(index) | 工作区(文件) |
 * |---|---|---|---|
 * | SOFT  | 移动 | 保留（仍是已暂存） | 保留 |
 * | MIXED | 移动 | 重置为目标的树 | 保留 |
 * | HARD  | 移动 | 重置为目标的树 | **覆盖，丢弃未提交改动** |
 *
 * 注意暂存区里的"改动"和文件内容是两件事：MIXED 之后文件还在，
 * 只是 index 不再记录它们，界面上从"已暂存"变成"未暂存"。
 */
enum class ResetMode {
    /** 只移动 HEAD，改动全部留在暂存区 —— 最适合"提交错了想重新组织提交" */
    SOFT,

    /** 移动 HEAD 并清空暂存区，文件内容不动 —— 改动退回工作区 */
    MIXED,

    /** 连工作区一起回退，未提交改动直接丢弃 —— 唯一会丢数据的模式 */
    HARD,
}

sealed interface OpResult {
    /** 成功完成，没有冲突。[message] 是给人看的结果描述 */
    data class Done(val message: String) : OpResult

    /** 有冲突，需要用户解决。[conflicts] 是冲突文件列表 */
    data class Conflicts(val message: String, val conflicts: List<ConflictFile>) : OpResult

    /** 失败（不是冲突原因） */
    data class Failed(val message: String) : OpResult
}

/** blame 的一行：内容 + 归属提交 */
data class BlameLine(
    /** 行号，从 1 开始 */
    val lineNo: Int,
    val content: String,
    val sha: String,
    val shortSha: String,
    val author: String,
    /** 提交时间（epoch 秒） */
    val time: Long,
)

/**
 * 一个子模块。
 *
 * @param path 子模块在父仓库里的相对路径
 * @param url 配置的远程地址
 * @param sha 父仓库记录的提交（未初始化时为配置里的值）
 * @param initialized .git 是否已写入（未初始化则工作区是空目录）
 * @param modified 工作区里的子模块 HEAD 是否与父仓库记录的不一致
 */
data class SubmoduleInfo(
    val path: String,
    val url: String,
    val sha: String,
    val initialized: Boolean,
    val modified: Boolean,
)

/** 冲突解决时采用哪一侧的版本 */
enum class ConflictSide(val label: String) {
    /** 当前分支的版本 */
    Ours("采用我方"),

    /** 被合入分支的版本 */
    Theirs("采用对方"),
}
