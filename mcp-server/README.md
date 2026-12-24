# gitmanager-mcp

`Git管理器` 的 **MCP（Model Context Protocol）服务端**：把 GitHub 的只读查询能力
暴露给 AI 客户端（Claude Desktop、Cline、Cherry Studio 等）。

它是一个**纯 JVM 模块**，复用 `core-github`（GitHub API）与 `core-git`（JGit），
不带任何 Android 依赖。

同一个模块有两种运行方式：

| 形态 | 平台 | 工具 |
| --- | --- | --- |
| **App 内嵌**（Streamable HTTP，默认 8848 端口） | 手机 | GitHub 只读 14 个 + **本地仓库 24 个**（7 只读 / 17 写） |
| **桌面 jar**（stdio，`java -jar`） | 电脑 | GitHub 只读 14 个 |

本地仓库那 24 个只在 App 里注册：桌面进程和手机里的仓库不是一回事，
挂上去只会让人以为「能操作手机上的仓库」（见 `ToolContext.registry`）。

**鉴权**：App 内嵌的服务默认要求 `Authorization: Bearer <令牌>`，每次请求实时校验
（改令牌/关掉都是立刻生效，不用重启服务）。设置页里可以关掉令牌校验 ——
关掉后能连到该端口的设备都能调用，日志里会留一条警告，风险自负。
客户端配置（`mcpServers` 那段 JSON）在设置页的地址卡片里直接展示，一个按钮一键复制。

---

## 快速开始

### 1. 构建

```bash
./gradlew :mcp-server:fatJar
# 产物：mcp-server/build/libs/gitmanager-mcp.jar（约 8.6 MB，含全部依赖：JGit 等）
```

### 2. 准备令牌

需要一个 GitHub Personal Access Token（classic 或 fine-grained 均可）。

只读场景推荐最小权限：

| 权限 | 用途 |
| --- | --- |
| `public_repo`（classic `repo`） | 读取私有仓库、Issue、Release |
| `read:user` | 读取账号信息 |

> ⚠️ 令牌是**明文**存在 MCP 客户端配置里的。建议单独创建一个只读令牌，
> 不要用带写权限的主令牌。

### 3. 配置 MCP 客户端

```json
{
  "mcpServers": {
    "gitmanager": {
      "command": "java",
      "args": ["-jar", "/绝对路径/mcp-server/build/libs/gitmanager-mcp.jar"],
      "env": {
        "GITHUB_TOKEN": "ghp_xxxxxxxxxxxx"
      }
    }
  }
}
```

重启客户端后即可在工具列表里看到 14 个只读工具。

---

## 环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `GITHUB_TOKEN` | 是 | GitHub Personal Access Token |
| `GH_TOKEN` | 否 | 未设置 `GITHUB_TOKEN` 时的备选（gh CLI 惯例） |
| `GITMANAGER_MCP_DOH` | 否 | 设为 `0` 关闭 DoH 解析。默认开启 —— 国内 DNS 常被投毒，系统 DNS 解析 github.com 会拿到假 IP |
| `GITMANAGER_MCP_API_BASE` | 否 | 覆盖 API 地址（镜像/代理） |

---

## GitHub 只读工具（14 个，App 与桌面版都有）

| 工具 | 说明 |
| --- | --- |
| `get_current_user` | 当前令牌对应的账号（也可用来确认令牌是否有效） |
| `get_rate_limit` | 剩余额度。**core 与 search 是两个独立池**（search 只有 30/min） |
| `list_repos` | 可访问的仓库（含私有、协作、组织） |
| `search_repos` | 仓库搜索（支持 GitHub 搜索语法） |
| `list_starred` | 点过星的仓库 |
| `list_branches` | 分支列表 |
| `list_commits` | 提交记录（可指定分支/分页） |
| `get_readme` | README 原文 |
| `list_files` | 目录内容浏览 |
| `read_file` | 文件内容（base64 已解码） |
| `list_issues` | Issue 列表（**已过滤 PR**） |
| `get_issue` | Issue 详情（含正文） |
| `list_releases` | 发行版列表（含资产） |
| `get_pages_status` | GitHub Pages 状态与最近一次构建 |

**桌面版没有任何写操作**（无创建/删除/修改）。这是刻意的 —— 见下面「设计取舍」。

---

## 本地仓库工具（只在 App 内提供）

让 AI 通过 App 做**代码版本管理**：看状态 → 暂存 → 提交 → 推上去。
操作的是手机上真实的工作区（`core-git` / JGit），不是 GitHub 的接口。

`repo` 参数可以传绝对路径或最近列表里的仓库名；**不传 = App 当前打开的那个仓库**，
不确定先调 `list_local_repos`。

### 只读（始终可用）

