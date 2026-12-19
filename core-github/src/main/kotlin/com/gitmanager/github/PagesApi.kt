package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 一个 GitHub Pages 站点。
 *
 * 注意：**Pages 站点即使来自私有仓库也是公开可访问的**（官方原文：
 * "GitHub Pages sites are publicly available on the internet, even if the
 * repository for the site is private"）。所以这里没有"是否公开"的开关，
 * 只有 [public] 这个由 GitHub 自己给出的只读标志。
 */
@Serializable
data class PagesSite(
    val url: String? = null,
    /** 用户可访问的站点地址，如 https://owner.github.io/repo/ */
    @SerialName("html_url") val htmlUrl: String? = null,
    /** built / building / errored；未构建过时为 null */
    val status: String? = null,
    /** legacy（GitHub 自己构建）/ workflow（要仓库里有 Actions）*/
    @SerialName("build_type") val buildType: String? = null,
    val cname: String? = null,
    @SerialName("https_enforced") val httpsEnforced: Boolean = false,
    val source: PagesSource? = null,
    val public: Boolean = true,
) {
    /** 中文状态文案。 表示还没构建过。*/
    val statusText: String
        get() = when (status) {
            "built" -> "已发布"
            "building" -> "构建中"
            "errored" -> "构建失败"
            else -> "尚未构建"
        }

    val isBuilding: Boolean get() = status == "building"
    val isErrored: Boolean get() = status == "errored"
}

@Serializable
data class PagesSource(
    val branch: String = "",
    /** 只会是 "/" 或 "/docs"（GitHub 的硬限制）*/
    val path: String = "/",
) {
    /**
     * 目录的中文展示。
     *
     * 根目录显示成「根目录」而不是 "/"：一屏里出现两个 lone slash
     * 很容易和 URL 里的斜杠混淆。
     */
    val pathLabel: String get() = if (path == "/" || path.isBlank()) "根目录" else path
}

/** 最近一次构建。用于回答"点了部署之后到底好了没"。*/
@Serializable
data class PagesBuild(
    val url: String? = null,
    val status: String? = null,
    val error: PagesBuildError? = null,
    val duration: Long = 0,
) {
    val statusText: String
        get() = when (status) {
            "built" -> "构建完成"
            "building" -> "构建中"
            "errored" -> "构建失败"
            else -> "未知状态"
        }
}

@Serializable
data class PagesBuildError(val message: String? = null)

/**
 * GitHub Pages 相关接口。
 *
 * # 这类端点的能力边界（决定了整个"部署页面"功能长什么样）
 *
 * Pages API **只能配置站点，不能上传文件**。它的作用是指定
 * 「用哪个分支的哪个目录作为站点源」，文件本身必须已经在仓库里。
 *
 * 这也是为什么本 App 的"部署页面"只做配置、不做上传：
 * 文件从云端仓库现有的内容里取，用户先提交文件、再来点启用。
 *
 * # 两个最容易写错的地方
 *
 * 1. [get] 的 404 是**正常状态**，不是错误 —— 表示这个仓库还没启用
 *    Pages。当成异常处理会让每个未部署的仓库都显示"加载失败"。
 *
 * 2. 免费账号在私有仓库上启用 Pages 会被 403 拒绝，GitHub 回的是
 *    英文 billing 文案。必须翻译，否则用户只会看到一个看不懂的 403。
 */
