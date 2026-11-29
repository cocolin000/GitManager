package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

@Serializable
data class GithubUser(
    val login: String,
    val id: Long = 0,
    val name: String? = null,
    val email: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("public_repos") val publicRepos: Int = 0,
    @SerialName("total_private_repos") val totalPrivateRepos: Int? = null,
)

@Serializable
data class Repo(
    val id: Long,
    val name: String,
    @SerialName("full_name") val fullName: String,
    val private: Boolean = false,
    val fork: Boolean = false,
    val description: String? = null,
    val language: String? = null,
    @SerialName("stargazers_count") val stars: Int = 0,
    @SerialName("forks_count") val forks: Int = 0,
    @SerialName("open_issues_count") val openIssues: Int = 0,
    @SerialName("default_branch") val defaultBranch: String = "main",
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("pushed_at") val pushedAt: String? = null,
    @SerialName("clone_url") val cloneUrl: String? = null,
    @SerialName("ssh_url") val sshUrl: String? = null,
    val owner: RepoOwner? = null,
)

@Serializable
data class RepoOwner(
    val login: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
)

/**
 * GitHub REST API 客户端。
 *
 * 与 DeviceFlowClient 分开的原因：
 *  - 走不同域名（api.github.com vs github.com），可达性可能不同
 *  - 认证方式不同（Bearer token vs 无认证的 OAuth 交换）
 *  - 限流口径不同（这里 5000/h，未认证 60/h）
 */
/**
 * PAT 的格式校验。
 *
 * 放在 core 层而不是 ViewModel 里的原因：这是纯字符串规则，可单测，
 * 且未来 CLI / 桌面端也需要同一套规则。
 *
 * 注意：这里只做粗筛，不能替代服务端校验 —— 格式对但已撤销的 token
 * 仍然会被 /user 拒掉，所以必须真调一次 API 才能确认有效。
 */
object PatFormat {
    private val PATTERN = Regex(
        "(gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,})"
    )

    sealed interface Result {
        data class Valid(val token: String) : Result
        data class Invalid(val reason: String, val hint: String?) : Result
    }

    fun normalize(raw: String): Result {
        val token = raw.trim()
        if (token.isBlank()) return Result.Invalid("请输入 Token", null)

        if (token.startsWith("http://", true) || token.startsWith("https://", true)) {
            return Result.Invalid(
                "这看起来是一个网址，不是 Token",
                "请到 GitHub → Settings → Developer settings → Personal access tokens 生成。",
            )
        }

        // 用户常把文档里的示例连同 "Bearer " 一起复制
        val cleaned = token
            .removePrefix("Bearer ")
            .removePrefix("bearer ")
            .trim()

        if (!cleaned.matches(PATTERN)) {
            return Result.Invalid(
                "Token 格式不正确",
                "GitHub token 通常以 ghp_ / gho_ / ghu_ / ghs_ / github_pat_ 开头。",
            )
        }
        return Result.Valid(cleaned)
    }
}