| 工具 | 说明 |
| --- | --- |
| `list_local_repos` | App 打开过的仓库（含当前分支、哪个是当前仓库） |
| `repo_status` | 分支 / HEAD / 领先落后 / 每个文件的状态 / 是否在合并变基中 |
| `repo_diff` | 工作区未提交改动的 unified diff（未跟踪文件单列） |
| `repo_log` | 提交历史（分页） |
| `repo_list_branches` | 本地与远程分支、上游、ahead/behind |
| `file_list` | 列工作区某个目录（跳过 `.git`） |
| `file_read` | 读工作区文件文本（二进制拒绝，>256KB 截断） |

### 写（要用户在 App 里打开「允许写操作」才注册）

**日常提交**

| 工具 | 说明 |
| --- | --- |
| `git_stage` | 暂存指定文件或全部 |
| `git_unstage` | 取消暂存 |
| `git_commit` | 提交（message 必填，身份取参数 → 仓库配置 → App 记住的） |
| `git_create_branch` | 建分支（默认建完切过去） |
| `git_checkout_branch` | 切换分支 |
| `git_fetch` | 拉取远端引用（不动工作区） |
| `git_push` | 推送；`force=true` 是强制推送（**标了 destructiveHint**） |

**从零开始**（远端建仓库 → 克隆 → 接上本地已有的）

| 工具 | 说明 |
| --- | --- |
| `create_repo` | 在当前账号下建 GitHub 仓库（`POST /user/repos`） |
| `clone_repo` | 克隆到手机（默认 Download/GitManager），成功后自动登记进最近列表 |
| `repo_connect` | 把手机上已有的 git 仓库登记进 App |
| `repo_set_remote` | 给本地仓库设/改远端（owner/repo 简写自动归一化成 https） |

**写文件**（没有这一组，AI 改不了任何代码，只能提交别人改的）

| 工具 | 说明 |
| --- | --- |
| `file_write` | 写/覆盖工作区文本文件（自动建父目录，≤2MB） |
| `file_delete` | 删工作区文件（不可恢复；安全密码生效时直接拒绝） |

**发布**

| 工具 | 说明 |
| --- | --- |
| `git_tag_create` | 本地打标签（默认 HEAD，附注标签） |
| `git_push_tags` | 推全部标签（发布前必须，否则 GitHub 会在默认分支头自己建 tag） |
| `create_release` | 建 Release（owner/repo 从本地 origin 解析，不用手填） |
| `upload_asset` | 传附件（APK 自动用 `application/vnd.android.package-archive`，可改名） |

**完整的"从零发一版"链路**：

```
create_repo → clone_repo → file_write(改代码) → repo_status →
git_stage → git_commit → git_push → git_tag_create → git_push_tags →
create_release → upload_asset
```

**路径安全**：`file_*` 的路径一律 `canonicalFile` 解析后校验前缀，
`../` 逃逸、绝对路径、指向仓库外的软链、`.git/` 下的文件全部拒绝。

写工具的三条约束：

1. **开关**：不开「允许写操作」时它们根本不会注册（tools/list 里看不到）。
   开关**不持久化**，App 重启或关掉服务就自动回到只读。
2. **高危拦截**：`force=true` 的 push、`file_delete` 会在 App 的 `DangerGuard`
   判定需要验证时**直接拒绝** —— MCP 没有弹窗，没法输安全密码，
   放行等于把防护对 AI 敞开。
3. **互斥**：所有 git 路径都过 `RepoLocks` 同一把锁（App 的 gitThread 也在上面）。
   拿不到锁就回「仓库正被占用」，不会挂到超时 —— JGit 不是线程安全的。
   网络的几秒到几分钟（clone、建 release、传附件）**不持锁**。

---

## 调用日志

每次 MCP 调用都会留痕，写到 App 的「运行日志」页（Info 级，也会落盘），
分两个 tag：

| tag | 记什么 | 例子 |
| --- | --- | --- |
| `McpHttp` | 传输层访问日志：一次 HTTP 调用一行 —— 方法、路径、状态码、耗时、来源地址 | `POST /mcp → 200（23ms）来自 127.0.0.1` |
| `McpTool` | 协议层与工具执行：`initialize`（客户端身份 + 协商版本）、`tools/list`（工具数）、每次 `tools/call`（工具名 + 入参摘要 + 耗时 + 结果大小或错误） | `工具 git_push 成功（412ms）：{"repo":"…"} → 116 字符` |

失败路径一样记：未知工具、缺 `name`、未实现的方法、参数错误、执行失败（都带耗时）；
401/403/404 走 `McpHttp`。这样"AI 到底调了什么、为什么不成功"能直接翻日志。

**不记令牌**：访问日志只记方法和路径，不记请求头（`Authorization` 里是令牌）。

## 设计取舍

### 为什么手写 JSON-RPC，不用官方 Kotlin SDK

