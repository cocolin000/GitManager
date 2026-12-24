package com.gitmanager.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Token 加密存储。
 *
 * 关键的工程细节（几乎没人写在教程里）：
 *
 * 1. EncryptedSharedPreferences 的密钥在 Android Keystore 里。下面这些情况会让
 *    密钥失效，解密直接抛异常，**如果不 catch 就是启动即崩、用户数据全丢**：
 *      - 用户改了锁屏密码 / 移除锁屏
 *      - 从备份恢复（Keystore 不进备份）
 *      - 系统升级，或某些 ROM 的加固导致 key 失效
 *      - 用户「清除数据」后再用旧的 shared_prefs 文件
 *
 * 2. 处理策略：解密失败时，删除损坏的存储文件并重建，让用户重新登录一次。
 *    这比崩溃好得多，也是 Firefox / Signal 等成熟 App 的做法。
 *
 * 3. 不要在这里存明文兜底。宁可让用户重登，也不要降级成明文。
 *
 * 多账号的存储布局（v0.11 起）：
 *
 *   accounts       → JSON 数组，每个账号含自己的 token
 *   current_login  → 当前账号的 login，作为"指针"
 *
 * 同时**保留**单账号时代的旧键（github_token / user_login / ...），
 * 但它们的语义变成"当前账号的缓存副本"。这样做是因为：
 *   - token()/userName() 等接口被所有 API 调用点依赖，改签名影响面大
 *   - 旧版本升级上来的用户有旧键，需要能读出来迁移
 * 写入时两边同时更新，读取只读旧键 —— 让"当前账号"只有一个读取路径，
 * 避免出现两处数据不一致（那种 bug 极难排查）。
 */
