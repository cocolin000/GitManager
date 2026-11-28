package com.gitmanager.github

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 基于 DoH（DNS over HTTPS）的解析器。
 *
 * 为什么需要它：
 *   github.com 的 A 记录在国内经常被投毒 —— 系统 DNS 返回一个假 IP，
 *   TCP SYN 发出去没有任何回应，表现为「连接超时」而不是「解析失败」。
 *   浏览器 / WebView 往往内置了自己的解析或走了不同链路，所以会出现
 *   「浏览器能开 github.com，但 App 连不上」的现象。
 *
 * 做法：先把域名走 HTTPS 查真实 IP，再用真实 IP 建连。
 *   DoH 服务本身用固定 IP 引导（避免自己也需要解析的鸡生蛋问题），
 *   且证书校验仍然针对域名，所以不牺牲安全性。
 *
 * 降级：DoH 全部失败时回退系统 DNS，不阻断正常网络环境。
 */
class DohDns(
    private val providers: List<DohProvider> = DEFAULT_PROVIDERS,
    private val fallback: Dns = Dns.SYSTEM,
    private val cacheTtlMs: Long = 5 * 60 * 1000L,
) : Dns {

    data class DohProvider(
        /** DoH 端点主机名（用于 TLS 校验与 Host 头）*/
        val host: String,
        /** 固定 IP：绕过"解析 DoH 服务器本身"的依赖 */
        val ip: String,
        /** JSON 查询 URL 模板，%s 替换为域名 */
        val urlTemplate: String,
    )

    @Serializable
    private data class DohResponse(
        val Status: Int = 0,
        val Answer: List<DohAnswer> = emptyList(),
    )

    @Serializable
    private data class DohAnswer(
        val name: String = "",
        val type: Int = 0,
        val TTL: Int = 60,
        val data: String = "",
    )

    private data class Entry(val addresses: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    /**
     * DoH 整体是否已被判定不可用。
     *
     * 一旦所有 provider 都失败，标记一段时间内直接走系统 DNS，
     * 避免每次 lookup 都白等 3 × 超时（那会让 App 启动卡好几秒）。
     */
    @Volatile
    private var dohUnhealthyUntil: Long = 0L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 引导客户端：把 DoH 主机名钉死到固定 IP，避免递归解析。*/
    private val bootstrapClient: OkHttpClient by lazy {
        val pinned = providers.associate { it.host to it.ip }
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    pinned[hostname]?.let { listOf(InetAddress.getByName(it)) }
                        ?: fallback.lookup(hostname)
            })
            .connectTimeout(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        // 已经是 IP 字面量，直接返回
        if (hostname.isIpLiteral()) {
            return fallback.lookup(hostname)
        }

        cache[hostname]?.let {
            if (it.expiresAt > System.currentTimeMillis()) return it.addresses
        }

        // 已知 DoH 不可用：直接走系统 DNS，不做无谓等待
        if (System.currentTimeMillis() < dohUnhealthyUntil) {
            return fallback.lookup(hostname)
        }

        for (p in providers) {
            val ips = queryDoh(p, hostname)
            if (ips.isNotEmpty()) {
                val addrs = ips.mapNotNull { ip ->
                    runCatching { InetAddress.getByName(ip) }.getOrNull()
                }
                if (addrs.isNotEmpty()) {
                    cache[hostname] = Entry(addrs, System.currentTimeMillis() + cacheTtlMs)
                    dohUnhealthyUntil = 0L
                    return addrs
                }
            }
        }

        // DoH 全挂：标记一段时间，回退系统 DNS
        dohUnhealthyUntil = System.currentTimeMillis() + UNHEALTHY_COOLDOWN_MS
        return fallback.lookup(hostname)
    }

    private fun queryDoh(provider: DohProvider, hostname: String): List<String> = try {
        val url = provider.urlTemplate.format(hostname)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .get()
            .build()

        bootstrapClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) emptyList()
            else {
                val body = resp.body?.string().orEmpty()
                val parsed = runCatching {
                    json.decodeFromString(DohResponse.serializer(), body)
                }.getOrNull()
                parsed?.Answer
                    ?.filter { it.type == TYPE_A && it.data.isNotBlank() }
                    ?.map { it.data }
                    ?.distinct()
                    ?: emptyList()
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun String.isIpLiteral(): Boolean =
        matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) || contains(':')

    companion object {
        private const val TYPE_A = 1
        private const val PROVIDER_TIMEOUT_MS = 2500L
        private const val UNHEALTHY_COOLDOWN_MS = 60_000L

        val ALIDNS = DohProvider(
            host = "dns.alidns.com",
            ip = "223.5.5.5",
            urlTemplate = "https://dns.alidns.com/resolve?name=%s&type=A",
        )

        val DNSPOD = DohProvider(
            host = "doh.pub",
            ip = "1.12.12.12",
            urlTemplate = "https://doh.pub/dns-query?name=%s&type=A",
        )

        val CLOUDFLARE = DohProvider(
            host = "cloudflare-dns.com",
            ip = "1.1.1.1",
            urlTemplate = "https://cloudflare-dns.com/dns-query?name=%s&type=A",
        )

        /** 国内可达优先，Cloudflare 兜底。*/
        val DEFAULT_PROVIDERS = listOf(ALIDNS, DNSPOD, CLOUDFLARE)

        /** 共享实例，OkHttpClient 应复用它。*/
        val INSTANCE by lazy { DohDns() }
    }
}
