package com.gitmanager.github

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Socket

/**
 * 网络连通性自检。
 *
 * 存在的理由：github.com 与 api.github.com 在国内的可达性经常不同。
 * 用户只看到"连接超时"时无从判断是哪个域名的问题，只能瞎试。
 * 这个工具分别探测两者，输出可执行的结论。
 */
object Connectivity {

    enum class Status { OK, DNS_FAILED, TIMEOUT, REFUSED, TLS_FAILED, UNKNOWN }

    data class Probe(
        val host: String,
        val status: Status,
        val latencyMs: Long = 0,
        val detail: String? = null,
    ) {
        val ok: Boolean get() = status == Status.OK

        fun describe(): String = when (status) {
            Status.OK -> "$host 可访问（${latencyMs}ms）"
            Status.DNS_FAILED -> "$host 域名解析失败（DNS 问题）"
            Status.TIMEOUT -> "$host 连接超时（被阻断或需要代理）"
            Status.REFUSED -> "$host 拒绝连接"
            Status.TLS_FAILED -> "$host TLS 握手失败（代理证书问题）"
            Status.UNKNOWN -> "$host 探测失败：${detail ?: "未知"}"
        }
    }

    data class Report(val github: Probe, val api: Probe) {
        /** 授权登录（Device Flow）是否可行。*/
        val canDeviceFlow: Boolean get() = github.ok

        /** 读取仓库列表（Token / 已登录态）是否可行。*/
        val canApi: Boolean get() = api.ok

        fun conclusion(): String = when {
            github.ok && api.ok ->
                "网络正常，可以使用 GitHub 授权登录。"

            !github.ok && api.ok ->
                "github.com 不可达，但 api.github.com 正常。" +
                    "授权登录无法使用，请改用 Token 登录（只依赖 api.github.com）。"

            github.ok && !api.ok ->
                "api.github.com 不可达，登录后无法加载仓库。" +
                    "请检查代理是否作用于 API 域名。"

            else ->
                "两个域名均不可达，请检查网络连接或代理设置。"
        }
    }

    suspend fun check(
        client: OkHttpClient = DeviceFlowClient.defaultClient(),
        timeoutMs: Int = 6000,
    ): Report = withContext(Dispatchers.IO) {
        val github = probe("github.com", client, timeoutMs)
        val api = probe("api.github.com", client, timeoutMs)
        Report(github, api)
    }

    private fun probe(host: String, client: OkHttpClient, timeoutMs: Int): Probe {
        // 先单独测 DNS，这样能区分"解析不了"和"解析了但连不上"
        val resolved = try {
            InetAddress.getByName(host)
        } catch (e: Exception) {
            return Probe(host, Status.DNS_FAILED, detail = e.message)
        }

        val start = System.currentTimeMillis()
        return try {
            val req = Request.Builder()
                .url("https://$host")
                .head()
                .build()
            client.newBuilder()
                .connectTimeout(timeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
                .newCall(req)
                .execute()
                .use {
                    // 任何 HTTP 响应（含 404）都说明网络通了
                    Probe(host, Status.OK, System.currentTimeMillis() - start)
                }
        } catch (e: javax.net.ssl.SSLException) {
            Probe(host, Status.TLS_FAILED, System.currentTimeMillis() - start, e.message)
        } catch (e: java.net.SocketTimeoutException) {
            Probe(host, Status.TIMEOUT, System.currentTimeMillis() - start, e.message)
        } catch (e: java.net.ConnectException) {
            Probe(host, Status.REFUSED, System.currentTimeMillis() - start, e.message)
        } catch (e: Exception) {
            Probe(host, Status.UNKNOWN, System.currentTimeMillis() - start, e.message)
        }.also { resolved.hashCode() }
    }
}
