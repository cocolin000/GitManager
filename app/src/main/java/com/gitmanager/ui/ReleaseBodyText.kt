package com.gitmanager.ui

/**
 * 更新说明正文的换行处理。
 *
 * ## 为什么需要它
 * Markdown（CommonMark）把**单个换行**定义为 soft break，渲染时按规范
 * 变成空格。用户在输入框里按回车写了两行，看到的结果却是挤在一行，
 * 这是最常见的"换行丢了"报错来源 —— 而它不是渲染器的 bug，
 * 是规范如此。GitHub 网页上同样如此。
 *
 * 硬换行的写法只有两种：行尾两个空格，或行尾反斜杠。
 * 用户不可能知道这个，所以由这里在**保存时**补上。
 *
 * ## 为什么在存储侧补而不是渲染侧
 * 如果只改我们自己的渲染器（把 soft break 画成换行），服务端存的内容
 * 依旧是软的：GitHub 网页、别人的客户端看到的还是挤成一行。
 * 正文是用户的作品，要让它在哪里看都对。
 *
 * ## 为什么不改 body 原文显示
 * 这里只在**发送给服务端之前**转换。输入框里用户还是看到自己敲的原样，
 * 不会突然冒出反斜杠或空格。
 */
object ReleaseBodyText {

    /**
     * 把正文里的软换行变成硬换行。
     *
     * 规则与 Markdown 解析器保持一致，避免"转换后反而变味"：
     *  - 已经是硬换行的（行尾反斜杠）不再动，避免变成反斜杠+空格
     *  - 空行（段落分隔）不动：空行本来就产生段落间距，
     *    再加行尾空格只会在服务端留下无意义的空白
     *  - 代码块（``` 围栏内）不动：代码里的换行本来就是真换行，
     *    加行尾空格会污染代码内容
     *  - 行尾已有两个及以上空格的，视为已处理
     */
    fun hardenLineBreaks(body: String): String {
        if (body.isEmpty()) return body
        val lines = body.split("\n")
        val out = ArrayList<String>(lines.size)
        var inFence = false

        for (i in lines.indices) {
            val line = lines[i]
            val isFenceLine = line.trimStart().startsWith("```") ||
                line.trimStart().startsWith("~~~")
            if (isFenceLine) inFence = !inFence

            val next = lines.getOrNull(i + 1)
            // 只有"下一行还有内容、且不是空行"的时候才需要硬换行。
            // 空行表示另起一段，段落间距已经把它分开了。
            val needsBreak = next != null && next.isNotBlank() && line.isNotBlank()
            val alreadyHard = line.endsWith("  ") || line.endsWith("\\")

            out += if (needsBreak && !alreadyHard && !inFence && !isFenceLine) {
                "$line  "
            } else {
                line
            }
        }
        return out.joinToString("\n")
    }

    /**
     * 提交前统一处理。空白正文就当没有正文。
     */
    fun forSubmit(body: String): String? {
        val hardened = hardenLineBreaks(body)
        return hardened.takeIf { it.isNotBlank() }
    }
}
