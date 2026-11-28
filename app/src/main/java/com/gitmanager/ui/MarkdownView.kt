package com.gitmanager.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Divider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.style.TextAlign
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * README 渲染入口。
 *
 * 解析成本不低（大 README 要几十毫秒），用 remember 按文本+链接色缓存，
 * 避免每次重组都重新解析导致滚动卡顿（规范附录 J）。
 */
@Composable
fun MarkdownView(
    markdown: String,
    modifier: Modifier = Modifier,
    /** 相对链接/图片的基准地址，如 .../raw.githubusercontent.com/o/r/main/ */
    baseUrl: String? = null,
    /**
     * 链接点击。传 null 表示只读展示。
     * 页内锚点（#简介）也会走这里，由调用方决定滚动行为。
     */
    onLink: ((String) -> Unit)? = null,
    /** 标题锚点 → 内容内 Y 偏移(px)，供目录跳转 */
    onAnchorPositions: ((Map<String, Float>) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val anchors = remember(markdown) { mutableMapOf<String, Float>() }

    // 承接链接点击：用 RealText 的 onTextLayout 拿到字符坐标才能命中
    val blocks = remember(markdown, cs.primary, baseUrl) {
        MarkdownParser.parse(markdown, cs.primary, baseUrl)
    }

    val anchorCb: ((String, Float) -> Unit)? = if (onAnchorPositions == null) null else { name, y ->
        anchors[name] = y
        onAnchorPositions(anchors.toMap())
    }

    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            MdBlockView(block, onLink, anchorCb)
            // 块间距按类型区分：标题上方留白更大，视觉上形成分组
            val gap = when (block) {
                is MdBlock.Heading -> if (index == 0) 4.dp else 16.dp
                is MdBlock.Rule -> 12.dp
                is MdBlock.ImageRow -> 6.dp
                else -> 10.dp
            }
            if (index != blocks.lastIndex) Spacer(Modifier.height(gap))
        }
    }
}

/**
 * 可点击的富文本。
 *
 * Compose 1.5 没有 LinkAnnotation（要 1.7+），
 * 所以用 StringAnnotation 标记区间 + 手动命中检测：
 * 布局完成后记录每段链接的字符矩形，点击时按坐标反查。
 */
