package com.gitmanager.data

import android.content.Context
import android.content.SharedPreferences
import com.gitmanager.theme.AccentOption
import java.util.UUID

/**
 * 应用级设置（外观等）。
 *
 * 与 LocalRepoStore 分开存：那份存的是"仓库相关"的会话数据，
 * 这份是"整个 App"的偏好。混在一起会导致清理仓库记录时
 * 把用户的外观设置一起清掉。
 *
 * 读写都同步返回而不是 Flow：设置项很少、变化频率极低，
 * 为它引入数据流只会让调用方多一层 collect。
 */
class SettingsStore private constructor(private val sp: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    )

    /**
     * 测试用构造：注入 SharedPreferences。
     *
     * 安全密码的校验逻辑（加盐、摘要、未设置时放行）是本应用里
     * 唯一"错了会安静地失效"的逻辑 —— 校验永远返回 true 也不会有任何
     * 崩溃或告警，只是防护形同虚设。这种代码不给测试口子等于没有测试。
     */
    internal constructor(@Suppress("UNUSED_PARAMETER") prefs2: SharedPreferences, forTest: Unit) : this(prefs2)


    /** 主题色。未知值回落到默认，不抛异常。 */
    var accent: AccentOption
        get() = AccentOption.fromKey(sp.getString(KEY_ACCENT, null))
        set(v) = sp.edit().putString(KEY_ACCENT, v.key).apply()

    /**
     * 远端仓库操作后是否自动刷新列表。
     *
     * 默认开：不做任何操作就静默变旧的数据最容易误导人——
     * 用户改完名字回列表发现还是旧的，会以为没改成功。
     * 关掉的场景主要是弱网/按流量计费，那时用户宁可手动点刷新。
     */
    var autoRefreshRemote: Boolean
        get() = sp.getBoolean(KEY_AUTO_REFRESH_REMOTE, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_REFRESH_REMOTE, v).apply()

    // ==================== 安全密码 ====================

    /** 是否已设置安全密码。*/
    val hasSafetyPassword: Boolean
        get() = sp.getString(KEY_SAFETY_HASH, null) != null

    /**
     * 设置/修改安全密码。
     *
     * 只存加盐 SHA-256，不存明文：这类本地防护的用途是"拦住拿着手机的人"，
     * 不是抗离线爆破。但存明文意味着一旦 SharedPreferences 被导出
     * （root、备份、adb backup），用户的常用密码就直接泄露了 ——
     * 人们在多处复用密码，这个代价远大于防护收益。
     */
    fun setSafetyPassword(password: String) {
        val salt = UUID.randomUUID().toString()
        sp.edit()
            .putString(KEY_SAFETY_HASH, hash(password, salt))
            .putString(KEY_SAFETY_SALT, salt)
            .apply()
    }

    /** 校验密码。未设置密码时返回 true（不拦）。*/
    fun verifySafetyPassword(password: String): Boolean {
        val stored = sp.getString(KEY_SAFETY_HASH, null) ?: return true
        val salt = sp.getString(KEY_SAFETY_SALT, null) ?: return false
        // 定长比较无必要（不是网络侧时序攻击场景），用 == 即可
        return hash(password, salt) == stored
    }

    /** 清除安全密码，之后高危操作不再需要验证。*/
    fun clearSafetyPassword() {
        sp.edit().remove(KEY_SAFETY_HASH).remove(KEY_SAFETY_SALT).apply()
    }

    private fun hash(password: String, salt: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = md.digest((salt + password).toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // ==================== 检查更新 ====================

    /**
     * 上次自动检查更新是在哪一天（LocalDate.toEpochDay）。0 表示从未检查。
     *
     * 存"日期"而不是"时间戳+24小时"：需求是"每日首次打开"，
     * 它按自然日算。用 24 小时间隔的话，早上 9 点查过一次，
     * 第二天 8 点打开就不查 —— 用户看到的是"今天没检查"。
     * epochDay 直接回答"今天查过没有"，也不受时区切换影响（同一时刻换时区，
     * 日期可能变，但那只会在换时区当天多查一次，无害）。
     */
    var lastUpdateCheckDay: Long
        get() = sp.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        set(v) = sp.edit().putLong(KEY_LAST_UPDATE_CHECK, v).apply()

    /**
     * 启动时是否自动检查更新。
     *
     * 默认开。做成开关是因为"每天一次静默联网"属于用户有权拒绝的行为：
     * 按流量计费的网络、或纯粹不想被 App 主动联网的人，需要一个开关。
     * 关掉不影响手动「检查更新」。
     */
    var autoCheckUpdate: Boolean
        get() = sp.getBoolean(KEY_AUTO_CHECK_UPDATE, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, v).apply()

    // ==================== 危险操作验证 ====================

    /**
     * 高危操作的验证强度。
     *
     * 安全密码本身只回答"密码是什么"，不回答"哪些操作要验"。
     * 后者是用户的偏好，而且直接决定防护是否够用：
     * 有人只想拦住误删仓库，有人希望每个删除都确认。
     *
     * 只给三档而不是逐项勾选：设置项超过 5 个用户就不看了，
     * 逐项勾选还会出现"删仓库要验、删 Release 不验"这种
     * 没人能解释清楚为什么的组合。
     */
    var dangerGuard: DangerGuard
        get() = DangerGuard.fromKey(sp.getString(KEY_DANGER_GUARD, null))
        set(v) = sp.edit().putString(KEY_DANGER_GUARD, v.key).apply()

    private companion object {
        const val KEY_ACCENT = "accent"
        const val KEY_LAST_UPDATE_CHECK = "last_update_check_at"
        const val KEY_AUTO_REFRESH_REMOTE = "auto_refresh_remote"
        const val KEY_SAFETY_HASH = "safety_password_hash"
        const val KEY_SAFETY_SALT = "safety_password_salt"
        const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
        const val KEY_DANGER_GUARD = "danger_guard"
    }
}
