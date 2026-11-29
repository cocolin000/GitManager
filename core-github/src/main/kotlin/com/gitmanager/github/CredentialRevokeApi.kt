package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 吊销 token（撤销凭据）。
 *
 * `POST https://api.github.com/credentials/revoke`
 *
 * # 为什么必须单独一个客户端
 *
 * 这个端点有一个反直觉的硬约束：**只接受未认证请求**。
 * 只要带上 `Authorization` 头，无论 token 有效与否，GitHub 直接回 403。
 *
 * 而 [GithubApiClient] 的每个请求都会自动塞 `Authorization: Bearer ...`，
 * 复用它必然 403。所以这里刻意用裸的 [OkHttpClient] 手工拼请求，
 * 全程不碰 tokenProvider —— 这不是疏忽，是必须如此。
 *
 * # 请求体格式（容易写错）
 *
 * ```
 * {"credentials": ["ghp_xxx", "github_pat_yyy"]}
 * ```
 *
 * 字段名是 **credentials（复数）且必须是数组**，单次最多 1000 个。
 * 网上不少示例写成 `{"credential": "..."}`（单数、字符串），实测返回 422。
 *
 * # 返回值语义（重要，别当普通的成功/失败看）
 *
 * - 202：受理成功。注意 **无效 token 也返回 202** —— 服务端故意不告诉你
 *   这个 token 是否存在，否则就成了可以枚举他人 token 的接口。
 * - 422：校验失败，**或该端点被刷爆**（官方文档原话 "or the endpoint has
 *    been spammed"）。所以不能把 422 一律当成"token 格式错"。
 * - 500：GitHub 侧异常。
 *
 * 限流：60 次/小时（按 IP），单次最多 1000 个 token。
 *
 * 支持吊销的凭据类型：`ghp_`（经典 PAT）、`github_pat_`（细粒度 PAT）、
 * `gho_`（OAuth）、`ghu_`（GitHub App 用户令牌）、`ghr_`（刷新令牌）。
 *
 * @see <a href="https://docs.github.com/en/rest/credentials/revoke">GitHub Docs: Revoke a list of credentials</a>
 */
class CredentialRevokeApi(
    private val config: GithubConfig,
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
) {

    /**
     * 吊销结果。
     *
     * 刻意区分 [Accepted] 与 [Rejected]：前者服务端已受理（不代表 token 一定
     * 存在），后者是明确的失败。调用方应当**无论哪种都不阻止本地登出** ——
     * 用户点了退出就必须退出，吊销只是尽力而为的附加动作。
     */
    sealed interface Result {
        /** 202：已受理。无效 token 也是这个结果。*/
        data object Accepted : Result

        /**
         * 服务端明确拒绝。
         *
         * @param code HTTP 状态码（422 / 500 等）
         * @param message 给用户看的简短说明
         */
        data class Rejected(val code: Int, val message: String) : Result

        /**
         * 网络层面没走通（断网、超时、TLS 失败）。
         *
         * 与 [Rejected] 分开是因为处置不同：Rejected 说明请求到达了服务端、
         * 再试也没用；网络错误则可能重试就成功。
         */
        data class Unreachable(val message: String) : Result
    }

    /**
     * 吊销单个 token。
     *
     * 用单元素列表走批量接口 —— 端点只提供批量形式，没有单个的。
     */
    suspend fun revoke(token: String): Result = revokeAll(listOf(token))

    /**
     * 批量吊销。
     *
     * @param tokens 待吊销的 token 列表。空列表直接返回 [Result.Accepted]
     *   （无需发请求，且语义上"没有要吊销的就是成功"）
     */
    suspend fun revokeAll(tokens: List<String>): Result = withContext(Dispatchers.IO) {
        val valid = tokens.map { it.trim() }.filter { it.isNotEmpty() }
        if (valid.isEmpty()) return@withContext Result.Accepted

        // 单次上限 1000，超出服务端会拒；这里截断而不是报错，
        // 因为多出来的部分属于调用方 bug（正常场景不会有上千个 token）
        val payload = valid.take(MAX_PER_REQUEST)
            .joinToString(prefix = """{"credentials":[""", postfix = """]}""") {
                "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            }

        val request = Request.Builder()
            .url("${config.apiBase.trimEnd('/')}/credentials/revoke")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            // 绝对不要加 Authorization：带了就是 403
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            httpClient.newCall(request).execute()
        } catch (e: UnknownHostException) {
            return@withContext Result.Unreachable("无法解析 api.github.com，请检查网络")
        } catch (e: SocketTimeoutException) {
            return@withContext Result.Unreachable("请求超时")
        } catch (e: SSLException) {
            return@withContext Result.Unreachable("TLS 握手失败（代理/镜像证书问题）")
        } catch (e: IOException) {
            return@withContext Result.Unreachable("网络错误：${e.message}")
        } catch (e: CancellationException) {
            throw e
        }

        response.use { r ->
            when (r.code) {
                // 202 是正常受理。注意不能用 isSuccessful 判断，
                // 那样会把 2xx 全当成功，而这里只有 202 有明确语义
                202 -> Result.Accepted

                422 -> Result.Rejected(
                    r.code,
                    "服务端未受理（可能是限流：该接口每小时 60 次）",
                )

                403 -> Result.Rejected(
                    r.code,
                    "请求被拒（该接口不允许带认证信息，若你看到这条说明有 bug）",
                )

                else -> Result.Rejected(r.code, "吊销失败：HTTP ${r.code}")
            }
        }
    }

    private companion object {
        const val MAX_PER_REQUEST = 1000
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