class PagesApi(
    private val config: GithubConfig,
    private val tokenProvider: () -> String?,
    private val httpClient: OkHttpClient = SharedHttpClient.get(),
) {

    /**
     * 查站点。
     *
     * @return null 表示**从未启用**（404），这是正常状态而非错误
     */
    suspend fun get(owner: String, repo: String): PagesSite? = withContext(Dispatchers.IO) {
        val resp = execute(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/pages")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .get()
                .build()
        )
        // 404 = 没有 Pages 站点。这个分支必须在这里吃掉，
        // 否则调用方无法区分"没部署"和"出错了"
        if (resp.code == 404) return@withContext null
        if (resp.code !in 200..299) throw mapError(resp)
        decodeSite(resp.body)
    }

    /**
     * 启用 Pages。
     *
     * @param branch 必须是仓库已存在的分支
     * @param path 只能是 "/" 或 "/docs"（见 [validatePath]）
     */
    suspend fun enable(
        owner: String,
        repo: String,
        branch: String,
        path: String = DEFAULT_PATH,
    ): PagesSite = withContext(Dispatchers.IO) {
        validatePath(path)
        validateBranch(branch)

        // 显式指定 legacy（GitHub 自己构建）。
        //
        // workflow 模式要求仓库里有 GitHub Actions workflow 文件，
        // 没有的话**静默不发布**且不报错 —— 用户看到的永远是空白站点，
        // 且没有任何错误信息可以排查。legacy 只要有文件就能发布。
        val body = """{"source":{"branch":${jsonString(branch)},"path":${jsonString(path)}},"build_type":"legacy"}"""

        val resp = execute(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/pages")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .post(body.toRequestBody(JSON))
                .build()
        )
        if (resp.code !in 200..299) throw mapError(resp)
        decodeSite(resp.body)
    }

    /**
     * 改已启用站点的配置。
     *
     * 201 之外的 2xx 也接受：不同 GitHub 版本对这个端点返回 204 或 200。
     */
    suspend fun update(
        owner: String,
        repo: String,
        branch: String,
        path: String = DEFAULT_PATH,
    ) = withContext(Dispatchers.IO) {
        validatePath(path)
        validateBranch(branch)

        val body = """{"source":{"branch":${jsonString(branch)},"path":${jsonString(path)}}}"""

        val resp = execute(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/pages")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .put(body.toRequestBody(JSON))
                .build()
        )
        if (resp.code !in 200..299) throw mapError(resp)
    }

    /**
     * 停用 Pages。
     *
     * 成功返回 204 且**没有响应体** —— 按 JSON 解析会误判成失败。
     */
    suspend fun disable(owner: String, repo: String) = withContext(Dispatchers.IO) {
        val resp = execute(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/pages")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .delete()
                .build()
        )
        // 404 也当成功：目标状态是"没有站点"，已经没有了就没必要报错
        // （重复点击、或别处刚停用过）
        if (resp.code == 404) return@withContext
        if (resp.code !in 200..299) throw mapError(resp)
    }

    /** 最近一次构建。没有构建记录时返回 null。*/
    suspend fun latestBuild(owner: String, repo: String): PagesBuild? =
        withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/pages/builds/latest")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .get()
                    .build()
            )
            if (resp.code == 404) return@withContext null
            if (resp.code !in 200..299) throw mapError(resp)
            runCatching {
                DeviceFlowClient.defaultJson().decodeFromString(PagesBuild.serializer(), resp.body)
            }.getOrNull()
        }

    // ---------- 内部 ----------

    private fun decodeSite(body: String): PagesSite = runCatching {
        DeviceFlowClient.defaultJson().decodeFromString(PagesSite.serializer(), body)
    }.getOrElse {
        throw AuthError.Other("Pages 响应解析失败：${Redact.errorSummary(body)}")
    }

    /**
     * 目录白名单。
     *
     * GitHub 写死了只允许 "/" 或 "/docs"。传 "public"、"dist" 之类会被
     * 422 拒绝，而 422 的报错只有一句 "Validation Failed"，用户完全
     * 不知道该怎么办 —— 所以在发请求前就拦住，把可选值直接说出来。
     */
    private fun validatePath(path: String) {
        if (path != "/" && path != DOCS_PATH) {
            throw AuthError.Other(
                "发布目录只能是根目录（/）或 /docs，GitHub Pages 不支持其他目录"
            )
        }
    }

    private fun validateBranch(branch: String) {
        if (branch.isBlank()) {
            throw AuthError.Other("请选择要发布的分支")
        }
    }

    private fun jsonString(raw: String): String = buildString {
        append('"')
        for (c in raw) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
        append('"')
    }

    private fun token(): String =
        tokenProvider() ?: throw AuthError.BadCredentials("未登录")

    private data class RawResponse(val code: Int, val body: String)

    private fun execute(request: Request): RawResponse = try {
        httpClient.newCall(request).execute().use { r ->
            RawResponse(r.code, r.body?.string().orEmpty())
        }
    } catch (e: UnknownHostException) {
        throw AuthError.Network("无法解析 api.github.com，请检查网络或镜像设置", e)
    } catch (e: SocketTimeoutException) {
        throw AuthError.Network("请求超时", e)
    } catch (e: SSLException) {
        throw AuthError.Network("TLS 握手失败（代理/镜像证书问题）", e)
    } catch (e: IOException) {
        throw AuthError.Network("网络错误：${e.message}", e)
    } catch (e: CancellationException) {
        throw e
    }

    /**
     * 错误映射。
     *
     * 和 [RepoDetailApi.mapError] 分开写而不是共用，因为 Pages 的 403
     * 有两条完全不同的含义，而其中一条（套餐不支持私有仓库）**必须
     * 给出可操作的文案**：
     *
     * - 免费账号的私有仓库 → 明确说"换公开仓库或升级套餐"
     * - 其它 403 → 权限/速率问题
     */
    private fun mapError(resp: RawResponse): AuthError {
        val lower = resp.body.lowercase()
        return when (resp.code) {
            401 -> AuthError.BadCredentials("Token 已失效，请重新登录")
            403 -> when {
                lower.contains("rate limit") ->
                    AuthError.RateLimited("API 限额已用尽，请稍后再试")

                // GitHub 的原文类似：
                // "Your billing plan does not support private pages."
                lower.contains("billing") || lower.contains("plan") ||
                    lower.contains("private pages") ->
                    AuthError.InsufficientScope(
                        "免费账号的私有仓库无法使用 GitHub Pages，请换成公开仓库或升级套餐"
                    )

                // 组织策略禁用 Pages、或缺少 admin 权限
                lower.contains("admin") || lower.contains("permission") ->
                    AuthError.InsufficientScope(
                        "权限不足：只有仓库管理员才能配置 Pages"
                    )

                else -> AuthError.InsufficientScope("权限不足，无法配置 Pages")
            }
            // 409 常见于"已经启用过"——重复点启用会命中
            409 -> AuthError.Other("该仓库已经启用了 Pages，请改为更新配置")
            422 -> AuthError.Other("请求被拒绝：${validationMessage(resp.body)}")
            404 -> AuthError.Other("仓库不存在或无权访问")
            429 -> AuthError.RateLimited()
            in 500..599 -> AuthError.Network("GitHub 服务端错误 ${resp.code}")
            else -> AuthError.Other("HTTP ${resp.code}：${Redact.errorSummary(resp.body)}")
        }
    }

    /** 提取 422 的字段级原因（与 RepoDetailApi 同一套解析）。*/
    private fun validationMessage(body: String): String {
        val parsed = runCatching {
            DeviceFlowClient.defaultJson().parseToJsonElement(body).jsonObject
        }.getOrNull()
        if (parsed != null) {
            val parts = (parsed["errors"] as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val field = (o["field"] as? JsonPrimitive)?.content
                val msg = (o["message"] as? JsonPrimitive)?.content
                when {
                    !field.isNullOrBlank() && !msg.isNullOrBlank() -> "$field：$msg"
                    !msg.isNullOrBlank() -> msg
                    else -> null
                }
            }.orEmpty()
            if (parts.isNotEmpty()) return parts.joinToString("；")
            (parsed["message"] as? JsonPrimitive)?.content
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return Redact.errorSummary(body)
    }

    companion object {
        const val DEFAULT_PATH = "/docs"
        const val DOCS_PATH = "/docs"
        const val ROOT_PATH = "/"

        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * 进入"部署页面"前能否继续。
         *
         * 免费账号的私有仓库必然 403（官方文档："If the account that owns
         * the repository uses GitHub Free..., the repository must be public"），
         * 所以在这里就拦住，不让用户走到发请求那一步再看到错误。
         *
         * 抽成函数是有意的：这是个安全/权限判断，写错的表现是"入口可点"，
         * 界面看不出异常，只能靠测试盯住。
         */
        fun canDeploy(repoIsPrivate: Boolean): Boolean = !repoIsPrivate
    }
}