@Composable
private fun RichText(
    text: AnnotatedString,
    style: TextStyle,
    onLink: ((String) -> Unit)?,
    center: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (onLink == null) {
        Text(
            text = text,
            style = style,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
            modifier = modifier.fillMaxWidth(),
        )
        return
    }

    val layout = remember(text) { mutableStateOf(null as TextLayoutResult?) }

    Text(
        text = text,
        style = style,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(text) {
                detectTapGestures { pos ->
                    val lr = layout.value ?: return@detectTapGestures
                    val offset = lr.getOffsetForPosition(pos)
                    // 先按字符定位链接，比遍历矩形更准（换行处矩形会重叠）
                    text.getStringAnnotations(MarkdownParser.LINK_TAG, offset, offset)
                        .firstOrNull()
                        ?.let { onLink(it.item) }
                }
            },
        onTextLayout = { layout.value = it },
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MdBlockView(
    block: MdBlock,
    onLink: ((String) -> Unit)?,
    onAnchor: ((String, Float) -> Unit)? = null,
) {
    when (block) {
        is MdBlock.Heading -> HeadingView(block, onAnchor)
        is MdBlock.Paragraph -> RichText(
            text = block.text,
            // GitHub 正文 line-height: 1.5。14sp * 1.5 ≈ 21sp，
            // 但中文在 1.5 下偏挤，取 22sp 兼顾两侧
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
            onLink = onLink,
            center = block.center,
        )
        is MdBlock.Code -> CodeView(block)
        is MdBlock.Quote -> QuoteView(block, onLink, onAnchor)
        is MdBlock.BulletList -> ListView(block.items, ordered = false, start = 1, onLink = onLink, onAnchor = onAnchor)
        is MdBlock.OrderedList ->
            ListView(block.items, ordered = true, start = block.start, onLink = onLink, onAnchor = onAnchor)
        is MdBlock.Table -> TableView(block, onLink)
        // GitHub 的 <hr> 是 2px 高、上下各 24px 留白（截图里那条明显的粗线）
        is MdBlock.Rule -> Divider(
            thickness = 2.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        is MdBlock.Image -> ImageView(block, onLink)
        // 一行并排的徽章：横向流式排布，放不下自动换行
        is MdBlock.ImageRow -> FlowRow(
            // GitHub 上徽章是 inline 元素，词间距约 4~6px，行距同字号。
            // 用 4.dp / 4.dp 更接近截图的紧凑感。
            horizontalArrangement = if (block.center) {
                Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
            } else {
                Arrangement.spacedBy(4.dp)
            },
            verticalArrangement = Arrangement.spacedBy(4.dp),
            // 居中时必须让 FlowRow 自己撑满，否则左右留白不对称
            modifier = if (block.center) Modifier.fillMaxWidth() else Modifier,
        ) {
            block.images.forEach { img -> BadgeImage(img, onLink) }
        }
        is MdBlock.Group -> Column {
            block.blocks.forEachIndexed { i, inner ->
                MdBlockView(inner, onLink, onAnchor)
                if (i != block.blocks.lastIndex) Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/**
 * 徽章图。
 *
 * GitHub 对 <img> 不做任何缩放，按图片原始像素显示。shields.io 的
 * badge 原始高度只有 20px、宽度 78~178px 不等，所以截图里 6 个徽章
 * 在窄屏上自然折成 3 行（2+2+2）。
 *
 * 这里也照做：
 *  - 高度用图片真实高度（不是写死 20dp）
 *  - 宽度按原始宽高比推导（不是写死估算）
 * 结果换行位置与 GitHub 一致。
 */
/**
 * 徽章图。
 *
 * 关键认知：shields.io 的徽章是 SVG，里面的「Android」是**矢量图形里的文字**，
 * 不是 Markdown 文本。所以：
 *   1. 不加 SvgDecoder 就解不出来 → 退回 alt 文本，只剩 "Platform"（值丢失的真因）
 *   2. 按 GitHub 的 110x20 CSS px 渲染，1 CSS px ≈ 1 dp，**不能除以屏幕密度**
 *
 * 高度统一 20.dp（shields.io 全部徽章都是 height="20"），
 * 宽度按固有宽高比推导 —— 比例是纯数值，不受 px/dp 影响，算起来最稳。
 */
@Composable
private fun BadgeImage(img: MdBlock.Image, onLink: ((String) -> Unit)?) {
    val painter = rememberAsyncImagePainter(
        ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
            .data(img.url)
            .crossfade(true)
            .build()
    )

    val state = painter.state
    val failed = state is AsyncImagePainter.State.Error

    // intrinsicSize 是 px，但 width/height 的**比值**与单位无关，
    // 所以做除法得到宽高比是安全的，不会引入密度错误。
    //
    // 必须先判 isSpecified 再读 width/height，顺序不能反 ——
    // Size 内部用一个特殊的 long 哨兵值表示 Unspecified，
    // 此时 getWidth()/getHeight() 会直接抛 IllegalStateException("Size is unspecified")，
    // 而不是返回 NaN 或 0。所以「先取值再判断」的写法根本走不到判断，
    // 在 Compose 重组时就会崩掉整个进程。
    val sz = painter.intrinsicSize
    val ratio = if (sz.isSpecified && sz.width > 0f && sz.height > 0f) {
        sz.width / sz.height
    } else null

    val clickable = if (onLink != null && !img.linkUrl.isNullOrBlank()) {
        Modifier.clickable { onLink(img.linkUrl!!) }
    } else Modifier

    if (failed) {
        // 加载失败时给出可读标签，比空白有用
        Box(
            Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                img.alt.ifBlank { "badge" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        return
    }

    Image(
        painter = painter,
        contentDescription = img.alt,
        modifier = Modifier
            .height(20.dp)
            // 宽度 = 高度 × 固有宽高比。ratio 未知时先占 4:1，
            // 加载完成后会修正（徽章宽度 78~178px，4:1 是中间值）
            .width((20f * (ratio ?: 4f)).dp)
            .then(clickable),
        // 盒子尺寸已等于固有比例，Fit 不会产生额外缩放，SVG 保持清晰
        contentScale = ContentScale.Fit,
    )
}

@Composable
private fun ImageView(block: MdBlock.Image, onLink: ((String) -> Unit)?) {
    // state 记录加载失败，用于显示可读的错误而不是空白
    var failed by remember(block.url) { mutableStateOf(false) }

    val alignment = if (block.center) Alignment.CenterHorizontally else Alignment.Start

    Column(Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
        if (block.url.isBlank() || failed) {
            // 失败时给可读占位：显示 alt 和原因，不能只留白
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (block.alt.isNotBlank()) "［图片加载失败：${block.alt}］"
                    else "［图片加载失败］",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            AsyncImage(
                model = block.url,
                contentDescription = block.alt.ifBlank { "README 图片" },
                modifier = Modifier
                    .then(
                        if (block.widthDip != null) {
                            Modifier.widthIn(max = block.widthDip.dp)
                        } else Modifier.fillMaxWidth()
                    )
                    .clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.FillWidth,
                onError = { failed = true },
            )
        }

        if (block.alt.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                block.alt,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = if (block.center) TextAlign.Center else TextAlign.Start,
            )
        }
    }
}

@Composable
private fun HeadingView(
    block: MdBlock.Heading,
    onAnchor: ((String, Float) -> Unit)?,
) {
    // 字号按层级明显递减：H1 要一眼看出是标题（参考 GitHub 的 2em/1.5em/1.25em）。
    // 原来的 titleLarge(22sp) 和正文 14sp 差得不够，H1 看起来不像标题。
    val style = when (block.level) {
        1 -> MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp, lineHeight = 40.sp)
        2 -> MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 30.sp)
        3 -> MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 26.sp)
        else -> MaterialTheme.typography.titleSmall
    }

    Column(
        modifier = if (onAnchor != null) {
            Modifier.onGloballyPositioned { c ->
                // 记录标题在 Markdown 内容内的 Y 偏移，供目录跳转
                onAnchor(block.anchor, c.positionInParent().y)
            }
        } else Modifier,
        horizontalAlignment = if (block.center) Alignment.CenterHorizontally
        else Alignment.Start,
    ) {
        // GitHub 的 h1/h2 都有 border-bottom（截图里 RayMaxPlayer 下面那条线）。
        // 原文的 <div align="center"> 只是居中，并不取消横线——之前为了"好看"
        // 去掉它是错的，用户看到的就是缺一条线。
        if (block.level <= 2) {
            Divider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        Text(
            block.text,
            style = style,
            // GitHub 的标题权重统一是 600（SemiBold），不是 Bold
            fontWeight = FontWeight.SemiBold,
            textAlign = if (block.center) TextAlign.Center else TextAlign.Start,
            modifier = if (block.center) Modifier.fillMaxWidth() else Modifier,
        )
    }
}

@Composable
private fun CodeView(block: MdBlock.Code) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(cs.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(10.dp),
    ) {
        // 语言名放右上角，方便确认代码类型（不做语法高亮：
        // 高亮需要完整词法分析器，体积代价远大于收益）
        block.language?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(bottom = 4.dp),
            )
        }
        Text(
            block.code,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
    }
}

@Composable
private fun QuoteView(
    block: MdBlock.Quote,
    onLink: ((String) -> Unit)?,
    onAnchor: ((String, Float) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth()) {
        // 左侧竖线表达"引用"，比缩进更直观
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(2.dp),
                )
                .defaultMinSize(minHeight = 16.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            block.blocks.forEach { MdBlockView(it, onLink, onAnchor) }
        }
    }
}

@Composable
private fun ListView(
    items: List<List<MdBlock>>,
    ordered: Boolean,
    start: Int,
    onLink: ((String) -> Unit)?,
    onAnchor: ((String, Float) -> Unit)? = null,
) {
    Column {
        items.forEachIndexed { i, blocks ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(
                    if (ordered) "${start + i}." else "•",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(20.dp),
                )
                Column(Modifier.weight(1f)) {
                    blocks.forEach { MdBlockView(it, onLink, onAnchor) }
                }
            }
        }
    }
}

@Composable
private fun TableView(block: MdBlock.Table, onLink: ((String) -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    // 表格必须可横向滚动：README 里的表格经常比屏幕宽
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(
            Modifier
                .background(cs.surfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(8.dp),
        ) {
            if (block.header.isNotEmpty()) {
                TableRowView(block.header, header = true)
                Divider(color = cs.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
            }
            block.rows.forEach { TableRowView(it, header = false) }
        }
    }
}

@Composable
private fun TableRowView(cells: List<AnnotatedString>, header: Boolean) {
    Row {
        cells.forEach { cell ->
            Text(
                cell,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                // 列宽不固定：Markdown 表格没有列宽信息，
                // 按内容自适应比强行等分更接近原意
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