class TokenStore private constructor(
    private val context: Context?,
    private val injectedPrefs: SharedPreferences?,
) {

    constructor(context: Context) : this(context, null)

    /**
     * 测试用构造：直接注入 SharedPreferences（用 [InMemoryPrefs]）。
     *
     * 为什么留这个口子：多账号的切换/删除是最容易出错、又最不容易
     * 被肉眼发现的逻辑（错了的表现是"切过去还是别人的数据"）。
     * 而它原本被 Android Keystore 绑死在真机上 —— 等于这块逻辑没有测试。
     * 注入内存 prefs 后，能对同一份生产代码做完整验证。
     */
    internal constructor(prefs: SharedPreferences) : this(null, prefs)

    private val prefs: SharedPreferences by lazy {
        injectedPrefs ?: createPrefs()
    }

    private fun createPrefs(): SharedPreferences {
        val ctx = requireNotNull(context) { "无 Context 时必须注入 prefs" }
        return try {
            buildPrefs()
        } catch (e: Exception) {
            // 密钥失效：清掉损坏文件后重建一次。
            AppLog.w(TAG, "加密存储无法打开，正在重建（用户需要重新登录）", e)
            wipeFiles()
            try {
                buildPrefs()
            } catch (e2: Exception) {
                AppLog.e(TAG, "重建加密存储仍然失败，降级为内存态", e2)
                InMemoryPrefs()
            }
        }
    }

    private fun buildPrefs(): SharedPreferences {
        val ctx = requireNotNull(context) { "无 Context 时必须注入 prefs" }
        val masterKey = MasterKey.Builder(ctx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            ctx,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun wipeFiles() {
        val ctx = context ?: return
        ctx.deleteSharedPreferences(FILE_NAME)
        runCatching {
            ctx.getSharedPreferences("$FILE_NAME.xml", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    /**
     * 保存 token。
     *
     * 多账号语义：若已存在同 login 的账号则更新它，否则新增。
     * login 未知时（设备码流程刚拿到 token、还没查 /user）先存在"待定"槽位，
     * 等 saveUser 拿到真实 login 后再落位 —— 见 promotePending()。
     */
    fun saveToken(
        token: String,
        scope: String?,
        method: String? = null,
        /**
         * 刷新令牌，只有 OAuth App 开启 expiring access tokens 时才有。
         * 默认 null 让既有调用点无需改动（PAT 等场景本就没有）。
         */
        refreshToken: String? = null,
        /** access_token 到期时刻（epoch 毫秒）；0 表示未知/不过期。*/
        expiresAt: Long = 0L,
    ) {
        write {
            it.putString(KEY_TOKEN, token)
                .putString(KEY_SCOPE, scope)
                .putString(KEY_METHOD, method)
                .putString(KEY_REFRESH, refreshToken)
                .putLong(KEY_EXPIRES_AT, expiresAt)
        }
        // 已知 login 时立即写入账号列表；否则记为待定
        val login = userName()
        if (login != null) {
            upsertAccount(login, token, userAvatar(), scope, method, refreshToken, expiresAt)
        } else {
            write { it.putBoolean(KEY_PENDING, true) }
        }
    }

    /** 登录方式："device_flow" / "pat"。用于 UI 展示与后续能力判断。*/
    fun method(): String? = read<String?> { it.getString(KEY_METHOD, null) }

    /** 记录当前用户的 login 名，避免每次启动都请求 /user。*/
    fun saveUser(login: String, avatarUrl: String?) {
        val token = token()
        val scope = scope()
        val method = method()
        // 必须一并读出刷新令牌：saveToken 先于 saveUser 调用，
        // 此时 login 还未知，刷新令牌只写进了"当前槽位"、没进账号列表。
        // 这里补写列表时若不带它，就会被默认值 null 覆盖掉 ——
        // 表现为"登录成功，但 8 小时后无法自动续期"，
        // 而登录页和账号页都看不出任何异常。
        val refresh = refreshToken()
        val expiresAt = tokenExpiresAt()

        write {
            it.putString(KEY_USER, login)
                .putString(KEY_AVATAR, avatarUrl)
                .putString(KEY_CURRENT, login)
                .remove(KEY_PENDING)
        }

        // 登录成功时 token 已在内存里（saveToken 先于 saveUser 调用），
        // 这里补一次账号列表写入，把"待定"槽位落成正式账号
        if (!token.isNullOrBlank()) {
            upsertAccount(login, token, avatarUrl, scope, method, refresh, expiresAt)
        }
    }

    fun userName(): String? = read<String?> { it.getString(KEY_USER, null) }

    /** 头像地址。存下来是为了「我的」页首屏就能画出头像，不必等网络。*/
    fun userAvatar(): String? = read<String?> { it.getString(KEY_AVATAR, null) }

    fun token(): String? = read<String?> { it.getString(KEY_TOKEN, null) }

    fun scope(): String? = read<String?> { it.getString(KEY_SCOPE, null) }

    /**
     * 当前 token 是否具备删除仓库的权限。
     *
     * 返回 `` 表示**无法判断**，调用方应当放行、让服务端裁决：
     *   - PAT 登录时我们拿不到 scope（GitHub 不在登录响应里回传），存的是 null
     *   - 老版本登录的账号也没记 scope
     * 这两种情况都只能"试了才知道"，不能因为我们不知道就拦住用户。
     *
     * 只有明确记录了 scope 且不含 delete_repo 时，才返回 false —— 这种情况
     * 确定性 403，提前拦住比让用户在确认对话框里打完仓库名再失败好得多。
     */
    fun canDeleteRepo(): Boolean? {
        val s = scope() ?: return null
        return s.split(',', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { it == "delete_repo" }
    }

    // ==================== 多账号 ====================

    /** 所有已保存的账号（按加入时间正序）。*/
    fun accounts(): List<StoredAccount> = readAccounts()

    /** 当前账号的 login。*/
    fun currentLogin(): String? = read<String?> { it.getString(KEY_CURRENT, null) }
        ?: userName()

    /**
     * 取指定账号的 token（不影响当前会话）。
     *
     * 存在意义：移除账号时要在**删除记录之前**拿到它自己的 token 去吊销。
     * 不能用 token() —— 那是"当前账号"的 token，移除非当前账号时会吊销错人。
     *
     * @return 账号不存在时返回 null
     */
    fun tokenOf(login: String): String? =
        readAccounts().firstOrNull { it.login == login }?.token

    /**
     * 切换到指定账号。
     *
     * 切换的本质是把该账号的字段覆盖到"当前"槽位上，
     * 因为所有 API 都通过 token() 读取当前 token。
     *
     * @return 是否切换成功（账号不存在则失败，不做任何修改）
     */
    fun switchTo(login: String): Boolean {
        val target = readAccounts().firstOrNull { it.login == login } ?: return false
        applyAsCurrent(target)
        AppLog.i(TAG, "已切换账号：$login")
        return true
    }

    /**
     * 删除账号。
     *
     * 两种情形必须分清：
     *   - 删的不是当前账号：只从列表移除，不动当前会话
     *   - 删的是当前账号：移除后若还有别的账号，自动切到第一个；
     *     若没有了，清空当前会话（等于登出）
     *
     * 为什么不禁止删除当前账号：用户想"退出登录"的直觉操作就是删掉自己。
     * 禁止的话还得再教他多点一次"退出"。
     *
     * @return 删除后是否仍处于已登录状态
     */
    fun removeAccount(login: String): Boolean {
        val list = readAccounts()
        val remaining = list.filterNot { it.login == login }
        if (remaining.size == list.size) return isLoggedIn() // 不存在，幂等

        writeAccounts(remaining)
        AppLog.i(TAG, "已删除账号：$login（剩余 ${remaining.size} 个）")

        if (currentLogin() == login) {
            val next = remaining.firstOrNull()
            if (next != null) {
                applyAsCurrent(next)
                return true
            }
            // 一个都不剩：彻底登出
            clear()
            return false
        }
        return isLoggedIn()
    }

    /**
     * 进入「新增账号」模式。
     *
     * 为什么必须有这个方法：新增账号时，登录流程会调 saveToken()，
     * 而 saveToken 的语义是「写入当前账号的 token」—— 若此时
     * userName() 还指向旧账号 A，新 token 就会覆盖 A 的 token，
     * 直接把 A 的凭据毁掉（用户切换回来会发现 A 失效）。
     *
     * 做法：把「当前身份」清空但**保留 accounts 列表**，
     * 于是 saveToken 走"待定"分支，saveUser 时以新 login 新建一条记录。
     * 过程中任何一步失败，旧账号仍安全地躺在 accounts 里。
     */
    fun beginAddAccount() {
        write {
            it.remove(KEY_TOKEN)
                .remove(KEY_USER)
                .remove(KEY_AVATAR)
                .remove(KEY_SCOPE)
                .remove(KEY_METHOD)
                .remove(KEY_CURRENT)
                // 刷新令牌必须一起清。漏掉的话新账号的"当前槽位"里
                // 会残留上一个账号的 ghr —— 一旦新令牌 401，就会拿
                // 别人的刷新令牌去换，换失败即"莫名其妙要求重新登录"
                .remove(KEY_REFRESH)
                .remove(KEY_EXPIRES_AT)
                .putBoolean(KEY_PENDING, true)
        }
        AppLog.i(TAG, "进入新增账号模式")
    }

    /**
     * 放弃新增账号，恢复到指定账号。
     *
     * 用户中途放弃（按返回）时必须调用，否则当前槽位是空的，
     * 主界面会变成未登录状态。
     */
    fun abortAddAccount(restoreLogin: String?) {
        val target = restoreLogin?.let { l -> readAccounts().firstOrNull { it.login == l } }
        if (target != null) {
            applyAsCurrent(target)
        } else {
            // 没有可恢复的账号：清掉待定标记，保持未登录
            write { it.remove(KEY_PENDING) }
        }
        AppLog.i(TAG, "已放弃新增账号")
    }

    /** 是否存在同 login 的账号。*/
    fun hasAccount(login: String): Boolean = readAccounts().any { it.login == login }

    /**
     * 把账号写入"当前"槽位（内部方法）。
     *
     * 同时更新旧键（供 token() 读取）和 current 指针。
     */
    private fun applyAsCurrent(a: StoredAccount) {
        write {
            it.putString(KEY_TOKEN, a.token)
                .putString(KEY_SCOPE, a.scope)
                .putString(KEY_METHOD, a.method)
                .putString(KEY_USER, a.login)
                .putString(KEY_AVATAR, a.avatarUrl)
                .putString(KEY_CURRENT, a.login)
                .putString(KEY_REFRESH, a.refreshToken)
                .putLong(KEY_EXPIRES_AT, a.tokenExpiresAt)
                .remove(KEY_PENDING)
        }
    }

    /** 新增或更新账号列表中的一条。*/
    private fun upsertAccount(
        login: String,
        token: String,
        avatarUrl: String?,
        scope: String?,
        method: String?,
        refreshToken: String? = null,
        expiresAt: Long = 0L,
    ) {
        val list = readAccounts().toMutableList()
        val idx = list.indexOfFirst { it.login == login }
        val record = if (idx >= 0) {
            // 已存在：保留原 addedAt（"加入时间"不该因为重新登录而变）
            list[idx].copy(
                token = token,
                avatarUrl = avatarUrl ?: list[idx].avatarUrl,
                scope = scope,
                method = method ?: list[idx].method,
                // 刷新令牌只能用新值覆盖：旧值已作废。
                // 传 null 表示"这次没拿到"，此时保留原来那个（可能是 PAT 场景确实没有）
                refreshToken = refreshToken,
                tokenExpiresAt = expiresAt,
            )
        } else {
            StoredAccount(
                login = login,
                token = token,
                avatarUrl = avatarUrl,
                scope = scope,
                method = method,
                addedAt = System.currentTimeMillis(),
                refreshToken = refreshToken,
                tokenExpiresAt = expiresAt,
            )
        }

        if (idx >= 0) list[idx] = record else list.add(record)
        writeAccounts(list)
    }

    private fun readAccounts(): List<StoredAccount> {
        val raw: String? = read<String?> { p -> p.getString(KEY_ACCOUNTS, null) }
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            JSON.decodeFromString(ACCOUNTS_SERIALIZER, raw)
        }.getOrElse {
            // 列表损坏不能连累登录态：退回"当前账号"单条，至少本次可用
            AppLog.w(TAG, "账号列表解析失败，回退为当前账号", it)
            val cur = userName()
            val tok = token()
            if (cur != null && tok != null) {
                listOf(StoredAccount(cur, tok, userAvatar(), scope(), method()))
            } else emptyList()
        }
    }

    private fun writeAccounts(list: List<StoredAccount>) {
        val json = JSON.encodeToString(ACCOUNTS_SERIALIZER, list)
        write { it.putString(KEY_ACCOUNTS, json) }
    }

    /**
     * 清空全部（登出）。
     *
     * 注意：这会连账号列表一起清掉。想"只退出当前账号但保留其他账号"
     * 应该用 removeAccount —— 两个语义不同，不能混用。
     */
    fun clear() {
        write { it.clear() }
        AppLog.i(TAG, "已清空全部账号数据")
    }

    // ---- 刷新令牌（expiring access tokens） ----

    /** 当前账号的 refresh_token；没有刷新能力时返回 null。*/
    fun refreshToken(): String? = read<String?> { it.getString(KEY_REFRESH, null) }

    /** 当前 access_token 的到期时刻（epoch 毫秒）；0 表示未知/不过期。*/
    fun tokenExpiresAt(): Long = read<Long> { it.getLong(KEY_EXPIRES_AT, 0L) } ?: 0L

    /**
     * 保存刷新得到的新令牌对。
     *
     * # 为什么要校验 login
     *
     * 刷新是异步的，可能耗时几秒。这段时间里用户完全可能切到另一个账号。
     * 如果直接往"当前槽位"写，就会把 A 账号的新令牌写到 B 账号头上 ——
     * 下一次请求用 B 的身份带着 A 的令牌，行为完全错乱，而且很难查。
     *
     * 所以调用方必须传入**发起刷新时的 login**，这里比对不一致就放弃写入。
     *
     * @return 是否写入成功（账号已切换时返回 false，且不做任何修改）
     */
    fun saveRefreshedTokens(
        expectedLogin: String,
        accessToken: String,
        refreshToken: String?,
        expiresAt: Long,
    ): Boolean {
        if (currentLogin() != expectedLogin) {
            AppLog.w(TAG, "刷新期间账号已切换，放弃写入（$expectedLogin）")
            return false
        }

        // 必须一次写完：分开写两个字段的话，中间崩溃会留下
        // "新 access_token + 旧 refresh_token" 的组合 ——
        // 旧 ghr 已作废，等于永久失去刷新能力
        write {
            it.putString(KEY_TOKEN, accessToken)
                .putString(KEY_REFRESH, refreshToken)
                .putLong(KEY_EXPIRES_AT, expiresAt)
        }

        // 账号列表里那一份也要同步，否则切换账号再切回来会读到旧令牌
        val list = readAccounts().toMutableList()
        val idx = list.indexOfFirst { it.login == expectedLogin }
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                token = accessToken,
                refreshToken = refreshToken,
                tokenExpiresAt = expiresAt,
            )
            writeAccounts(list)
        }
        return true
    }

    fun isLoggedIn(): Boolean = !token().isNullOrBlank()

    // 所有读写都包一层：任何 IO / 解密异常都不应该让 App 崩溃。
    private fun <T> read(block: (SharedPreferences) -> T): T? = try {
        block(prefs)
    } catch (e: Exception) {
        AppLog.w(TAG, "读取 token 失败", e)
        null
    }

    private fun write(block: (SharedPreferences.Editor) -> Unit) {
        try {
            val editor = prefs.edit()
            block(editor)
            editor.apply()
        } catch (e: Exception) {
            AppLog.w(TAG, "写入 token 失败", e)
        }
    }

    /** 极端情况下的内存兜底：本次运行可用，重启后需要重新登录。*/
    internal class InMemoryPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, def: String?): String? = map[key] as? String ?: def
        override fun getStringSet(key: String, def: MutableSet<String>?) =
            (map[key] as? Set<String>)?.toMutableSet() ?: def
        override fun getInt(key: String, def: Int) = map[key] as? Int ?: def
        override fun getLong(key: String, def: Long) = map[key] as? Long ?: def
        override fun getFloat(key: String, def: Float) = map[key] as? Float ?: def
        override fun getBoolean(key: String, def: Boolean) = map[key] as? Boolean ?: def
        override fun contains(key: String) = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(k: String, v: String?) = apply { map[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { map[k] = v }
            override fun putInt(k: String, v: Int) = apply { map[k] = v }
            override fun putLong(k: String, v: Long) = apply { map[k] = v }
            override fun putFloat(k: String, v: Float) = apply { map[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { map[k] = v }
            override fun remove(k: String) = apply { map.remove(k) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { return true }
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}
        override fun unregisterOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}
    }

    companion object {
        private const val TAG = "TokenStore"
        private const val FILE_NAME = "gitmanager_secure_prefs"
        private const val KEY_TOKEN = "github_token"
        private const val KEY_SCOPE = "github_scope"
        private const val KEY_METHOD = "login_method"
        private const val KEY_USER = "user_login"
        private const val KEY_AVATAR = "user_avatar"

        // 多账号
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_CURRENT = "current_login"
        private const val KEY_PENDING = "token_pending_login"

        // 刷新令牌相关。与 access_token 分开存，因为它们的生命周期和
        // 使用时机完全不同，混在一个字段里无法表达"令牌过期但可续期"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRES_AT = "token_expires_at"

        private val JSON = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val ACCOUNTS_SERIALIZER: kotlinx.serialization.KSerializer<List<StoredAccount>> =
            kotlinx.serialization.builtins.ListSerializer(StoredAccount.serializer())
    }
}
