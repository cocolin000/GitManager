package com.gitmanager.update

import com.gitmanager.github.DeviceFlowClient
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.Release
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 检查应用自身是否有新版本。
 *
 * ## 为什么单独一个类，不复用 RepoDetailApi
 * RepoDetailApi 的 `token()` 在未登录时会**直接抛异常**（那是有意的：
 * 浏览私有仓库必须有凭据）。但"检查更新"查的是公开仓库，未登录也该能工作，
 * 而且不该因为用户 token 的 API 限额被耗尽而失效 —— 这里的 token 是**可选**的。
 * 语义不同，硬塞进 RepoDetailApi 要么改坏它的约束，要么到处加 if。
 *
 * ## 只看正式版
 * draft 和 prerelease 一律跳过：草稿是作者还没发布的，
 * 预发布是给测试用户尝鲜的。给普通用户推 beta 会把"更新"变成风险。
 *
 * 本类不依赖 Android，可被单测直接覆盖（只喂假 JSON）。
 */
/**
 * 检查更新的能力接口。
 *
 * 抽成接口只为一个理由：UpdateViewModel 的节流逻辑（"每天只查一次"、
 * "自动检查失败不弹窗"）必须能脱离网络验证 —— 那些分支错了不会报错，
 * 只会让用户觉得"这功能没用"。用 MockWebServer 测也行，但需要真的发请求；
 * 这里更想直接数"check 被调了几次"。
 */
interface UpdateSource {
    suspend fun check(currentVersion: String): UpdateCheck
}

class UpdateChecker(
    private val owner: String,
    private val repo: String,
    private val config: GithubConfig = GithubConfig(clientId = ""),
    /** 可选凭据：有就用（提高限额），没有也照常请求公开数据。*/
    private val tokenProvider: () -> String? = { null },
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
) : UpdateSource {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /**
     * @param currentVersion 当前安装的 versionName，如 "0.13.0"
     * @return 检查结果。网络失败不抛异常 —— 检查更新失败不该打扰用户，
     *   但结果里带上原因，手动检查时能显示出来。
     */
    override suspend fun check(currentVersion: String): UpdateCheck = withContext(Dispatchers.IO) {
        val url = "${config.apiBaseUrl}/repos/$owner/$repo/releases?per_page=30"
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .get()

        tokenProvider()?.takeIf { it.isNotBlank() }?.let {
            builder.header("Authorization", "Bearer $it")
        }

        // 上面带了 token 就可能收到 401：token 失效、被撤销、或被吊销过。
        // 但这里查的是**公开仓库的 releases**，不需要任何凭据 ——
        // 失效 token 把一次本来能成功的检查变成了"检查失败（HTTP 401）"，
        // 用户看到"检查更新失败"完全摸不着头脑，因为版本检查和他登录状态无关。
        // 所以 401 时去掉 Authorization 重试一次。

        var body: String
        var code: Int
        try {
            httpClient.newCall(builder.build()).execute().use { r ->
                code = r.code
                body = r.body?.string().orEmpty()
            }

            // 带了 token 却 401：这个 token 已经不认了，但对"查公开仓库的
            // 版本列表"来说凭据本来就可有可无。去掉它重试，把一次本可成功的
            // 检查救回来，也避免用户把"检查更新失败"误解成别的问题。
            if (code == 401 && builder.build().header("Authorization") != null) {
                val retry = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", DeviceFlowClient.USER_AGENT)
                    .get()
                    .build()
                httpClient.newCall(retry).execute().use { r ->
                    code = r.code
                    body = r.body?.string().orEmpty()
                }
            }
        } catch (e: UnknownHostException) {
            return@withContext UpdateCheck.Failed("无法解析 api.github.com，请检查网络")
        } catch (e: SocketTimeoutException) {
            return@withContext UpdateCheck.Failed("请求超时，请稍后重试")
        } catch (e: IOException) {
            return@withContext UpdateCheck.Failed("网络错误：${e.message}")
        } catch (e: CancellationException) {
            throw e
        }

        when (code) {
            200 -> Unit
            403, 429 -> return@withContext UpdateCheck.Failed("请求过于频繁，请稍后再试")
            404 -> return@withContext UpdateCheck.Failed("未找到版本发布记录")
            in 500..599 -> return@withContext UpdateCheck.Failed("GitHub 服务端错误 $code")
            else -> return@withContext UpdateCheck.Failed("检查失败（HTTP $code）")
        }

        val releases = try {
            json.decodeFromString(ListSerializer(Release.serializer()), body)
        } catch (e: Exception) {
            return@withContext UpdateCheck.Failed("版本数据解析失败")
        }

        // 列表已按发布时间倒序，但顺序不完全可信（改过发布时间的情况），
        // 所以取"版本号最大"的那个而不是简单的 first
        val newest = releases
            .filter { !it.draft && !it.prerelease && it.tagName.isNotBlank() }
            .maxWithOrNull { a, b -> VersionComparator.compare(a.tagName, b.tagName) }
            ?: return@withContext UpdateCheck.Failed("暂无正式版本记录")

        if (VersionComparator.isNewer(newest.tagName, currentVersion)) {
            UpdateCheck.Available(
                latestVersion = newest.tagName.removePrefix("v").removePrefix("V"),
                tagName = newest.tagName,
                // 优先给 Release 页面：用户能在那里看到更新说明再决定下不下，
                // 直接甩 APK 链接等于跳过了"这次改了什么"这一步
                releaseUrl = "${config.webBaseUrl}/$owner/$repo/releases/tag/${newest.tagName}",
                notes = newest.body?.takeIf { it.isNotBlank() },
            )
        } else {
            UpdateCheck.UpToDate(currentVersion)
        }
    }
}

/** 一次检查更新的结果。*/
sealed class UpdateCheck {
    /** 已是最新。*/
    data class UpToDate(val currentVersion: String) : UpdateCheck()

    /** 有新版本可用。*/
    data class Available(
        val latestVersion: String,
        val tagName: String,
        val releaseUrl: String,
        val notes: String?,
    ) : UpdateCheck()

    /** 检查没做成（网络/服务端）。不是"没有新版本"，不能混为一谈。*/
    data class Failed(val message: String) : UpdateCheck()
}
