package com.gitmanager.github

/**
 * 许可证全文。
 *
 * 全文放在 `src/main/resources/licenses/<key>.txt`，由 GitHub 官方
 * `GET /licenses/{key}` 接口原样取出（不是手抄），因为许可证是法律文本：
 * 少一句免责声明、错一个词，都可能让这段授权失去效力。
 *
 * 之所以不塞进 Kotlin 常量：13 份全文约 170KB，写进源码会让 Kotlin
 * 编译器反复处理这些字符串字面量，也把 APK 的 dex 撑大。放 resources
 * 是按需读取，只有用户真的写入某个许可证时才加载那一份。
 */
object LicenseText {

    /**
     * 需要填写版权信息的占位符。
     *
     * 只有 4 份模板带占位符（MIT / Apache-2.0 / BSD-2 / BSD-3），
     * 其余模板原文里就是空白（比如 CC0、Unlicense 不需要署名）。
     */
    private val PLACEHOLDERS = listOf(
        "[year]",
        "[yyyy]",
        "[fullname]",
        "[name of copyright owner]",
    )

    /** 该模板是否需要版权人与年份。UI 据此决定是否显示输入框。*/
    fun needsCopyrightInfo(template: LicenseTemplate): Boolean {
        val raw = raw(template) ?: return false
        return PLACEHOLDERS.any { raw.contains(it) }
    }

    /**
     * 取出模板原文。缺文件时返回 null，由调用方决定如何提示 ——
     * 不能在这里返回空串：写一个空 LICENSE 文件比不写更糟，
     * 它会让 GitHub 显示"未识别许可证"，而用户以为自己加上了。
     */
    fun raw(template: LicenseTemplate): String? {
        val path = "/licenses/${template.key}.txt"
        val stream = LicenseText::class.java.getResourceAsStream(path) ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * 生成填好版权信息的全文。
     *
     * @param year 年份，通常是当前年
     * @param holder 版权人（个人名或组织名）
     *
     * 占位符替换必须一次性完成：如果先替换 `[year]` 再替换 `[yyyy]`，
     * 而替换进去的内容本身包含 `[yyyy]` 这种字串（现实中几乎不可能，
     * 但没必要留下这个隐患），会二次替换出错。这里用单次正则替换。
     */
    fun render(
        template: LicenseTemplate,
        year: String,
        holder: String,
    ): String? {
        val raw = raw(template) ?: return null
        if (!needsCopyrightInfo(template)) return raw
        val y = year.ifBlank { "2024" }
        val h = holder.ifBlank { "The Authors" }
        // 单次扫描完成所有占位符替换
        val regex = Regex(PLACEHOLDERS.joinToString("|") { Regex.escape(it) })
        return regex.replace(raw) { m ->
            when (m.value) {
                "[year]", "[yyyy]" -> y
                else -> h
            }
        }
    }

    /** 推荐的版权人默认值：账号名，拿不到就用占位。*/
    fun defaultHolder(login: String?): String =
        login?.takeIf { it.isNotBlank() } ?: "The Authors"
}
