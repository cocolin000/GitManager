package com.gitmanager.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release 模型：解析真实响应 + 摘要截断。
 *
 * 用 GitHub 真实返回的 release JSON（节选自 HMA-OSS 的 oss-177），
 * 因为字段名和嵌套结构才是容易出错的地方（body / author / assets）。
 */
class ReleaseModelTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** 真实的 release 响应（字段与 GitHub 一致，内容做了精简）。*/
    private val raw = """
        {
          "id": 1234567,
          "tag_name": "oss-177",
          "name": "oss-177",
          "body": "Publish oss-177 release (#183) with Crowdin updates (#188)\n\nChangelog:\n\n- Fix Android 17 QPR3 Beta 4 support\n- Check and fix issues in whole project\n",
          "draft": false,
          "prerelease": false,
          "created_at": "2024-11-19T06:00:00Z",
          "published_at": "2024-11-19T08:30:00Z",
          "author": {
            "login": "github-actions[bot]",
            "avatar_url": "https://avatars.githubusercontent.com/u/41898282?v=4"
          },
          "assets": [
            {
              "id": 9001,
              "name": "HMA-OSS-ZYGISK oss-177-debug.zip",
              "size": 10485760,
              "download_count": 42,
              "browser_download_url": "https://github.com/HMA-OSS/HMA-OSS/releases/download/oss-177/a.zip",
              "content_type": "application/zip"
            }
          ]
        }
    """.trimIndent()

    private fun parse(text: String = raw): Release = json.decodeFromString(Release.serializer(), text)

    @Test
    fun parses_real_release_response() {
        val r = parse()
        assertEquals("oss-177", r.tagName)
        assertEquals("oss-177", r.displayName)
        assertEquals("github-actions[bot]", r.author?.login)
        assertEquals("2024-11-19T08:30:00Z", r.publishedAt)
        assertEquals(1, r.assets.size)
        assertEquals("HMA-OSS-ZYGISK oss-177-debug.zip", r.assets[0].name)
        assertEquals("10.0 MB", r.assets[0].sizeText)
    }

    @Test
    fun body_is_present_for_detail_page() {
        // 发布详情页的主体就是 body，缺了这页就没内容
        val body = parse().body.orEmpty()
        assertTrue("body 必须解析出来", body.contains("Changelog"))
        assertTrue(body.contains("Fix Android 17 QPR3 Beta 4 support"))
    }

    @Test
    fun missing_body_does_not_crash() {
        val noBody = """{"id": 1, "tag_name": "v1.0"}"""
        val r = parse(noBody)
        assertNull(r.body)
        assertEquals("", r.bodyPreview())
        // 没 name 时 displayName 退化为 tag，不能显示空串
        assertEquals("v1.0", r.displayName)
    }

    @Test
    fun body_preview_truncates_long_text() {
        val long = "x".repeat(1000)
        val json = """{"id": 1, "tag_name": "v1", "body": "$long"}"""
        val preview = parse(json).bodyPreview(maxChars = 100)
        assertTrue("摘要不能超过上限", preview.length <= 100)
    }

    @Test
    fun body_preview_keeps_short_text_intact() {
        val short = "只有一行说明"
        val json = """{"id": 1, "tag_name": "v1", "body": "$short"}"""
        assertEquals(short, parse(json).bodyPreview())
    }

    @Test
    fun body_preview_breaks_at_newline() {
        // 在换行处断开，避免把一句完整的话切成两半
        val body = "第一段内容比较长一些\n第二段内容"
        val json = """{"id": 1, "tag_name": "v1", "body": "${body.replace("\n", "\\n")}"}"""
        val preview = parse(json).bodyPreview(maxChars = 20)
        assertTrue("不应包含被截断的后半段", !preview.contains("第二段") || preview.endsWith("第二段内容"))
    }

    @Test
    fun prerelease_and_draft_are_distinguished() {
        val pre = parse("""{"id": 1, "tag_name": "v2.0-beta", "prerelease": true}""")
        assertTrue(pre.prerelease)

        val draft = parse("""{"id": 2, "tag_name": "v3.0", "draft": true}""")
        assertTrue(draft.draft)
    }

    @Test
    fun asset_kind_label_is_consistent() {
        // 列表页和详情页共用这一份标签，不能各写一套
        assertEquals("APK", AssetKind.Apk.label())
        assertEquals("ZIP", AssetKind.Zip.label())
        assertEquals("FILE", AssetKind.Other.label())
    }
    @Test
    fun totalDownloads_sums_every_asset() {
        // 真实响应里那个附件是 42 次
        assertEquals(42, parse().totalDownloads)

        // 多个附件求和
        val multi = Release(
            id = 1,
            assets = listOf(
                ReleaseAsset(id = 1, name = "app-release.apk", downloadCount = 10),
                ReleaseAsset(id = 2, name = "source.zip", downloadCount = 5),
                ReleaseAsset(id = 3, name = "checksums.txt", downloadCount = 0),
            ),
        )
        assertEquals(15, multi.totalDownloads)
    }

    @Test
    fun totalDownloads_is_zero_when_there_are_no_assets() {
        assertEquals(0, Release(id = 1).totalDownloads)
    }

    @Test
    fun totalDownloads_recomputes_after_copy() {
        // lazy 是每个实例自己的：copy 之后必须按新的 assets 重算，
        // 不然改完附件列表还能读到旧数字
        val a = Release(id = 1, assets = listOf(ReleaseAsset(id = 1, name = "a.apk", downloadCount = 1)))
        val b = a.copy(assets = listOf(ReleaseAsset(id = 1, name = "a.apk", downloadCount = 999)))
        assertEquals(1, a.totalDownloads)
        assertEquals(999, b.totalDownloads)
    }
}