class GithubApiClient(
    private val config: GithubConfig,
    private val tokenProvider: () -> String?,
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
    private val json: Json = DeviceFlowClient.defaultJson(),
) {

    /** 校验 token 是否有效，并区分"无效"与"网络不通"。*/
    suspend fun getCurrentUser(): GithubUser = request("/user")

    /** 列出当前用户可访问的仓库（含私有）。*/
    suspend fun listMyRepos(
        page: Int = 1,
        perPage: Int = 30,
        sort: String = "updated",
        affiliation: String = "owner,collaborator,organization_member",
    ): List<Repo> = request(
        "/user/repos?page=$page&per_page=$perPage&sort=$sort&affiliation=$affiliation"
    )

    /** 列出 stars 的仓库。*/
    suspend fun listStarred(page: Int = 1, perPage: Int = 30): List<Repo> =
        request("/user/starred?page=$page&per_page=$perPage&sort=updated")

    /** 搜索仓库（当前用户范围内）。*/
    suspend fun searchRepos(query: String, page: Int = 1, perPage: Int = 30): List<Repo> {
        val q = java.net.URLEncoder.encode("$query user:@me", "UTF-8")
        val wrapper: SearchWrapper<Repo> = request("/search/repositories?q=$q&page=$page&per_page=$perPage")
        return wrapper.items
    }

    @Serializable
    private data class SearchWrapper<T>(val items: List<T> = emptyList())

    /** 剩余限额，用于 UI 提示（未登录 60/h，登录 5000/h）。*/
    suspend fun rateLimit(): RateLimitInfo {
        val wrapper: RateLimitWrapper = request("/rate_limit")
        return wrapper.resources.core
    }

    /**
     * 完整的额度信息：核心 + 搜索 + 重置时间。
     *
     * 和 [rateLimit] 的区别是它多给了两样设置页要显示的东西：
     *  - 搜索额度（`/search/...` 有**独立**的额度池，只有 30/min，
     *    和核心额度互不影响。只显示核心额度会让人在搜索 403 时
     *    看到"还有 4800 次"而完全摸不着头脑）
     *  - 重置时间（`reset` 是 Unix 秒）。只给百分比不给"什么时候恢复"
     *    等于没说 —— 用户真正想知道的是"我还要等多久"。
     */
    suspend fun rateLimitDetail(): RateLimitDetail {
        val wrapper: RateLimitWrapper = request("/rate_limit")
        return RateLimitDetail(
            core = wrapper.resources.core,
            search = wrapper.resources.search,
        )
    }

    /** 设置页展示用的额度快照。*/
    data class RateLimitDetail(
        val core: RateLimitInfo,
        val search: RateLimitInfo,
    )

    @Serializable
    private data class RateLimitWrapper(val resources: ResourcesMap)

    @Serializable
    private data class ResourcesMap(
        val core: RateLimitInfo = RateLimitInfo(),
        val search: RateLimitInfo = RateLimitInfo(),
    )

    @Serializable
    data class RateLimitInfo(
        val remaining: Int = 0,
        val limit: Int = 0,
        /** 重置时刻，Unix 秒。0 表示服务端没给。*/
        val reset: Long = 0L,
    )

    /**
     * 创建仓库。
     *
     * 走 `POST /user/repos`。注意这里**不做自动重试**：
     * 创建是非幂等的，重试可能产生两个同名仓库（GitHub 允许同名
     * 会直接 422，但网络中断时用户已无从判断到底建成没有）。
     * 失败交给用户手动重试，他能在返回的提示里看到具体原因。
     */
    suspend fun createRepo(req: CreateRepoRequest): Repo {
        req.validate()?.let { throw AuthError.Other(it) }
        return postJson(
            pathWithQuery = "/user/repos",
            bodyJson = json.encodeToString(CreateRepoRequest.serializer(), req),
            deserializer = Repo.serializer(),
        )
    }

    /**
     * 删除仓库。
     *
     * `DELETE /repos/{owner}/{repo}`，成功返回 204 无正文。
     *
     * 这是不可恢复操作，所以调用方必须先做二次确认。
     * 不自动重试：删除是幂等的（第二次会 404），
     * 但把 404 当成功会让"其实没删掉却提示成功"变成可能，
     * 所以 404 一律按失败报出来。
     */
    suspend fun deleteRepo(fullName: String) {
        require(fullName.isNotBlank()) { "仓库全名不能为空" }
        delete("/repos/$fullName")
    }

    /**
     * 更新仓库：重命名和/或改可见性。
     *
     * `PATCH /repos/{owner}/{repo}`
     *
     * 两个操作都放在一个方法里，因为它们用的都是同一个接口，
     * 分成两个方法只会让"改名的同时也要变私有"这种情况发两次请求，
     * 中途失败就变成一半改了一半没改。
     *
     * 注意：仓库改名后 owner/repo 里的 repo 部分变了，
     * 调用方必须用返回的新 Repo 替换本地数据，否则后续请求全 404。
     */
    suspend fun updateRepo(
        fullName: String,
        newName: String? = null,
        private: Boolean? = null,
        defaultBranch: String? = null,
    ): Repo {
        require(fullName.isNotBlank()) { "仓库全名不能为空" }
        if (newName == null && private == null && defaultBranch == null) {
            throw AuthError.Other("没有要修改的内容")
        }
        newName?.let { n ->
            if (n.isBlank()) throw AuthError.Other("仓库名称不能为空")
            if (n.length > 100) throw AuthError.Other("仓库名称不能超过 100 个字符")
            if (!n.matches(Regex("^[A-Za-z0-9._-]+$"))) {
                throw AuthError.Other("仓库名称只能包含字母、数字以及 . _ - 这三个字符")
            }
        }
        // 用序列化器而不是手拼字符串：即使校验已经限制了字符集，
        // 手拼 JSON 始终是个隐患（改校验时容易忘了同步改这里）
        val body = json.encodeToString(
            UpdateRepoRequest.serializer(),
            UpdateRepoRequest(name = newName, private = private, defaultBranch = defaultBranch),
        )
        return patchJson("/repos/$fullName", body)
    }

    private suspend fun patchJson(
        pathWithQuery: String,
        bodyJson: String,
    ): Repo = withContext(Dispatchers.IO) {
        val token = tokenProvider()
            ?: throw AuthError.BadCredentials("未登录")

        val url = "${config.apiBase}${normalizePath(pathWithQuery)}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .patch(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            httpClient.newCall(request).execute()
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

        response.use { r ->
            val text = r.body?.string().orEmpty()
            if (r.isSuccessful) {
                return@withContext runCatching { json.decodeFromString(Repo.serializer(), text) }
                    .getOrElse { throw AuthError.Other("响应解析失败：${Redact.errorSummary(text)}") }
            }
            when (r.code) {
                401 -> throw AuthError.BadCredentials("Token 已失效，请重新登录")
                403 -> {
                    if (r.header("X-RateLimit-Remaining") == "0") {
                        throw AuthError.RateLimited("API 限额已用尽")
                    }
                    throw AuthError.InsufficientScope("权限不足：${Redact.errorSummary(text)}")
                }
                404 -> throw AuthError.Other("仓库不存在或无权访问")
                422 -> throw AuthError.Other(explainValidationError(text))
                429 -> throw AuthError.RateLimited()
                in 500..599 -> throw AuthError.Network("GitHub 服务端错误 ${r.code}")
                else -> throw AuthError.Other("HTTP ${r.code}：${Redact.errorSummary(text)}")
            }
        }
    }

    private suspend fun delete(pathWithQuery: String) = withContext(Dispatchers.IO) {
        val token = tokenProvider()
            ?: throw AuthError.BadCredentials("未登录")

        val url = "${config.apiBase}${normalizePath(pathWithQuery)}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .delete()
            .build()

        val response = try {
            httpClient.newCall(request).execute()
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

        response.use { r ->
            if (r.isSuccessful) return@withContext

            val text = r.body?.string().orEmpty()
            when (r.code) {
                401 -> throw AuthError.BadCredentials("Token 已失效，请重新登录")
                403 -> {
                    if (r.header("X-RateLimit-Remaining") == "0") {
                        throw AuthError.RateLimited("API 限额已用尽")
                    }
                    // 删仓库需要 delete_repo scope，这是最容易踩的坑
                    throw AuthError.InsufficientScope(
                        "权限不足：删除仓库需要 delete_repo 权限，请重新授权"
                    )
                }
                404 -> throw AuthError.Other("仓库不存在或无权访问")
                429 -> throw AuthError.RateLimited()
                in 500..599 -> throw AuthError.Network("GitHub 服务端错误 ${r.code}")
                else -> throw AuthError.Other("HTTP ${r.code}：${Redact.errorSummary(text)}")
            }
        }
    }

    private suspend inline fun <reified T> request(pathWithQuery: String): T =
        withContext(Dispatchers.IO) {
            val token = tokenProvider()
                ?: throw AuthError.BadCredentials("未登录")

            val url = "${config.apiBase}${normalizePath(pathWithQuery)}"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer $token")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .get()
                .build()

            val response = try {
                httpClient.newCall(request).execute()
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

            response.use { r ->
                val text = r.body?.string().orEmpty()

                if (r.isSuccessful) {
                    return@withContext runCatching { json.decodeFromString<T>(text) }
                        .getOrElse {
                            throw AuthError.Other("响应解析失败：${Redact.errorSummary(text)}")
                        }
                }

                when (r.code) {
                    401 -> throw AuthError.BadCredentials("Token 已失效，请重新登录")
                    403 -> {
                        // GitHub 有两种 403：限流用尽 / 权限不足。
                        // 限流时 X-RateLimit-Remaining 为 0，且可能带 Retry-After。
                        if (r.header("X-RateLimit-Remaining") == "0") {
                            val reset = r.header("X-RateLimit-Reset")
                            throw AuthError.RateLimited(
                                "API 限额已用尽" + (reset?.let { "，将在 $it 重置" } ?: "")
                            )
                        }
                        throw AuthError.InsufficientScope("权限不足：${Redact.errorSummary(text)}")
                    }
                    404 -> throw AuthError.Other("资源不存在或无权访问")
                    429 -> throw AuthError.RateLimited()
                    in 500..599 -> throw AuthError.Network("GitHub 服务端错误 ${r.code}")
                    else -> throw AuthError.Other("HTTP ${r.code}：${Redact.errorSummary(text)}")
                }
            }
        }

    /**
     * 发送带 JSON body 的 POST 请求。
     *
     * 与 [request] 分开实现而不是给它加参数：GET 和 POST 的
     * 错误语义不同（POST 需要把 422 的字段级错误原文带出来，
     * 否则用户只知道"创建失败"却不知道该改哪个字段）。
     */
    private suspend fun <T> postJson(
        pathWithQuery: String,
        bodyJson: String,
        deserializer: kotlinx.serialization.DeserializationStrategy<T>,
    ): T = withContext(Dispatchers.IO) {
        val token = tokenProvider()
            ?: throw AuthError.BadCredentials("未登录")

        val url = "${config.apiBase}${normalizePath(pathWithQuery)}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            httpClient.newCall(request).execute()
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

        response.use { r ->
            val text = r.body?.string().orEmpty()

            if (r.isSuccessful) {
                return@withContext runCatching { json.decodeFromString(deserializer, text) }
                    .getOrElse {
                        throw AuthError.Other("响应解析失败：${Redact.errorSummary(text)}")
                    }
            }

            when (r.code) {
                401 -> throw AuthError.BadCredentials("Token 已失效，请重新登录")
                403 -> {
                    if (r.header("X-RateLimit-Remaining") == "0") {
                        throw AuthError.RateLimited("API 限额已用尽")
                    }
                    throw AuthError.InsufficientScope("权限不足：${Redact.errorSummary(text)}")
                }
                // 422 是创建仓库最常见的失败：名称已存在、名称非法等。
                // 必须把服务端给的原因带出来，否则用户完全不知道该改什么。
                422 -> throw AuthError.Other(explainValidationError(text))
                404 -> throw AuthError.Other("资源不存在或无权访问")
                429 -> throw AuthError.RateLimited()
                in 500..599 -> throw AuthError.Network("GitHub 服务端错误 ${r.code}")
                else -> throw AuthError.Other("HTTP ${r.code}：${Redact.errorSummary(text)}")
            }
        }
    }

    /**
     * 把 422 的结构化错误翻成人话。
     *
     * GitHub 返回形如：
     * {"message":"Repository creation failed.","errors":[{"resource":"Repository",
     *   "code":"custom","field":"name","message":"name already exists on this account"}]}
     * 直接展示原文对用户没有帮助，这里提取 field + message。
     */
    private fun explainValidationError(text: String): String {
        val parsed = runCatching {
            json.decodeFromString(ErrorBody.serializer(), text)
        }.getOrNull()

        val detail = parsed?.errors?.firstOrNull()?.let { e ->
            val field = when (e.field) {
                "name" -> "仓库名称"
                "description" -> "描述"
                else -> e.field
            }
            if (field != null) "$field：${e.message}" else e.message
        }

        return when {
            detail != null -> detail
            parsed?.message != null -> parsed.message
            else -> Redact.errorSummary(text)
        }
    }

    @Serializable
    private data class ErrorBody(
        val message: String? = null,
        val errors: List<ErrorItem> = emptyList(),
    )

    @Serializable
    private data class ErrorItem(
        val resource: String? = null,
        val field: String? = null,
        val code: String? = null,
        val message: String? = null,
    )

    private fun normalizePath(p: String): String = if (p.startsWith("/")) p else "/$p"

    private companion object {
        val JSON_MEDIA_TYPE: okhttp3.MediaType =
            "application/json; charset=utf-8".toMediaType()
    }
}


// ===== v0.13.0 创建仓库 =====

/**
 * 创建仓库的请求参数。
 *
 * 字段名对应 GitHub `POST /user/repos` 的 body。
 * 只放了界面上真正会填的项，其余走服务端默认值 ——
 * 把没在界面上出现过的字段塞进来，等于替用户做看不见的决定。
 */
@Serializable
data class CreateRepoRequest(
    val name: String,
    val description: String? = null,
    val `private`: Boolean = false,
    /** 是否初始化 README（GitHub 会顺带创建首个提交） */
    @SerialName("auto_init") val autoInit: Boolean = false,
    /** .gitignore 模板名，如 "Android"、"Kotlin"、"Node" */
    @SerialName("gitignore_template") val gitignoreTemplate: String? = null,
    /** 许可证模板 key，如 "mit"、"apache-2.0"（GitHub 用小写连字符形式） */
    @SerialName("license_template") val licenseTemplate: String? = null,
) {
    /**
     * 本地先校验一次，避免明知会失败还发请求。
     *
     * 名称规则（产品约定）：
     *  - 长度 1-100
     *  - 只允许 ASCII 字母、ASCII 数字，以及 . _ - 三个字符
     *  - 不允许中文、全角标点、空格、/ 等
     *
     * 之所以限定 ASCII：非 ASCII 名称会生成需要百分号转义的 URL，
     * 在克隆地址、CI 配置里容易出错，直接在入口拦掉比事后排查省事。
     */
    fun validate(): String? {
        val n = name.trim()
        if (n.isEmpty()) return "请输入仓库名称"
        if (n.length > 100) return "仓库名称不能超过 100 个字符"
        // 注意用 [A-Za-z0-9] 而不是 \w：
        // Kotlin/Java 的 \w 在默认不启用 UNICODE_CHARACTER_CLASS 时
        // 只匹配 ASCII，但显式写出来更不容易被后来人误改成支持中文
        if (!n.matches(Regex("^[A-Za-z0-9._-]+$"))) {
            return "仓库名称只能包含字母、数字以及 . _ - 这三个字符"
        }
        if (n == "." || n == "..") return "仓库名称不能是 . 或 .."
        if ((description?.length ?: 0) > 350) return "描述不能超过 350 个字符"
        return null
    }
}

/**
 * 更新仓库的请求参数。
 *
 * 可空字段 + explicitNulls=false：没传的字段不会出现在 body 里，
 * 服务端就不会改动它。这是 PATCH 的语义要求 ——
 * 如果把 name= 也发过去，GitHub 可能把它当成"清空名称"。
 */
@Serializable
data class UpdateRepoRequest(
    val name: String? = null,
    val `private`: Boolean? = null,
    /**
     * 改默认分支。分支必须已存在，否则 GitHub 返回 422。
     * 字段名是 snake_case，必须显式映射，否则发出去的是 defaultBranch，被服务端忽略。
     */
    @SerialName("default_branch") val defaultBranch: String? = null,
)

/**
 * 许可证模板。
 *
 * 这份清单与 GitHub 的 license template key 一一对应，
 * key 必须精确匹配，否则 createRepo 会返回 422。
 */
enum class LicenseTemplate(val key: String, val displayName: String) {
    Agpl3("agpl-3.0", "GNU Affero General Public License v3.0"),
    Apache2("apache-2.0", "Apache License 2.0"),
    Bsd2("bsd-2-clause", "BSD 2-Clause \"Simplified\" License"),
    Bsd3("bsd-3-clause", "BSD 3-Clause \"New\" or \"Revised\" License"),
    Bsl1("bsl-1.0", "Boost Software License 1.0"),
    Cc0("cc0-1.0", "Creative Commons Zero v1.0 Universal"),
    Epl2("epl-2.0", "Eclipse Public License 2.0"),
    Gpl2("gpl-2.0", "GNU General Public License v2.0"),
    Gpl3("gpl-3.0", "GNU General Public License v3.0"),
    Lgpl21("lgpl-2.1", "GNU Lesser General Public License v2.1"),
    Mit("mit", "MIT License"),
    Mpl2("mpl-2.0", "Mozilla Public License 2.0"),
    Unlicense("unlicense", "The Unlicense"),
    ;

    companion object {
        fun fromKey(key: String?): LicenseTemplate? =
            key?.let { k -> entries.firstOrNull { it.key.equals(k, ignoreCase = true) } }
    }
}

/**
 * .gitignore 模板（只保留和移动端/常见后端相关的常用项）。
 *
 * GitHub 的完整模板有 100+ 个，全列出来在手机上没法选；
 * 这些是"新建一个仓库时真的会用到"的高频项。
 */
enum class GitignoreTemplate(val key: String, val displayName: String) {
    None("", "不添加"),
    Android("Android", "Android"),
    Kotlin("Kotlin", "Kotlin"),
    Java("Java", "Java"),
    Gradle("Gradle", "Gradle"),
    Node("Node", "Node"),
    Python("Python", "Python"),
    Go("Go", "Go"),
    Rust("Rust", "Rust"),
    Cpp("C++", "C++"),
    Swift("Swift", "Swift"),
    Flutter("Flutter", "Flutter"),
    Unity("Unity", "Unity"),
    JetBrains("JetBrains", "JetBrains"),
    VisualStudioCode("VisualStudioCode", "Visual Studio Code"),
}

// ===== v0.4.0 仓库详情相关 =====

@Serializable
data class Branch(
    val name: String,
    val commit: BranchCommit? = null,
    val protected: Boolean = false,
)

@Serializable
data class BranchCommit(
    val sha: String,
    val url: String? = null,
)

@Serializable
data class Commit(
    val sha: String,
    val commit: CommitDetail? = null,
    val author: CommitAuthor? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
) {
    @Serializable
    data class CommitDetail(
        val message: String = "",
        val author: CommitPerson? = null,
    )

    @Serializable
    data class CommitPerson(
        val name: String = "",
        val email: String = "",
        /** ISO8601，GitHub 固定格式，直接字符串展示 */
        val date: String = "",
    )

    @Serializable
    data class CommitAuthor(
        val login: String = "",
        @SerialName("avatar_url") val avatarUrl: String? = null,
    )

    /** 提交信息首行，用于列表展示。*/
    val summary: String
        get() = commit?.message?.lineSequence()?.firstOrNull()?.take(200) ?: "(no message)"

    /** 作者名：优先 GitHub 账号，其次 git config 的 name。*/
    val authorName: String
        get() = author?.login?.takeIf { it.isNotBlank() }
            ?: commit?.author?.name?.takeIf { it.isNotBlank() }
            ?: "unknown"
}
