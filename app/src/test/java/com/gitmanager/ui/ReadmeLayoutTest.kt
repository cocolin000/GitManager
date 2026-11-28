package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 对照真实 README（RayMaxPlayer）逐条验证渲染结构。
 *
 * 这份 README 是第一张截图的实际来源，它的特征代表了大量
 * Android 项目 README 的写法：整篇包在 <div align="center"> 里、
 * 徽章写成 [![x](svg)](url)、目录用 [#中文锚点]。
 *
 * 每个用例都对应一个曾经出错的地方，不是凭空构造的边界。
 */
class ReadmeLayoutTest {

    private val linkColor = Color(0xFF2F6FB0)
    private val base = "https://raw.githubusercontent.com/cocolin000/Ray_Max_Player/main/"

    private fun parse(md: String) = MarkdownParser.parse(md, linkColor, base)

    private fun flatten(blocks: List<MdBlock>): List<MdBlock> = blocks.flatMap { b ->
        when (b) {
            is MdBlock.Group -> flatten(b.blocks)
            is MdBlock.Quote -> listOf(b) + flatten(b.blocks)
            is MdBlock.BulletList -> listOf(b) + flatten(b.items.flatten())
            is MdBlock.OrderedList -> listOf(b) + flatten(b.items.flatten())
            else -> listOf(b)
        }
    }

    /** 用户提供的真实 README 头部（节选，结构与原文一致）。*/
    private val readme = """
        <div align="center">

        # RayMaxPlayer

        **Android 短剧 / 影视聚合播放器**

        单页 Web 前端 + 原生壳 · 零第三方依赖 · APK 约 5 MB

        [![Platform](https://img.shields.io/badge/platform-Android-green.svg)](#)
        [![Min SDK](https://img.shields.io/badge/minSdk-26%20%28Android%208.0%29-brightgreen.svg)](#)
        [![License](https://img.shields.io/badge/license-MIT-lightgrey.svg)](LICENSE)

        </div>

        ---

        ## 目录

        - [简介](#简介)
        - [功能特性](#功能特性)
        - [安装](#安装)

        ## 简介

        RayMaxPlayer 把多个第三方短剧聚合到同一个播放界面。

        ## 功能特性

        - **聚合搜索**：多数据源关键词搜索
    """.trimIndent()

    // ---------------- 居中（图1 的核心差异）----------------

    @Test
    fun h1_inside_center_div_is_centered() {
        val h1 = flatten(parse(readme)).filterIsInstance<MdBlock.Heading>()
            .first { it.level == 1 }
        assertEquals("RayMaxPlayer", h1.text.text)
        assertTrue(
            "<div align=\"center\"> 包住的 H1 必须居中，否则和截图对不上",
            h1.center,
        )
    }

    @Test
    fun subtitle_and_description_are_centered() {
        val paras = flatten(parse(readme)).filterIsInstance<MdBlock.Paragraph>()
        val subtitle = paras.first { it.text.text.contains("影视聚合播放器") }
        assertTrue("副标题应居中", subtitle.center)

        val desc = paras.first { it.text.text.contains("零第三方依赖") }
        assertTrue("描述行应居中", desc.center)
    }

    @Test
    fun content_after_closing_div_is_not_centered() {
        // </div> 之后的内容必须恢复左对齐，不能一路继承居中的状态
        val h2 = flatten(parse(readme)).filterIsInstance<MdBlock.Heading>()
            .first { it.text.text == "目录" }
        assertTrue("</div> 之后应恢复左对齐", !h2.center)

        val body = flatten(parse(readme)).filterIsInstance<MdBlock.Paragraph>()
            .first { it.text.text.contains("聚合到同一个播放界面") }
        assertTrue("正文不应居中", !body.center)
    }

    // ---------------- 徽章图（图2 的核心差异）----------------

    @Test
    fun badge_images_are_images_not_text_placeholders() {
        val all = flatten(parse(readme))
        val rows = all.filterIsInstance<MdBlock.ImageRow>()
        assertTrue("徽章应解析成图片行，实际没有 ImageRow", rows.isNotEmpty())

        val imgs = rows.flatMap { it.images }
        assertEquals("三个徽章都要显示", 3, imgs.size)
        assertTrue(
            "徽章地址要正确：" + imgs.map { it.url },
            imgs.all { it.url.contains("img.shields.io") },
        )
    }

    @Test
    fun no_image_placeholder_text_remains() {
        // [图片：Platform] 这种文字占位就是图2 的坏结果
        val text = flatten(parse(readme)).filterIsInstance<MdBlock.Paragraph>()
            .joinToString(" ") { it.text.text }
        assertTrue("不应再有 [图片：xxx] 占位：$text", !text.contains("［图片"))
    }

    @Test
    fun badge_link_is_captured() {
        val imgs = flatten(parse(readme)).filterIsInstance<MdBlock.ImageRow>()
            .flatMap { it.images }
        // [![Platform](svg)](#) 的外层链接是 #，[![License](svg)](LICENSE) 是 LICENSE
        assertTrue("徽章外层链接要保留", imgs.any { it.linkUrl == "#" })
        assertTrue(imgs.any { it.linkUrl != null && it.linkUrl!!.contains("LICENSE") })
    }

    @Test
    fun badge_row_is_centered() {
        val row = flatten(parse(readme)).filterIsInstance<MdBlock.ImageRow>().first()
        assertTrue("徽章行应居中排布", row.center)
    }

    // ---------------- 目录跳转 ----------------

    @Test
    fun toc_links_carry_anchor_targets() {
        val lists = flatten(parse(readme)).filterIsInstance<MdBlock.BulletList>()
        val toc = lists.first()
        val targets = toc.items.flatten()
            .filterIsInstance<MdBlock.Paragraph>()
            .flatMap { p ->
                p.text.getStringAnnotations(MarkdownParser.LINK_TAG, 0, p.text.length)
                    .map { it.item }
            }
        assertTrue("目录项必须带可点击目标，实际 $targets", targets.isNotEmpty())
        assertTrue("锚点要保留 # 前缀：$targets", targets.all { it.startsWith("#") })
        assertTrue("应包含 #简介：$targets", targets.contains("#简介"))
    }

    @Test
    fun heading_anchor_matches_toc_target() {
        val headings = flatten(parse(readme)).filterIsInstance<MdBlock.Heading>()
        val jianjie = headings.first { it.text.text == "简介" }
        assertEquals("简介", jianjie.anchor)

        val targets = flatten(parse(readme)).filterIsInstance<MdBlock.BulletList>().first()
            .items.flatten().filterIsInstance<MdBlock.Paragraph>()
            .flatMap { p ->
                p.text.getStringAnnotations(MarkdownParser.LINK_TAG, 0, p.text.length).map { it.item }
            }
        // 跳转就是用 # 后面那段去匹配标题锚点，两边必须同一套规则
        assertTrue(
            "目录目标 #${jianjie.anchor} 应在目录链接里，实际 $targets",
            targets.contains("#${jianjie.anchor}"),
        )
    }

    @Test
    fun anchor_slug_is_case_insensitive_like_github() {
        assertEquals("raymaxplayer", MarkdownParser.slugify("RayMaxPlayer"))
        assertEquals("quick-start", MarkdownParser.slugify("Quick Start"))
        assertEquals("api接口", MarkdownParser.slugify("API接口"))
    }

    // ---------------- 其他结构没被改坏 ----------------

    @Test
    fun code_and_tables_still_work_after_refactor() {
        val md = """
            ## 安装

            ```bash
            gradle :app:assembleDebug
            ```

            | 项 | 值 |
            | --- | --- |
            | JDK | 17 |

            ---

            正文
        """.trimIndent()
        val all = flatten(parse(md))
        assertTrue("代码块保留", all.filterIsInstance<MdBlock.Code>().any { it.code.contains("assembleDebug") })
        assertTrue("表格保留", all.filterIsInstance<MdBlock.Table>().isNotEmpty())
        assertTrue("分隔线保留", all.any { it is MdBlock.Rule })
        assertTrue("正文保留", all.filterIsInstance<MdBlock.Paragraph>().any { it.text.text.contains("正文") })
    }

    @Test
    fun bold_inline_still_renders() {
        val all = flatten(parse(readme))
        val bullet = all.filterIsInstance<MdBlock.BulletList>()
            .flatMap { it.items.flatten() }
            .filterIsInstance<MdBlock.Paragraph>()
            .firstOrNull { it.text.text.contains("聚合搜索") }
        assertNotNull("列表项要能解析", bullet)
        assertTrue("列表项内的粗体应保留样式", bullet!!.text.spanStyles.isNotEmpty())
    }
}
