package com.gitmanager.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.Parser
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * Markdown 渲染的数据模型。
 *
 * 为什么不直接转成一个巨大的 AnnotatedString：
 * 代码块要独立背景、表格要横向滚动、标题要不同字号与间距——
 * 这些都必须在布局层面表达，塞进单个 Text 里做不到。
 * 所以先解析成「块」，再由 Compose 逐块布局。
 */
sealed interface MdBlock {
    /**
     * @param center 是否居中（<div align="center"> 包裹的标题）
     * @param anchor  由标题文字生成的锚点名，供目录 [](){#锚点} 跳转
     */
    data class Heading(
        val level: Int,
        val text: AnnotatedString,
        val center: Boolean = false,
        val anchor: String = "",
    ) : MdBlock

    /**
     * @param center 是否居中
     */
    data class Paragraph(
        val text: AnnotatedString,
        val center: Boolean = false,
    ) : MdBlock
    data class Code(val code: String, val language: String?) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class BulletList(val items: List<List<MdBlock>>) : MdBlock
    data class OrderedList(val start: Int, val items: List<List<MdBlock>>) : MdBlock
    data class Table(val header: List<AnnotatedString>, val rows: List<List<AnnotatedString>>) : MdBlock
    /** 一组块（HTML 段落解析结果、或图文混排拆出的多个块）。*/
    data class Group(val blocks: List<MdBlock>) : MdBlock

    /**
     * 一行并排的图片。
     *
     * README 顶部的徽章（shields.io）是多个 ![badge] 连写在同一段里，
     * 逐张铺满整行会把 6 个徽章拉成 6 屏，必须并排流式排布。
     */
    data class ImageRow(val images: List<Image>, val center: Boolean) : MdBlock
    data class Rule(val dummy: Unit = Unit) : MdBlock
    /**
     * 图片。
     * @param widthDip 从 HTML width 属性解析出的期望宽度， 表示按内容自适应
     * @param center 是否居中（HTML 里 <p align="center"><img> 很常见）
     */
    data class Image(
        val alt: String,
        val url: String,
        val widthDip: Int? = null,
        val center: Boolean = false,
        /** 图片外层的链接（[![badge](img)](url) 这种写法），点击图片跳这里 */
        val linkUrl: String? = null,
    ) : MdBlock
}

/**
 * Markdown 解析器。
 *
 * 用 commonmark（CommonMark 参考实现）而不是自己写正则：
 * Markdown 的边界情况极多（嵌套列表、代码块里的星号、表格对齐语法），
 * 手写解析器会在真实 README 上到处出错。
 */
object MarkdownParser {

    private val extensions = listOf(
        TablesExtension.create(),
        StrikethroughExtension.create(),
        AutolinkExtension.create(),
    )

    private val parser: Parser = Parser.builder().extensions(extensions).build()

    /** 链接注解的 key，渲染层据此取出目标地址。*/
    const val LINK_TAG = "md-link"

    /**
     * @param linkColor 链接色由调用方从 MaterialTheme 传入。
     *        不用全局变量存：主题切换时全局值会串到别的页面，
     *        而解析和渲染是分开的两步，中间可能重组。
     */
    fun parse(
        markdown: String,
        linkColor: Color,
        baseUrl: String? = null,
        /** 链接点击回调；内部锚点也会走这里（url 以 # 开头） */
        onLink: (String) -> Unit = {},
    ): List<MdBlock> {
        val doc = parser.parse(markdown)
        return parseChildren(doc, linkColor, baseUrl, onLink)
    }

    private fun parseChildren(
        parent: Node,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        var centered = false
        var child = parent.firstChild
        while (child != null) {
            // <div align="center"> 和 </div> 是两个独立的 HtmlBlock，
            // 中间夹的才是要居中的内容。所以状态必须跨兄弟节点维持，
            // 单看某一个节点判断不出"我在不在居中容器里"。
            if (child is HtmlBlock) {
                when (centerContainerDelta(child.literal.orEmpty())) {
                    true -> { centered = true; child = child.next; continue }
                    false -> { centered = false; child = child.next; continue }
                    null -> Unit
                }
            }
            blockFor(child, linkColor, baseUrl, centered, onLink)?.let { out += it }
            child = child.next
        }
        return out
    }

