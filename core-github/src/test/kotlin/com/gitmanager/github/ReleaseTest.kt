package com.gitmanager.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Release / 资产的解析与展示逻辑。这些逻辑直接影响"能不能下载到正确的包"。*/
class ReleaseTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parses_assets_with_download_url() {
        val raw = """
        [{"id":1,"tag_name":"v1.2.0","name":"正式版","draft":false,
          "published_at":"2024-03-15T11:47:00Z",
          "assets":[
            {"id":11,"name":"app-release.apk","size":1835008,
             "download_count":42,
             "browser_download_url":"https://github.com/o/r/releases/download/v1.2.0/app-release.apk",
             "content_type":"application/vnd.android.package-archive"}
          ]}]
        """.trimIndent()
        val list = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(Release.serializer()), raw
        )
        assertEquals(1, list.size)
        assertEquals("v1.2.0", list[0].tagName)
        assertEquals("正式版", list[0].displayName)
        assertEquals(1, list[0].assets.size)
        assertEquals(AssetKind.Apk, list[0].assets[0].kind)
        assertTrue(list[0].assets[0].downloadUrl!!.endsWith("app-release.apk"))
    }

    @Test
    fun display_name_falls_back_to_tag_when_name_missing() {
        val r = Release(id = 1, tagName = "v2.0.0", name = null)
        assertEquals("v2.0.0", r.displayName)
        assertEquals("v2.0.0", Release(id = 1, tagName = "v2.0.0", name = "  ").displayName)
    }

    @Test
    fun detects_asset_kinds_by_extension() {
        fun kindOf(name: String) = ReleaseAsset(id = 1, name = name).kind
        assertEquals(AssetKind.Apk, kindOf("app.apk"))
        assertEquals(AssetKind.Apk, kindOf("APP.APK"))
        assertEquals(AssetKind.Zip, kindOf("bundle.zip"))
        assertEquals(AssetKind.TarGz, kindOf("src.tar.gz"))
        assertEquals(AssetKind.TarGz, kindOf("src.tgz"))
        assertEquals(AssetKind.Aab, kindOf("release.aab"))
        assertEquals(AssetKind.Windows, kindOf("setup.exe"))
        assertEquals(AssetKind.Mac, kindOf("app.dmg"))
        assertEquals(AssetKind.Linux, kindOf("tool.deb"))
        assertEquals(AssetKind.Jar, kindOf("lib.jar"))
        assertEquals(AssetKind.Other, kindOf("unknown.bin"))
    }

    @Test
    fun size_text_is_human_readable() {
        fun sizeOf(bytes: Long) = ReleaseAsset(id = 1, name = "a", size = bytes).sizeText
        assertEquals("—", sizeOf(0))
        assertEquals("512 B", sizeOf(512))
        assertEquals("1 KB", sizeOf(1024))
        assertEquals("1.0 MB", sizeOf(1024L * 1024))
        assertEquals("1.5 MB", sizeOf((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.0 GB", sizeOf(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun source_archive_urls_point_to_branch_refs() {
        val list = SourceArchive.forRepo("octocat/Hello-World", "refs/heads/main")
        assertEquals(2, list.size)
        assertTrue(list[0].url.endsWith("refs/heads/main.zip"))
        assertTrue(list[1].url.endsWith("refs/heads/main.tar.gz"))
        assertTrue(list[0].url.startsWith("https://github.com/octocat/Hello-World/archive/"))
    }

    @Test
    fun primary_zip_asset_prefers_installable() {
        val r = Release(
            id = 1, tagName = "v1",
            assets = listOf(
                ReleaseAsset(id = 1, name = "notes.txt"),
                ReleaseAsset(id = 2, name = "app.apk"),
            ),
        )
        assertEquals("app.apk", r.primaryZipAsset?.name)
    }

    @Test
    fun draft_and_prerelease_flags_parse() {
        val raw = """[{"id":1,"tag_name":"v1","draft":true,"prerelease":false},
                      {"id":2,"tag_name":"v2","draft":false,"prerelease":true}]"""
        val list = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(Release.serializer()), raw
        )
        assertTrue(list[0].draft)
        assertTrue(list[1].prerelease)
    }

    @Test
    fun missing_assets_yields_empty_list_not_crash() {
        val raw = """[{"id":1,"tag_name":"v1"}]"""
        val list = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(Release.serializer()), raw
        )
        assertTrue(list[0].assets.isEmpty())
        assertNull(list[0].primaryZipAsset)
    }
}
