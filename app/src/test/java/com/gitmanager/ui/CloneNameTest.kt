package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * clone 目录名推导。
 *
 * 这块出错的表现很隐蔽：不是崩溃，而是
 * 「克隆到了 /Download/GitManager/repo 这种一堆同名目录」或者
 * 「两个不同仓库互相覆盖」。所以要逐个形态钉住。
 */
class CloneNameTest {

    @Test
    fun `从 https 地址取末段`() {
        assertEquals("Hello-World", resolveCloneName("https://github.com/octocat/Hello-World"))
    }

    @Test
    fun `去掉 git 后缀`() {
        assertEquals("Hello-World", resolveCloneName("https://github.com/octocat/Hello-World.git"))
    }

    @Test
    fun `从 owner repo 简写取仓库名`() {
        assertEquals("demo", resolveCloneName("someone/demo"))
    }

    @Test
    fun `从 ssh 地址取仓库名`() {
        assertEquals("demo", resolveCloneName("git@github.com:someone/demo.git"))
    }

    @Test
    fun `file 地址也能取名字`() {
        assertEquals("repo", resolveCloneName("file:///srv/git/repo.git"))
    }

    @Test
    fun `用户指定的名字优先于推导`() {
        assertEquals("my-local", resolveCloneName("https://github.com/a/b", "my-local"))
    }

    @Test
    fun `用户指定的名字两端空白被去掉`() {
        assertEquals("my-local", resolveCloneName("https://github.com/a/b", "  my-local  "))
    }

    @Test
    fun `用户名称是空白时回退到推导`() {
        assertEquals("b", resolveCloneName("https://github.com/a/b", "   "))
    }

    @Test
    fun `非法地址兜底成 repo 而不是空字符串`() {
        // 空名字会让 File(parent, "") 指向 parent 本身，
        // clone 到那里会和已有文件冲突
        assertEquals("repo", resolveCloneName("随便写点什么"))
        assertEquals("repo", resolveCloneName(""))
    }

    @Test
    fun `不会把 点 或 双点 当目录名`() {
        // ../ 之类的输入会导致 clone 到父目录，属于路径穿越
        assertEquals("repo", resolveCloneName("https://github.com/a/.."))
        assertEquals("repo", resolveCloneName("https://github.com/a/."))
    }

    @Test
    fun `去掉末尾斜杠后仍能推导`() {
        assertEquals("b", resolveCloneName("https://github.com/a/b/"))
    }
}
