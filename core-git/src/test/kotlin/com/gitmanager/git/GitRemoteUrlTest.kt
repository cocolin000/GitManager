package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 地址规范化的测试。
 *
 * 这些是纯函数，能在 JVM 上穷举所有输入形态 ——
 * 比"跑到手机上试一下"可靠得多。
 */
class GitRemoteUrlTest {

    @Test
    fun `owner repo 简写补全成 github 地址`() {
        assertEquals(
            "https://github.com/octocat/Hello-World",
            GitRemote.normalizeUrl("octocat/Hello-World"),
        )
    }

    @Test
    fun `https 地址原样保留`() {
        assertEquals(
            "https://github.com/a/b",
            GitRemote.normalizeUrl("https://github.com/a/b"),
        )
    }

    @Test
    fun `去掉末尾多余的斜杠`() {
        assertEquals(
            "https://github.com/a/b",
            GitRemote.normalizeUrl("https://github.com/a/b/"),
        )
    }

    @Test
    fun `scp 风格 SSH 转成 HTTPS`() {
        assertEquals(
            "https://github.com/octocat/Hello-World",
            GitRemote.normalizeUrl("git@github.com:octocat/Hello-World.git"),
        )
    }

    @Test
    fun `ssh 协议形式也转成 HTTPS`() {
        // 不带 .git 后缀
        assertEquals(
            "https://github.com/a/b",
            GitRemote.normalizeUrl("git@github.com:a/b"),
        )
    }

    @Test
    fun `自建服务器的 SSH 地址不瞎转`() {
        // 无法推断出对应的 HTTPS 地址，转了只会弄坏它
        assertNull(GitRemote.normalizeUrl("git@my-server.internal:team/repo.git"))
    }

    @Test
    fun `file 协议被接受`() {
        // 无网络时用本地镜像/测试的唯一办法
        assertEquals("file:///srv/git/repo.git", GitRemote.normalizeUrl("file:///srv/git/repo.git"))
    }

    @Test
    fun `单斜杠的 file URI 也被接受`() {
        // File.toURI() 产生的是 file:/path 而不是 file:///path，
        // 严格按 :// 匹配会把它判成非法
        assertEquals("file:/srv/git/repo.git", GitRemote.normalizeUrl("file:/srv/git/repo.git"))
    }

    @Test
    fun `空输入返回 null`() {
        assertNull(GitRemote.normalizeUrl(""))
        assertNull(GitRemote.normalizeUrl("   "))
    }

    @Test
    fun `无法识别的输入返回 null`() {
        assertNull(GitRemote.normalizeUrl("随便写点什么"))
        assertNull(GitRemote.normalizeUrl("just-a-word"))
        // 只有一段路径，不是 owner/repo
        assertNull(GitRemote.normalizeUrl("/absolute/path"))
    }

    @Test
    fun `两端空白被忽略`() {
        assertEquals(
            "https://github.com/a/b",
            GitRemote.normalizeUrl("  https://github.com/a/b  "),
        )
    }

    @Test
    fun `标签和分支名里的点横线不影响简写识别`() {
        assertEquals(
            "https://github.com/my-org/my.repo_name",
            GitRemote.normalizeUrl("my-org/my.repo_name"),
        )
    }
}

/**
 * 从远端地址推断 owner/repo。
 *
 * 发布 release 要靠它决定往哪个仓库发，推错仓库是不可挽回的错误，
 * 所以各种地址形态都要覆盖到。
 */
class GithubSlugTest {

    @Test
    fun `https 地址能取出 owner 和 repo`() {
        assertEquals(
            "octocat" to "Hello-World",
            GitRemote.githubSlug("https://github.com/octocat/Hello-World"),
        )
    }

    @Test
    fun `带 git 后缀的地址被去掉后缀`() {
        assertEquals(
            "octocat" to "Hello-World",
            GitRemote.githubSlug("https://github.com/octocat/Hello-World.git"),
        )
    }

    @Test
    fun `scp 风格的 ssh 地址也能解析`() {
        assertEquals(
            "octocat" to "Hello-World",
            GitRemote.githubSlug("git@github.com:octocat/Hello-World.git"),
        )
    }

    @Test
    fun `结尾多余的斜杠不影响`() {
        assertEquals(
            "a" to "b",
            GitRemote.githubSlug("https://github.com/a/b/"),
        )
    }

    @Test
    fun `查名字大小写不敏感`() {
        assertEquals(
            "a" to "b",
            GitRemote.githubSlug("https://GitHub.com/a/b"),
        )
    }

    @Test
    fun `非 github 的地址返回 null 而不是猜`() {
        // 猜错会用错仓库，比返回 null 危险得多
        assertNull(GitRemote.githubSlug("https://gitlab.com/a/b"))
        assertNull(GitRemote.githubSlug("https://gitee.com/a/b"))
        assertNull(GitRemote.githubSlug("http://192.168.1.10:3000/a/b"))
    }

    @Test
    fun `路径不足两段返回 null`() {
        assertNull(GitRemote.githubSlug("https://github.com/onlyowner"))
        assertNull(GitRemote.githubSlug("https://github.com"))
    }

    @Test
    fun `空值与空白返回 null`() {
        assertNull(GitRemote.githubSlug(null))
        assertNull(GitRemote.githubSlug(""))
        assertNull(GitRemote.githubSlug("   "))
    }
}