    /**
     * 判断这段 HTML 是居中容器的开始/结束，还是自包含（不需要改状态）。
     * @return true=进入居中容器, false=离开, null=不影响
     */
    private fun centerContainerDelta(raw: String): Boolean? {
        val lower = raw.lowercase().trim()

        // 只认"纯粹的容器标签"：整段就是一个 <div ...> 或 </div>。
        // 危险在于把 <p>...</p> 这类自闭合内容误判成容器边界 ——
        // 那会把整段内容吞掉（而且不报错，表现为"内容凭空消失"）。
        val openOnly = Regex("""^<div[^>]*>$""").matches(lower)
        val closeOnly = Regex("""^</div\s*>$""").matches(lower)
        val centerOnly = Regex("""^<center[^>]*>$""").matches(lower)
        val centerClose = Regex("""^</center\s*>$""").matches(lower)

        val opensCentered = openOnly && (lower.contains("align=\"center\"") ||
            lower.contains("align='center'") ||
            lower.contains("text-align:center") ||
            lower.contains("text-align: center"))

        return when {
            opensCentered || centerOnly -> true
            closeOnly || centerClose -> false
            else -> null
        }
    }

    private fun blockFor(
        node: Node,
        linkColor: Color,
        baseUrl: String?,
        centered: Boolean,
        onLink: (String) -> Unit,
    ): MdBlock? = when (node) {
        is Heading -> MdBlock.Heading(
            level = node.level,
            text = inlineOf(node, linkColor, baseUrl, onLink),
            center = centered,
            anchor = slugify(plainText(node)),
        )
        is Paragraph -> paragraphBlock(node, linkColor, baseUrl, centered, onLink)
        is FencedCodeBlock -> MdBlock.Code(
            code = node.literal?.trimEnd() ?: "",
            language = node.info?.trim()?.substringBefore(' '),
        )
        is IndentedCodeBlock -> MdBlock.Code(node.literal?.trimEnd() ?: "", null)
        is BlockQuote -> MdBlock.Quote(parseChildren(node, linkColor, baseUrl, onLink))
        is BulletList -> MdBlock.BulletList(
            collectListItems(node).map { parseChildren(it, linkColor, baseUrl, onLink) }
        )
        is OrderedList -> MdBlock.OrderedList(
            start = if (node.markerStartNumber > 0) node.markerStartNumber else 1,
            items = collectListItems(node).map { parseChildren(it, linkColor, baseUrl, onLink) },
        )
        is ThematicBreak -> MdBlock.Rule()
        is TableBlock -> parseTable(node, linkColor, baseUrl, onLink)
        is HtmlBlock -> {
            val raw = node.literal?.trim().orEmpty()
            if (raw.isEmpty()) null else htmlBlockToMd(raw, linkColor, baseUrl, centered, onLink)
        }
        else -> null
    }

