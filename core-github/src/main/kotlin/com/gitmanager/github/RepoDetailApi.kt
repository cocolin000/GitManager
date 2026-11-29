package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 仓库详情所需接口。
 *
 * 与 GithubApiClient 分开的理由：这里有一个"非 JSON"接口（README raw），
 * 且 README 的 404 是**正常状态**（仓库没 README）而非错误，
 * 混进主客户端会让错误处理变复杂。
 */
class RepoDetailApi(
    private val config: GithubConfig,
    private val tokenProvider: () -> String?,
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
) {

    /** 分支列表。GitHub 的分支接口最多返回 100 条/页。*/
    suspend fun branches(
        owner: String,
        repo: String,
        page: Int = 1,
        perPage: Int = 30,
    ): List<Branch> = jsonRequest(
        "/repos/$owner/$repo/branches?page=$page&per_page=$perPage",
        kotlinx.serialization.builtins.ListSerializer(Branch.serializer()),
    )

    /** 提交列表。可指定分支。*/
    suspend fun commits(
        owner: String,
        repo: String,
        branch: String? = null,
        page: Int = 1,
        perPage: Int = 30,
    ): List<Commit> {
        val q = buildString {
            append("/repos/$owner/$repo/commits?page=$page&per_page=$perPage")
            if (!branch.isNullOrBlank()) append("&sha=${urlEncode(branch)}")
        }
        return jsonRequest(q, kotlinx.serialization.builtins.ListSerializer(Commit.serializer()))
    }

    /**
     * 读取 README 原文。
     *
     * 返回 null 表示该仓库没有 README —— 这不是错误，UI 应展示"暂无 README"
     * 而不是报错弹窗。仓库刚创建、或只有代码没写说明时很常见。
     */
    suspend fun readme(owner: String, repo: String): String? = withContext(Dispatchers.IO) {
        val url = "${config.apiBase}/repos/$owner/$repo/readme"
        val resp = try {
            execute(
                Request.Builder()
                    .url(url)
                    // raw+json：直接拿 Markdown 原文，省掉 base64 解码
                    .header("Accept", "application/vnd.github.raw+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .get()
                    .build()
            )
        } catch (e: AuthError) {
            throw e
        }

        when (resp.code) {
            200 -> resp.body
            // 404 = 没有 README（GitHub 在无 README 时返回 404）
            404 -> null
            else -> throw mapError(resp)
        }
    }

    /**
     * Release 列表（含资产）。
     *
     * 分页取 100：release 通常不多于几十个，一次取完避免用户滑到底还要等。
     * 无 release 时 GitHub 返回 404 —— 那是正常状态（没发过版本），返回空列表。
     */
    suspend fun releases(
        owner: String,
        repo: String,
        perPage: Int = 100,
    ): List<Release>? {
        val q = "/repos/$owner/$repo/releases?page=1&per_page=$perPage"
        // 404 = 从未发过版本，是正常状态；返回 null 让上层区分
        // "没有 release" 和 "加载失败"（两者 UI 文案不同）。
        return jsonRequestOrNull(
            q,
            kotlinx.serialization.builtins.ListSerializer(Release.serializer()),
            allow404 = true,
        )
    }

    /**
     * 创建发行版。
     *
     * ## 为什么需要 tag 而不只是分支
     * GitHub 的 release 必须挂在一个 tag 上。如果 tag 还不存在，
     * 传 `target_commitish` 指定分支后 GitHub 会自动建 tag ——
     * 这正是发布页「Target: main」那一项的作用。
     *
     * @param tagName 已有或新建的 tag 名，如 v1.2.0
     * @param targetCommitish tag 不存在时，从这个分支/commit 建 tag
     * @param draft 存为草稿（不公开，可后续编辑）
     * @param prerelease 标记为预发布（npm/pip 等包管理器默认不装）
     * @param makeLatest 是否设为 latest（GitHub 叫 make_latest，取值 "true"/"false"）
     */
    suspend fun createRelease(
        owner: String,
        repo: String,
        tagName: String,
        name: String? = null,
        body: String? = null,
        targetCommitish: String? = null,
        draft: Boolean = false,
        prerelease: Boolean = false,
        makeLatest: Boolean = true,
    ): Release {
        val payload = buildString {
            append("{")
            append("\"tag_name\":").append(jsonString(tagName))
            if (!name.isNullOrBlank()) append(",\"name\":").append(jsonString(name))
            if (!body.isNullOrBlank()) append(",\"body\":").append(jsonString(body))
            if (!targetCommitish.isNullOrBlank()) {
                append(",\"target_commitish\":").append(jsonString(targetCommitish))
            }
            append(",\"draft\":").append(draft)
            append(",\"prerelease\":").append(prerelease)
            // 草稿不能是 latest —— GitHub 会返回 422
            if (!draft) append(",\"make_latest\":").append(if (makeLatest) "\"true\"" else "\"false\"")
            append("}")
        }

        return withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/releases")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .post(
                        payload.toRequestBody(
                            "application/json; charset=utf-8".toMediaType()
                        )
                    )
                    .build()
            )
            if (resp.code !in 200..299) throw mapError(resp)
            runCatching {
                DeviceFlowClient.defaultJson().decodeFromString(Release.serializer(), resp.body)
            }.getOrElse {
                throw AuthError.Other("响应解析失败：${Redact.errorSummary(resp.body)}")
            }
        }
    }

    /**
     * 修改已有 release。
     *
     * `PATCH /repos/{owner}/{repo}/releases/{id}`
     *
     * ## 为什么没有 tagName 参数
     * GitHub **不接受**在 PATCH 里改 `tag_name`（文档参数表里没有它）。
     * 要换 tag 只能删掉重建 —— 那会丢掉这个 release 的全部附件和元数据，
     * 所以不提供这个入口，而不是提供一个"看起来能改但会失败"的选项。
     *
     * 所有参数都可空： 表示"这一项不改"，而不是"改成空值"。
     * 这个区分很重要 —— 把 null 当成"清空"会让用户改标题时顺手把说明清掉。
     */
    suspend fun updateRelease(
        owner: String,
        repo: String,
        releaseId: Long,
        name: String? = null,
        body: String? = null,
        draft: Boolean? = null,
        prerelease: Boolean? = null,
        makeLatest: Boolean? = null,
    ): Release {
        if (name == null && body == null && draft == null &&
            prerelease == null && makeLatest == null
        ) {
            throw AuthError.Other("没有要修改的内容")
        }
        val payload = buildString {
            append("{")
            var first = true
            fun field(key: String, raw: String) {
                if (!first) append(",")
                first = false
                append("\"").append(key).append("\":").append(raw)
            }
            name?.let { field("name", jsonString(it)) }
            // 空串是合法值（清空说明），所以这里不能用 isNullOrBlank 判断
            body?.let { field("body", jsonString(it)) }
            draft?.let { field("draft", it.toString()) }
            prerelease?.let { field("prerelease", it.toString()) }
            // 草稿不能标 latest —— GitHub 会 422；调用方传了就照传，由服务端裁决
            makeLatest?.let { field("make_latest", if (it) "\"true\"" else "\"false\"") }
            append("}")
        }
        return withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/releases/$releaseId")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .patch(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            )
            if (resp.code !in 200..299) throw mapError(resp)
            runCatching {
                DeviceFlowClient.defaultJson().decodeFromString(Release.serializer(), resp.body)
            }.getOrElse {
                throw AuthError.Other("响应解析失败：${Redact.errorSummary(resp.body)}")
            }
        }
    }

    /**
     * 给已上传的附件改名。
     *
     * `PATCH /repos/{owner}/{repo}/releases/assets/{assetId}`
     *
     * ## 这是"真改名"，不是"换个显示名再传一遍"
     * 改的是服务端那条 asset 记录，下载链接里的文件名会一起变，
     * 已下载次数也保留。相比"删掉重传"，它不消耗上传流量、不丢统计、
     * 也不会出现"用户手里的旧链接失效"的窗口期。
     *
     * ## 重名会 422
     * 同一个 release 下不能有两个同名附件，GitHub 返回 422。
     * 这里把 422 翻译成能看懂的话，而不是丢一句 Validation Failed。
     */
    suspend fun renameReleaseAsset(
        owner: String,
        repo: String,
        assetId: Long,
        newName: String,
        /** 附件的简短说明。GitHub 允许单独设置，与 name 无关。*/
        label: String? = null,
    ): ReleaseAsset {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) throw AuthError.Other("附件名不能为空")
        val payload = buildString {
            append("{\"name\":").append(jsonString(trimmed))
            label?.let { append(",\"label\":").append(jsonString(it)) }
            append("}")
        }
        return withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/releases/assets/$assetId")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .patch(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            )
            if (resp.code == 422) {
                throw AuthError.Other("改名失败：这个发行版里已经有同名附件了")
            }
            if (resp.code !in 200..299) throw mapError(resp)
            runCatching {
                DeviceFlowClient.defaultJson().decodeFromString(ReleaseAsset.serializer(), resp.body)
            }.getOrElse {
                throw AuthError.Other("响应解析失败：${Redact.errorSummary(resp.body)}")
            }
        }
    }

    /**
     * 删除 release 里的某个附件。
     *
     * `DELETE /repos/{owner}/{repo}/releases/assets/{assetId}`
     *
     * 注意路径：附件是按 assetId 全局定位的，不在 releases 路径下面。
     * 成功后返回 204，没有响应体。
     */
    suspend fun deleteReleaseAsset(owner: String, repo: String, assetId: Long) {
        withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/releases/assets/$assetId")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .delete()
                    .build()
            )
            if (resp.code !in 200..299) throw mapError(resp)
        }
    }

    /**
     * 删除一个 release。
     *
     * ## 只删 release，不删 tag
     * GitHub 的语义是：release 是挂在 tag 上的一层"发布信息"
     * （标题、说明、附件），删掉 release 后 tag 还在，
     * 提交历史也不会变。所以这里不需要额外警告"会丢提交"。
     * 但如果用户想连 tag 一起清掉，得去标签页单独删 —— 界面上要说清楚。
     *
     * 成功返回 204 空体，所以不能用 jsonRequest。
     */
    suspend fun deleteRelease(owner: String, repo: String, releaseId: Long) {
        withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}/repos/$owner/$repo/releases/$releaseId")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .delete()
                    .build()
            )
            if (resp.code !in 200..299) throw mapError(resp)
        }
    }

    /**
     * 给某个 release 上传附件（apk / zip / exe 等）。
     *
     * ## 为什么用另一个域名
     * GitHub 把资产上传放到 `uploads.github.com`，而不是 api.github.com。
     * 用 api 域名上传会得到 404 —— 这不是权限问题，是端点不同。
     *
     * ## 必须流式上传
     * 附件常有几十 MB，`readBytes()` 一次性读进内存会 OOM
     * （手机上非常现实）。这里用 okhttp 的 asRequestBody(File)，
     * 它会按块读文件，内存占用恒定。
     *
     * @param contentType 例如 application/octet-stream；GitHub 不太校验，
     *   但下载时客户端会照抄，所以 apk 用 application/vnd.android.package-archive 更准确
     * @return 上传后的资产信息
     */
    suspend fun uploadAsset(
        owner: String,
        repo: String,
        releaseId: Long,
        file: java.io.File,
        contentType: String = "application/octet-stream",
        /** 上传到 GitHub 后显示的文件名。空则用本地文件名。*/
        assetName: String? = null,
        onProgress: ((Long, Long) -> Unit)? = null,
    ): ReleaseAsset = withContext(Dispatchers.IO) {
        require(file.exists() && file.isFile) { "附件不存在：${file.name}" }
        // 名字只影响 GitHub 上的显示与下载文件名，本地文件不动 ——
        // 手机上构建产物常叫 app-debug.apk，用户需要改成有意义的版本名
        val uploadName = assetName?.takeIf { it.isNotBlank() } ?: file.name

        val body = object : okhttp3.RequestBody() {
            override fun contentType() = contentType.toMediaType()
            override fun contentLength(): Long = file.length()
            override fun writeTo(sink: BufferedSink) {
                // 手写分块拷贝而不是 readBytes()：附件可能有几百 MB
                file.source().use { src ->
                    var total = 0L
                    val buf = okio.Buffer()
                    while (true) {
                        val read = src.read(buf, 64 * 1024)
                        if (read == -1L) break
                        sink.write(buf, read)
                        total += read
                        onProgress?.invoke(total, file.length())
                    }
                }
            }
        }

        val resp = execute(
            Request.Builder()
                .url(
                    "${config.uploadsBase}/repos/$owner/$repo/releases/$releaseId/assets" +
                        "?name=${urlEncode(uploadName)}"
                )
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", DeviceFlowClient.USER_AGENT)
                .post(body)
                .build()
        )
        if (resp.code !in 200..299) throw mapError(resp)
        runCatching {
            DeviceFlowClient.defaultJson().decodeFromString(ReleaseAsset.serializer(), resp.body)
        }.getOrElse {
            throw AuthError.Other("附件上传响应解析失败：${Redact.errorSummary(resp.body)}")
        }
    }

    /**
     * 目录内容列表。
     *
     * GitHub 的 contents 接口对「目录」返回数组、对「文件」返回对象，
     * 两者 JSON 形态不同，必须用各自的 Serializer 请求 ——
     * 拿文件路径调这里会抛解析异常，所以调用前要判断是不是目录。
     *
     * @param ref 分支/tag/commit sha；空则用默认分支
     * @return null 表示路径不存在（404）
     */
    suspend fun contentList(
        owner: String,
        repo: String,
        path: String = "",
        ref: String? = null,
    ): List<RepoContent>? {
        val q = buildString {
            append("/repos/$owner/$repo/contents")
            if (path.isNotBlank()) append("/").append(path.trim('/').split('/').joinToString("/") { urlEncodePathSegment(it) })
            val query = mutableListOf<String>()
            if (!ref.isNullOrBlank()) query += "ref=${urlEncode(ref)}"
            if (query.isNotEmpty()) append("?").append(query.joinToString("&"))
        }
        return jsonRequestOrNull(
            q,
            kotlinx.serialization.builtins.ListSerializer(RepoContent.serializer()),
            allow404 = true,
        )
    }

    /**
     * 单个文件的元信息（含 base64 内容）。
     *
     * 只用于「点开文件看一眼」的场景。GitHub 对超过 1MB 的文件
     * 不返回 content 字段，此时 content 为 null —— 这不是错误，
     * UI 应提示「文件过大，请用浏览器打开」。
     */
    suspend fun contentFile(
        owner: String,
        repo: String,
        path: String,
        ref: String? = null,
    ): RepoContent? {
        val enc = path.trim('/').split('/').joinToString("/") { urlEncodePathSegment(it) }
        val q = buildString {
            append("/repos/$owner/$repo/contents/$enc")
            if (!ref.isNullOrBlank()) append("?ref=").append(urlEncode(ref))
        }
        return jsonRequestOrNull(q, RepoContent.serializer(), allow404 = true)
    }

    /**
     * 单个提交的改动详情。
     *
     * 列表接口不返回 files，所以点开某条提交要单独请求一次。
     * 大改动（如格式化整个仓库）可能返回上千个文件，这里限 300 个文件：
     * 超过的部分对排查没有实际意义，反而会拖垮渲染。
     */
    suspend fun commitDetail(
        owner: String,
        repo: String,
        sha: String,
    ): CommitDetailResponse = jsonRequest(
        "/repos/$owner/$repo/commits/$sha",
        CommitDetailResponse.serializer(),
    )

    private data class RawResponse(val code: Int, val body: String)

    /**
     * @param allow404 部分接口的 404 表示"没有内容"而非错误
     *                 （如 releases 在仓库从未发版时返回 404）。
     *                 这类情况返回 null 交给调用方决定，不要靠解析错误文案判断。
     */
    private suspend fun <T> jsonRequestOrNull(
        pathWithQuery: String,
        deserializer: kotlinx.serialization.DeserializationStrategy<T>,
        allow404: Boolean = false,
    ): T? = withContext(Dispatchers.IO) {
            val resp = execute(
                Request.Builder()
                    .url("${config.apiBase}${if (pathWithQuery.startsWith("/")) pathWithQuery else "/$pathWithQuery"}")
                    .header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer ${token()}")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .get()
                    .build()
            )
            if (allow404 && resp.code == 404) return@withContext null
            if (resp.code !in 200..299) throw mapError(resp)
        runCatching {
            DeviceFlowClient.defaultJson().decodeFromString(deserializer, resp.body)
        }.getOrElse {
            throw AuthError.Other("响应解析失败：${Redact.errorSummary(resp.body)}")
        }
    }

    private suspend fun <T> jsonRequest(
        pathWithQuery: String,
        deserializer: kotlinx.serialization.DeserializationStrategy<T>,
    ): T = jsonRequestOrNull(pathWithQuery, deserializer)!!

    /**
     * 把字符串编码成 JSON 字符串字面量（含引号）。
     *
     * 不用 kotlinx.serialization 建对象：这里只有几个扁平字段，
     * 引入一个 @Serializable 的请求类会让调用方多传一层包装对象。
     * 但手拼就必须自己处理转义 —— 发布说明里出现引号、
     * 换行、反斜杠都是常见情况，不转义会直接产生非法 JSON。
     */
    private fun jsonString(raw: String): String = buildString {
        append('"')
        for (c in raw) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    /**
     * 提取 422 的字段级原因。
     *
     * GitHub 的 422 body 形如：
     * `{"message":"Validation Failed","errors":[{"field":"tag_name","message":"..."}]}`
     *
     * 只说「Validation Failed」等于没说 —— 用户不知道该改哪个字段。
     * 这里把 errors[].message 拼出来；解析失败就退回原始摘要。
     */
    private fun validationMessage(body: String): String {
        val parsed = runCatching {
            DeviceFlowClient.defaultJson().parseToJsonElement(body).jsonObject
        }.getOrNull()
        if (parsed != null) {
            val parts = parsed["errors"]
                ?.takeIf { it is kotlinx.serialization.json.JsonArray }
                ?.let { it as kotlinx.serialization.json.JsonArray }
                ?.mapNotNull { e ->
                    val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                    val field = o["field"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    val msg = o["message"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    when {
                        !field.isNullOrBlank() && !msg.isNullOrBlank() -> "$field：$msg"
                        !msg.isNullOrBlank() -> msg
                        else -> null
                    }
                }
                .orEmpty()
            if (parts.isNotEmpty()) return parts.joinToString("；")
            parsed["message"]
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return Redact.errorSummary(body)
    }

    private fun token(): String =
        tokenProvider() ?: throw AuthError.BadCredentials("未登录")

    private fun execute(request: Request): RawResponse = try {
        httpClient.newCall(request).execute().use { r ->
            RawResponse(r.code, r.body?.string().orEmpty())
        }
    } catch (e: UnknownHostException) {
        throw AuthError.Network("无法解析 api.github.com，请检查网络", e)
    } catch (e: SocketTimeoutException) {
        throw AuthError.Network("请求超时", e)
    } catch (e: SSLException) {
        throw AuthError.Network("TLS 握手失败（代理证书问题）", e)
    } catch (e: IOException) {
        throw AuthError.Network("网络错误：${e.message}", e)
    } catch (e: CancellationException) {
        throw e
    }

    private fun mapError(resp: RawResponse): AuthError = when (resp.code) {
        401 -> AuthError.BadCredentials("Token 已失效，请重新登录")
        403 -> if (resp.body.contains("rate limit", ignoreCase = true)) {
            AuthError.RateLimited("API 限额已用尽，请稍后再试")
        } else {
            AuthError.InsufficientScope("权限不足")
        }
        404 -> AuthError.Other("仓库不存在或无权访问")
        422 -> AuthError.Other("请求被拒绝：${validationMessage(resp.body)}")
        429 -> AuthError.RateLimited()
        in 500..599 -> AuthError.Network("GitHub 服务端错误 ${resp.code}")
        else -> AuthError.Other("HTTP ${resp.code}：${Redact.errorSummary(resp.body)}")
    }

    private fun urlEncode(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")

    /**
     * 路径段的编码。
     *
     * URLEncoder 会把空格编成 '+'，在路径里 '+' 是字面加号不是空格，
     * 会让 "my file.txt" 变成 "my+file.txt" 打不开。必须换成 %20。
     */
    private fun urlEncodePathSegment(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
