package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Issue 相关接口。
 *
 * ## 为什么不塞进 RepoDetailApi
 * RepoDetailApi 已经有 20+ 个方法、覆盖 branch/commit/tag/release/content。
 * Issue 是一个独立的功能面（列表、详情、评论、增删改），再加进去会让那个类
 * 变成一个什么都管的大杂烩。按功能切分比按"都调 GitHub"切分更耐维护。
 *
 * ## 一个必须记住的坑
 * `GET /repos/{owner}/{repo}/issues` **同时返回 pull request**。
 * GitHub 的 issue 和 PR 共用编号空间和这套接口，PR 在响应里带一个
 * `pull_request` 字段。列表必须按它过滤，否则用户会在 issue 列表里看到 PR，
 * 这既让人困惑，点进去的详情页也对不上（PR 的 body 在另一个接口）。
 */
class IssueApi(
    private val config: GithubConfig,
    private val tokenProvider: () -> String?,
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
) {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /**
     * Issue 列表。
     *
     * @param state "open" / "closed" / "all"
     * @param includePullRequests 是否保留 PR。默认 false —— 见类注释。
     *
     * GitHub 的 issues 接口上限 100 条/页，且**不支持按 updated 之外排序**
     * 以外的自定义（sort 只有 created/updated/comments）。
     */
    suspend fun list(
        owner: String,
        repo: String,
        state: String = "open",
        page: Int = 1,
        perPage: Int = 30,
        includePullRequests: Boolean = false,
    ): List<Issue> {
        val path = "/repos/$owner/$repo/issues" +
            "?state=${urlEncode(state)}&page=$page&per_page=$perPage&sort=updated"
        val all = request(
            Request.Builder()
                .url("${config.apiBase}$path")
                .get(),
            ListSerializer(Issue.serializer()),
        )
        // 过滤 PR 放在客户端：接口没有"只返回 issue"的参数。
        // 注意这会让"每页 30 条"实际变成"不足 30 条 issue"，
        // 调用方分页时要按返回条数判断是否还有下一页，不能拿 perPage 比。
        return if (includePullRequests) all else all.filterNot { it.isPullRequest }
    }

    /** 单个 issue 详情。会带 body。*/
    suspend fun get(owner: String, repo: String, number: Int): Issue = request(
        Request.Builder()
            .url("${config.apiBase}/repos/$owner/$repo/issues/$number")
            .get(),
        Issue.serializer(),
    )

    /** 评论列表。按创建时间正序（GitHub 默认即如此）。*/
    suspend fun comments(
        owner: String,
        repo: String,
        number: Int,
        page: Int = 1,
        perPage: Int = 50,
    ): List<IssueComment> = request(
        Request.Builder()
            .url("${config.apiBase}/repos/$owner/$repo/issues/$number/comments?page=$page&per_page=$perPage")
            .get(),
        ListSerializer(IssueComment.serializer()),
    )

    /**
     * 新建 issue。
     *
     * 成功返回 201 + issue 实体。title 为空会被 GitHub 以 422 拒绝，
     * 这里提前拦一下，好给出比 "Validation Failed" 更有用的提示。
     */
    suspend fun create(
        owner: String,
        repo: String,
        title: String,
        body: String? = null,
    ): Issue {
        if (title.isBlank()) throw AuthError.Other("标题不能为空")
        val payload = json.encodeToString(
            IssueRequest.serializer(),
            IssueRequest(title = title.trim(), body = body?.takeIf { it.isNotBlank() }),
        )
        return request(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/issues")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())),
            Issue.serializer(),
        )
    }

    /**
     * 修改 issue。
     *
     * `PATCH /repos/{owner}/{repo}/issues/{number}`
     *
     * 所有参数可空 = 不改。body 传空串是合法的（表示清空正文），
     * 所以不能用 isNullOrBlank 判断——那会让用户没法删掉正文。
     */
    suspend fun update(
        owner: String,
        repo: String,
        number: Int,
        title: String? = null,
        body: String? = null,
        state: String? = null,
    ): Issue {
        if (title == null && body == null && state == null) {
            throw AuthError.Other("没有要修改的内容")
        }
        if (title != null && title.isBlank()) throw AuthError.Other("标题不能为空")
        val payload = json.encodeToString(
            IssueRequest.serializer(),
            IssueRequest(title = title?.trim(), body = body, state = state),
        )
        return request(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/issues/$number")
                .patch(payload.toRequestBody("application/json; charset=utf-8".toMediaType())),
            Issue.serializer(),
        )
    }

    /** 切换开 / 关状态。这是最常用的操作，单独给一个方法。*/
    suspend fun setState(owner: String, repo: String, number: Int, open: Boolean): Issue =
        update(owner, repo, number, state = if (open) "open" else "closed")

    /**
     * 删除 issue。
     *
     * `DELETE /repos/{owner}/{repo}/issues/{number}`
     *
     * 只有仓库有写权限的人能删。GitHub 对无权限者返回 403，
     * 对已删除/不存在的返回 404 —— 两者要分开提示，否则用户不知道该换账号
     * 还是该刷新列表。
     *
     * 删除成功返回 204，无响应体。
     */
    suspend fun delete(owner: String, repo: String, number: Int) {
        val resp = executeBuilder(
            Request.Builder()
                .url("${config.apiBase}/repos/$owner/$repo/issues/$number")
                .delete()
        )
        if (resp.code !in 200..299) throw mapError(resp)
    }

    // ------------------------------------------------------------ 内部

    private suspend fun <T> request(
        builder: Request.Builder,
        deserializer: kotlinx.serialization.DeserializationStrategy<T>,
    ): T = withContext(Dispatchers.IO) {
        val resp = executeBuilder(builder)
        if (resp.code !in 200..299) throw mapError(resp)
        runCatching {
            json.decodeFromString(deserializer, resp.body)
        }.getOrElse {
            throw AuthError.Other("响应解析失败：${Redact.errorSummary(resp.body)}")
        }
    }

    private suspend fun executeBuilder(builder: Request.Builder): RawResponse = withContext(Dispatchers.IO) {
        val token = tokenProvider()
            ?: throw AuthError.BadCredentials("未登录")
        val req = builder
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .build()
        try {
            httpClient.newCall(req).execute().use { r ->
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
    }

    private fun mapError(resp: RawResponse): AuthError = when (resp.code) {
        401 -> AuthError.BadCredentials("Token 已失效，请重新登录")
        403 -> if (resp.body.contains("rate limit", ignoreCase = true)) {
            AuthError.RateLimited("API 限额已用尽，请稍后再试")
        } else {
            // issue 的 403 几乎都是"没权限"，最常见是删别人的 issue
            AuthError.InsufficientScope("权限不足：只有仓库协作者才能执行这个操作")
        }
        404 -> AuthError.Other("Issue 不存在，可能已被删除")
        410 -> AuthError.Other("Issue 已被删除")
        422 -> AuthError.Other("请求被拒绝：${validationMessage(resp.body)}")
        429 -> AuthError.RateLimited()
        in 500..599 -> AuthError.Network("GitHub 服务端错误 ${resp.code}")
        else -> AuthError.Other("HTTP ${resp.code}：${Redact.errorSummary(resp.body)}")
    }

    /**
     * 从 422 的错误体里挖出人能看懂的原因。
     *
     * GitHub 的 422 形如 `{"message":"Validation Failed","errors":[{"message":"..."}]}`。
     * 直接把整段 JSON 丢给用户等于没说。
     */
    private fun validationMessage(body: String): String {
        val m = runCatching {
            json.parseToJsonElement(body).let { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@let null
                val errors = obj["errors"] as? kotlinx.serialization.json.JsonArray
                val first = errors?.firstOrNull() as? kotlinx.serialization.json.JsonObject
                val msg = (first?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content
                msg ?: (obj["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            }
        }.getOrNull()
        return m ?: Redact.errorSummary(body)
    }

    private fun urlEncode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    private data class RawResponse(val code: Int, val body: String)
}
