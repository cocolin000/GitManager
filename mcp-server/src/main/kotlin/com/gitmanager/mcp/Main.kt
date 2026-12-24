package com.gitmanager.mcp

import com.gitmanager.github.DeviceFlowClient
import com.gitmanager.github.GithubConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.PrintStream
import java.util.concurrent.TimeUnit

/**
 * 入口：stdio 传输的 MCP 服务端。
 *
 * # 一条必须守住的规矩
 *
 * **stdout 只能出现合法的 MCP 消息**（规范原文：The server MUST NOT write
 * anything to its stdout that is not a valid MCP message）。
 * 所有日志一律走 stderr —— 写错一行日志到 stdout，客户端就会解析失败，
 * 而表现是「服务端启动了但永远没有响应」，极难排查。
 *
 * # 令牌来源
 *
 * 读环境变量 `GITHUB_TOKEN`（或 gh CLI 用的 `GH_TOKEN`）。
 * 不能读 App 里的那份 —— 它在 Android 的 EncryptedSharedPreferences 里，
 * 桌面 JVM 够不到。
 */
private fun logStderr(msg: String) {
    System.err.println("[gitmanager-mcp] $msg")
}

fun main(args: Array<String>) {
    when {
        args.contains("--version") -> {
            // 版本信息也走 stdout 是没问题的：此时不是协议会话
            System.out.println("gitmanager-mcp $SERVER_VERSION")
            return
        }
        args.contains("--help") || args.contains("-h") -> {
            printUsage()
            return
        }
    }

    val token = resolveToken()
    if (token == null) {
        logStderr("未找到 GitHub 令牌。")
        logStderr("请设置环境变量 GITHUB_TOKEN（GitHub Personal Access Token），例如：")
        logStderr("  export GITHUB_TOKEN=ghp_xxxxxxxxxxxx")
        logStderr("然后在 MCP 客户端配置里把该变量传进来（多数客户端支持 env 字段）。")
        kotlin.system.exitProcess(1)
    }

    val useDoh = System.getenv("GITMANAGER_MCP_DOH")?.lowercase() !in setOf("0", "false", "off")

    // 允许覆盖 API 地址（镜像/代理）。
    // 国内直连 api.github.com 有时不稳，和 App 里一样留这个口子。
    val apiBase = System.getenv("GITMANAGER_MCP_API_BASE")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val config = if (apiBase != null) {
        GithubConfig(apiBaseUrl = apiBase, uploadsBaseUrl = apiBase, useDoh = useDoh)
    } else {
        GithubConfig(useDoh = useDoh)
    }
    if (apiBase != null) logStderr("API 地址已覆盖为 $apiBase")
    val http = buildHttpClient(useDoh)

    val env = ToolEnv(token = token, config = config, httpClient = http)
    val registry = ToolContext(env).registry()

    val server = McpServer(
        registry = registry,
        serverName = SERVER_NAME,
        serverVersion = SERVER_VERSION,
        instructions = INSTRUCTIONS,
        log = { logStderr(it) },
    )

    logStderr("已启动，工具数 ${registry.all().size}，DoH=${if (useDoh) "开" else "关"}")

    serveStdio(server, ::logStderr)
}

/**
 * stdio 主循环：按行读 JSON-RPC，处理完写回。
 *
 * 用 `\n` 分隔消息（规范要求），逐条处理、逐条 flush。
 *
 * 流作为参数传入（而不是直接用 System.in/out）是为了能在测试里
 * 用内存流跑完整的握手 —— 「stdout 里混进了非协议内容」这类问题
 * 只有真的读一遍输出才能发现。
 */
internal fun serve(
    server: McpServer,
    reader: BufferedReader,
    out: PrintStream,
    log: (String) -> Unit,
) {
    while (true) {
        val line = reader.readLine() ?: break
        if (line.isBlank()) continue

        val response: JsonObject? = try {
            val req = parseRpcRequest(line)
            if (req == null) {
                log("无法解析的请求：${line.take(200)}")
                rpcError(null, RpcError.PARSE_ERROR, "无法解析 JSON-RPC 请求")
            } else {
                runBlocking { server.handle(req) }
            }
        } catch (e: Exception) {
            log("处理请求异常：${e.message}")
            rpcError(null, RpcError.INTERNAL_ERROR, "服务端内部错误")
        }

        // 通知的响应是 null —— 绝不能写任何东西回去
        if (response != null) {
            // 手动拼 \n 而不是 println：println 用平台行分隔符，
            // Windows 下会变成 \r\n
            out.print(Json.encodeToString(JsonElement.serializer(), response) + "\n")
            out.flush()
        }
    }
    log("stdin 已关闭，退出")
}

/** 生产入口用的流：stdin 按 UTF-8 读，stdout 按 UTF-8 写。*/
private fun serveStdio(server: McpServer, log: (String) -> Unit) {
    val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    // 显式用 UTF-8 输出：MCP 要求 UTF-8，而 Windows 下 System.out 默认是 GBK
    val out = PrintStream(FileOutputStream(FileDescriptor.out), false, "UTF-8")
    serve(server, reader, out, log)
}

private fun resolveToken(): String? =
    (System.getenv("GITHUB_TOKEN") ?: System.getenv("GH_TOKEN"))
        ?.trim()
        ?.takeIf { it.isNotBlank() }

private fun buildHttpClient(useDoh: Boolean): OkHttpClient =
    DeviceFlowClient.defaultClient(useDoh = useDoh).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

private fun printUsage() {
    println(
        """
        gitmanager-mcp $SERVER_VERSION — Git 管理器的 MCP 服务端（stdio）

        用法：
          java -jar gitmanager-mcp.jar

        环境变量：
          GITHUB_TOKEN          必填。GitHub Personal Access Token
          GH_TOKEN              可选。未设置 GITHUB_TOKEN 时的备选变量名
          GITMANAGER_MCP_DOH    可选。设为 0 关闭 DoH 解析（默认开启）
          GITMANAGER_MCP_API_BASE 可选。覆盖 API 地址（镜像/代理）

        在 MCP 客户端（Claude Desktop / Cline 等）里配置：
          {
            "mcpServers": {
              "gitmanager": {
                "command": "java",
                "args": ["-jar", "/path/to/gitmanager-mcp.jar"],
                "env": { "GITHUB_TOKEN": "ghp_xxx" }
              }
            }
          }

        注意：所有工具都是**只读**的，不会修改任何仓库数据。
        """.trimIndent()
    )
}

private const val SERVER_NAME = "gitmanager-mcp"
private const val SERVER_VERSION = "1.0.0"

private const val INSTRUCTIONS =
    "Git 管理器（GitHub）只读工具集：查询仓库、分支、提交、文件、Issue、Release、Pages 状态。" +
        "所有工具均为只读，不会修改任何数据。令牌通过 GITHUB_TOKEN 环境变量提供。"