    /**
     * 内嵌 HTML → MdBlock。
     *
     * README 里的 HTML 绝大多数是这几种用途：
     *   1. <p align="center"> 居中放标题/徽章/封面图
     *   2. <img> 直接插图（GitHub 支持 HTML img）
     *   3. <details>/<summary> 折叠长内容
     *   4. <br> 换行、<a> 链接、<b>/<i>/<code> 行内样式
     * 用一个真 HTML 解析器处理，而不是正则——属性带引号、自闭合、
     * 嵌套结构用正则会错得很离谱。
     */
    private fun htmlBlockToMd(
        html: String,
        linkColor: Color,
        baseUrl: String?,
        centered: Boolean,
        onLink: (String) -> Unit,
    ): MdBlock? {
        val doc = runCatching { Jsoup.parseBodyFragment(html) }.getOrNull() ?: return null
        val body = doc.body() ?: return null

        val blocks = mutableListOf<MdBlock>()
        var hasImg = false

        // 逐个子元素转成块，保留各自语义
        body.children().forEach { el ->
            when (el.tagName().lowercase()) {
                "p", "div", "center", "section", "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val centered = el.attr("align").equals("center", true) ||
                        el.tagName().equals("center", true) ||
                        el.classNames().any { it.contains("center", true) }

                    // 段落里如果只有图片，提升为 Image 块（否则显示不出图）
                    val imgs = el.select("img")
                    val hasText = el.text().isNotBlank()
                    if (imgs.isNotEmpty() && !hasText) {
                        imgs.forEach { img ->
                            blocks += imageFromTag(img, baseUrl, centered)
                            hasImg = true
                        }
                        return@forEach
                    }

                    // 文字和图并存时两者都保留：只输出文字会让图静默消失
                    val text = inlineHtmlToAnnotated(el, linkColor, baseUrl, onLink)
                    if (text.isNotEmpty()) blocks += MdBlock.Paragraph(text, centered)
                    imgs.forEach { img ->
                        blocks += imageFromTag(img, baseUrl, centered)
                        hasImg = true
                    }
                }

                "img" -> {
                    blocks += imageFromTag(el, baseUrl, center = false)
                    hasImg = true
                }

                "br" -> Unit

                "details", "summary" -> {
                    // 折叠内容全部展开显示：README 里的 details 多是
                    // "点开看更新日志"，在移动端折叠交互收益不大，
                    // 但内容不能丢。
                    val inner = inlineHtmlToAnnotated(el, linkColor, baseUrl, onLink)
                    if (inner.isNotEmpty()) blocks += MdBlock.Paragraph(inner)
                }

                "ul", "ol" -> {
                    val items = el.select("> li").map { li ->
                        listOf<MdBlock>(
                            MdBlock.Paragraph(inlineHtmlToAnnotated(li, linkColor, baseUrl, onLink))
                        )
                    }
                    if (items.isNotEmpty()) {
                        if (el.tagName().equals("ol", true)) {
                            blocks += MdBlock.OrderedList(1, items)
                        } else {
                            blocks += MdBlock.BulletList(items)
                        }
                    }
                }

                "table" -> {
                    val rows = el.select("tr").map { tr ->
                        tr.select("td,th").map {
                            inlineHtmlToAnnotated(it, linkColor, baseUrl, onLink)
                        }
                    }
                    if (rows.isNotEmpty()) {
                        val header = if (el.select("thead").isNotEmpty() || el.select("th").isNotEmpty()) {
                            rows.first()
                        } else emptyList()
                        val body_ = if (header.isEmpty()) rows else rows.drop(1)
                        blocks += MdBlock.Table(header, body_)
                    }
                }

                "pre" -> {
                    blocks += MdBlock.Code(el.text(), null)
                }

                "hr" -> blocks += MdBlock.Rule()

                else -> {
                    val text = inlineHtmlToAnnotated(el, linkColor, baseUrl, onLink)
                    if (text.isNotEmpty()) blocks += MdBlock.Paragraph(text, centered)
                }
            }
        }

        // 兜底：整段没有块级结果但有文本，至少把纯文本显示出来
        if (blocks.isEmpty()) {
            val text = inlineHtmlToAnnotated(body, linkColor, baseUrl, onLink)
            if (text.isNotEmpty()) blocks += MdBlock.Paragraph(text, centered)
        }