官方 `io.modelcontextprotocol:kotlin-sdk` 要求 Kotlin 2.2+ 的 stdlib，
而本项目固定在 **Kotlin 1.9.22**（还牵着 AGP 8.2 + Compose 1.5.10）。
Kotlin 编译器读不了更新版本的 metadata，所以用不了。

为一个协议层去升级整条工具链，风险和收益不成比例。

而 MCP 的 tools 能力实际只用到 4 个 JSON-RPC 方法
（`initialize` / `tools/list` / `tools/call` / `ping`），
所以这里手写，只依赖项目已有的 `kotlinx-serialization`。

### 为什么桌面版只有只读工具，App 里却有写工具

MCP 工具是**被 AI 自主调用**的。App 里的那些防护
（安全密码、打字确认）在没有 UI 的 MCP 场景**全部失效** ——
模型误读用户意图时，用户根本没有机会按「取消」。

所以写能力被拆开、按通道分别管：

- **桌面 jar**：谁把它调起来的未必清楚，一律只读。
- **App 内嵌**：写工具先过「允许写操作」开关（有安全密码要验），
  而且只开放**可逆**的 git 操作（暂存/提交/分支/推送）。
  删除类（`delete_repo`、删分支、`reset`）**故意没开**。

界面（`McpServerScreen`）上每个工具还有独立开关 —— 停用后该工具不出现在 tools/list 里。

### 为什么 stdout 一条杂音都不能有

MCP 规范：**server MUST NOT write anything to stdout that is not a valid
MCP message**。所有日志走 stderr。

只要有一行日志漏到 stdout，客户端就解析失败，而现象是
「服务端启动了但永远没响应」—— 没有任何错误提示，几乎无法排查。
`StdioSessionTest` 就是为了守住这条。

### 为什么令牌读环境变量

App 里令牌存在 Android 的 `EncryptedSharedPreferences`，
桌面 JVM 读不到。所以 MCP 服务端有独立的令牌来源。

---

## 测试

```bash
./gradlew :mcp-server:test
```

| 测试类 | 覆盖 |
| --- | --- |
| `JsonRpcTest` | JSON-RPC 编解码、通知识别（无 id / id:） |
| `McpServerTest` | initialize 版本协商、通知不响应、未知方法、tools/call 的错误分级 |
| `ToolRegistryTest` | 14 个真实工具的 schema 自洽性（名合规、required ⊆ properties） |
| `ArgsTest` | 入参校验与面向模型的错误文案 |
| `StdioSessionTest` | 端到端 stdio 会话：输出逐行校验为合法 JSON-RPC、无杂音 |
| `ToolsWiringTest` | MockWebServer 验证真实工具发出的请求与响应投影 |
| `GitToolsTest` | 本地仓库工具：注册条件、仓库解析、status/diff/log、stage/commit/分支、force push 拦截（真 JGit，临时目录） |

---

## 模块结构

```
mcp-server/
├── build.gradle                  # fatJar 任务
└── src/main/kotlin/com/gitmanager/mcp/
    ├── Main.kt                   # 入口、stdio 主循环
    ├── JsonRpc.kt                # JSON-RPC 2.0 编解码
    ├── McpServer.kt              # 协议分发 + 异常翻译
    ├── ToolRegistry.kt           # 工具注册表
    ├── ToolSchema.kt             # JSON Schema 构建
    ├── Args.kt                   # 入参校验
    ├── ToolContext.kt            # ToolEnv 组装（core-github 客户端 + RepoSource）
    ├── RepoSource.kt             # 本地仓库来源 / repo 参数解析 / DangerPolicy
    └── tools/                    # GitHub 只读 14 个 + 本地仓库 12 个
        ├── AccountTools.kt
        ├── RepoTools.kt
        ├── RepoContentTools.kt
        ├── IssueTools.kt
        ├── ReleaseTools.kt
        ├── PagesTools.kt
        ├── GitReadTools.kt       # 本地仓库只读（5）
        ├── GitWriteTools.kt      # 本地仓库写（7，需 App 打开写开关）
        ├── LocalRepoTools.kt     # 建仓库 / clone / connect / set_remote（4）
        ├── RepoFileTools.kt      # 工作区文件读写（只读 2 + 写 2）
        └── PublishTools.kt       # 标签 / Release / 传附件（4）
```

---

## 排错

| 现象 | 原因 |
| --- | --- |
| 客户端一直在 loading，日志无输出 | 先确认 `java -version` ≥ 17 |
| `未找到 GitHub 令牌` | `env` 里的 `GITHUB_TOKEN` 没传进来 |
| `GitHub 凭据无效或已过期` | 令牌过期或被吊销 |
| `GitHub API 限额已用尽` | 等重置；搜索有独立的 30/min 限额 |
| 连不上 api.github.com | 设 `GITMANAGER_MCP_DOH=0` 试一下（DoH 在某些网络下不可用） |