        return when {
            blocks.isEmpty() -> null
            blocks.size == 1 && blocks[0] is MdBlock.Image -> blocks[0]
            else -> MdBlock.Group(blocks)
        }
    }

    private fun imageFromTag(img: Element, baseUrl: String?, center: Boolean): MdBlock.Image {
        val src = img.attr("src").ifBlank { img.attr("data-src") }
        val alt = img.attr("alt").ifBlank { img.attr("title") }
        // width 属性可能是 "600" 或 "600px"，也可能是百分比（忽略百分比）
        val widthRaw = img.attr("width").removeSuffix("px").trim()
        val width = widthRaw.toIntOrNull()?.takeIf { it in 16..2048 }
        return MdBlock.Image(
            alt = alt,
            url = resolveUrl(src, baseUrl),
            widthDip = width,
            center = center,
        )
    }

    /** HTML 行内节点 → AnnotatedString，保留加粗/斜体/代码/链接。*/
    private fun inlineHtmlToAnnotated(
        el: Element,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ): AnnotatedString = buildAnnotatedString {
        appendHtmlInline(el, this, linkColor, baseUrl, onLink)
    }

    private fun appendHtmlInline(
        node: org.jsoup.nodes.Node,
        builder: AnnotatedString.Builder,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ) {
        node.childNodes().forEach { child ->
            when {
                child is org.jsoup.nodes.TextNode -> {
                    // 压缩连续空白：HTML 里的换行缩进不应变成空格
                    builder.append(child.text().replace(Regex("[ \\t\\r\\n]+"), " "))
                }

                child is Element -> {
                    when (child.tagName().lowercase()) {
                        "br" -> builder.append("\n")
                        "b", "strong" -> withStyle(
                            builder, SpanStyle(fontWeight = FontWeight.Bold)
                        ) { appendHtmlInline(child, builder, linkColor, baseUrl, onLink) }
                        "i", "em" -> withStyle(
                            builder, SpanStyle(fontStyle = FontStyle.Italic)
                        ) { appendHtmlInline(child, builder, linkColor, baseUrl, onLink) }
                        "code", "tt" -> {
                            val start = builder.length
                            appendHtmlInline(child, builder, linkColor, baseUrl, onLink)
                            builder.addStyle(
                                SpanStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    background = Color(0x1A888888),
                                ),
                                start, builder.length,
                            )
                        }
                        "a" -> {
                            val start = builder.length
                            appendHtmlInline(child, builder, linkColor, baseUrl, onLink)
                            if (builder.length > start) {
                                val target = resolveLink(child.attr("href"), baseUrl)
                                builder.addStyle(
                                    SpanStyle(
                                        color = linkColor,
                                        textDecoration = TextDecoration.Underline,
                                    ),
                                    start, builder.length,
                                )
                                builder.addStringAnnotation(LINK_TAG, target, start, builder.length)
                            }
                        }
                        "img" -> builder.append("［图片］")
                        "script", "style" -> Unit
                        else -> appendHtmlInline(child, builder, linkColor, baseUrl, onLink)
                    }
                }
            }
        }
    }

    /**
     * 链接地址解析。
     *
     * 与图片不同：`#简介` 这种页内锚点必须原样保留，
     * 一旦被拼成绝对地址就永远跳不到本页的标题。
     */
    private fun resolveLink(url: String, baseUrl: String?): String {
        if (url.startsWith("#")) return url
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (url.startsWith("mailto:") || url.startsWith("data:")) return url
        return resolveUrl(url, baseUrl)
    }

    /**
     * 相对 URL 解析。
     *
     * README 里的图片几乎都是相对路径（./images/a.png、docs/x.jpg），
     * 不转成绝对地址就加载不出来——这是"图片显示不出来"的主要原因。
     *
     * @param baseUrl 形如 https://raw.githubusercontent.com/{owner}/{repo}/{branch}/
     */
    private fun resolveUrl(url: String, baseUrl: String?): String {
        if (url.isBlank()) return url
        // 已是绝对地址，原样返回
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        // data: / mailto: / 锚点等不处理
        if (url.startsWith("data:") || url.startsWith("mailto:") || url.startsWith("#")) return url
        if (baseUrl.isNullOrBlank()) return url

        return runCatching {
            java.net.URI(baseUrl).resolve(url).toString()
        }.getOrElse {
            // URI 解析失败（路径里有空格/中文未编码）时手工拼
            val base = baseUrl.trimEnd('/')
            val path = url.trimStart('/')
            if (url.startsWith("/")) {
                // 以 / 开头是仓库根路径，不能简单拼接
                val origin = base.substringBefore("/", base)
                origin + url
            } else "$base/$path"
        }
    }

    /**
     * 段落。
     *
     * README 顶部的一行徽章写法是：
     *   [![Platform](shield.svg)](#)  [![License](shield.svg)](LICENSE)
     * 图片不是段落的直接子节点，而是被 Link 包着。
     * 只判断 `第一子节点 is Image` 会漏掉它们，整行徽章就退化成
     * ［图片：Platform］ 这样的文字——这是用户看到的"图没显示"。
     */
    private fun paragraphBlock(
        node: Node,
        linkColor: Color,
        baseUrl: String?,
        centered: Boolean,
        onLink: (String) -> Unit,
    ): MdBlock? {
        val items = mutableListOf<MdBlock>()
        var child = node.firstChild
        var hasText = false

        while (child != null) {
            when (child) {
                // 裸图片
                is org.commonmark.node.Image -> {
                    items += imageOf(child, baseUrl, centered, null)
                }
                // 被链接包着的图片（徽章）—— 必须往里再看一层
                is Link -> {
                    val inner = child.firstChild
                    if (inner is org.commonmark.node.Image && inner.next == null) {
                        items += imageOf(
                            inner, baseUrl, centered,
                            resolveUrl(child.destination, baseUrl),
                        )
                    } else {
                        hasText = true
                    }
                }
                is SoftLineBreak, is HardLineBreak -> Unit
                is org.commonmark.node.Text -> if (child.literal.isNotBlank()) hasText = true
                else -> hasText = true
            }
            child = child.next
        }

        return when {
            // 纯图片（一张或多张并排）→ 并排流式排布，不铺满整行
            !hasText && items.isNotEmpty() -> MdBlock.ImageRow(
                images = items.filterIsInstance<MdBlock.Image>(),
                center = centered,
            )
            // 图文混排：文字在前，图在后单独成组
            hasText && items.isNotEmpty() -> MdBlock.Group(
                listOf(MdBlock.Paragraph(inlineOf(node, linkColor, baseUrl, onLink), centered)) +
                    items
            )
            hasText -> MdBlock.Paragraph(inlineOf(node, linkColor, baseUrl, onLink), centered)
            else -> null
        }
    }

    private fun imageOf(
        img: org.commonmark.node.Image,
        baseUrl: String?,
        center: Boolean,
        linkUrl: String?,
    ): MdBlock.Image {
        val title = img.title
        // 徽章图没有 width 属性，但 shields.io 的图很小，限制高度避免被拉宽
        val width = title?.let { Regex("""width=(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        return MdBlock.Image(
            alt = plainText(img),
            url = resolveUrl(img.destination, baseUrl),
            widthDip = width,
            center = center,
            linkUrl = linkUrl,
        )
    }

    /**
     * 标题 → 锚点名。
     *
     * 目录里写的是 [简介](#简介)，GitHub 的规则是：
     * 转小写、空格转 -、去掉除 - 和 _ 之外的标点，中文原样保留。
     * 必须公开：渲染层跳转时要用同一套规则反查，两处规则不一致就跳不过去。
     */
    fun slugify(text: String): String {
        val s = text.trim().lowercase()
            .replace(Regex("""\s+"""), "-")
            .replace(Regex("""[^\p{L}\p{N}\-_]"""), "")
        return s
    }

    private fun collectListItems(list: Node): List<Node> {
        val items = mutableListOf<Node>()
        var c = list.firstChild
        while (c != null) {
            if (c is ListItem) items += c
            c = c.next
        }
        return items
    }

    private fun parseTable(
        table: Node,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ): MdBlock? {
        val header = mutableListOf<AnnotatedString>()
        val rows = mutableListOf<List<AnnotatedString>>()

        // 结构是 TableBlock -> TableHead -> TableRow -> TableCell，
        // TableBody -> TableRow -> TableCell。必须逐层下降，
        // 不能只在 children 里找 TableRow（那会一个也找不到）。
        var section = table.firstChild
        while (section != null) {
            val isHead = section is TableHead
            var row = section.firstChild
            while (row != null) {
                if (row is TableRow) {
                    val cells = mutableListOf<AnnotatedString>()
                    var cell = row.firstChild
                    while (cell != null) {
                        if (cell is TableCell) cells += inlineOf(cell, linkColor, baseUrl, onLink)
                        cell = cell.next
                    }
                    if (isHead) header.addAll(cells) else rows += cells
                }
                row = row.next
            }
            section = section.next
        }
        if (header.isEmpty() && rows.isEmpty()) return null
        return MdBlock.Table(header, rows)
    }

    /** 把行内节点（粗体/斜体/链接/代码）转成带样式的 AnnotatedString。*/
    private fun inlineOf(
        parent: Node,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ): AnnotatedString = buildAnnotatedString {
        appendInline(parent, this, linkColor, baseUrl, onLink)
    }

    private fun appendInline(
        parent: Node,
        builder: AnnotatedString.Builder,
        linkColor: Color,
        baseUrl: String?,
        onLink: (String) -> Unit,
    ) {
        var child = parent.firstChild
        while (child != null) {
            when (child) {
                is org.commonmark.node.Text -> builder.append(child.literal)
                is SoftLineBreak -> builder.append(" ")
                is HardLineBreak -> builder.append("\n")
                is Code -> {
                    val start = builder.length
                    builder.append(child.literal)
                    builder.addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            background = Color(0x1A888888),
                        ),
                        start, builder.length,
                    )
                }
                is StrongEmphasis -> withStyle(builder, SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendInline(child, builder, linkColor, baseUrl, onLink)
                }
                is Emphasis -> withStyle(builder, SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInline(child, builder, linkColor, baseUrl, onLink)
                }
                is Strikethrough -> withStyle(
                    builder, SpanStyle(textDecoration = TextDecoration.LineThrough)
                ) { appendInline(child, builder, linkColor, baseUrl, onLink) }

                is Link -> {
                    val start = builder.length
                    appendInline(child, builder, linkColor, baseUrl, onLink)
                    if (builder.length > start) {
                        val target = resolveLink(child.destination, baseUrl)
                        builder.addStyle(
                            SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                            ),
                            start, builder.length,
                        )
                        // 只画下划线不够——必须带上可命中的注解才能点击，
                        // 这是"点目录没反应"的直接原因。
                        // 用 StringAnnotation 而非 LinkAnnotation：后者要
                        // ui-text 1.7+，而本工程锁在 BOM 2023.10.01（1.5.4）。
                        builder.addStringAnnotation(LINK_TAG, target, start, builder.length)
                    }
                }
                is org.commonmark.node.Image -> {
                    // 行内图片（文字中间夹图）仍降级为文字：
                    // 行内放图会撑破段落基线，视觉上更糟。
                    // 独立成段的图片走上面的 Image 块，能正常显示。
                    builder.append("［图片：${plainText(child)}］")
                }
                else -> appendInline(child, builder, linkColor, baseUrl, onLink)
            }
            child = child.next
        }
    }

    private inline fun withStyle(
        builder: AnnotatedString.Builder,
        style: SpanStyle,
        body: () -> Unit,
    ) {
        val start = builder.length
        body()
        builder.addStyle(style, start, builder.length)
    }

    private fun plainText(node: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            if (n is org.commonmark.node.Text) sb.append(n.literal)
            var c = n.firstChild
            while (c != null) { walk(c); c = c.next }
        }
        walk(node)
        return sb.toString()
    }
}


