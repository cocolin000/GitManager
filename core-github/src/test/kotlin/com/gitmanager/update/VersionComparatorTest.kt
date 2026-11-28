package com.gitmanager.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本号比较。
 *
 * 每个用例都对应一种会让"检查更新"静默失效的真实写法错误，
 * 不是构造出来的边界：
 *   - 字符串比较：0.9.0 被当成比 0.13.0 新，之后所有版本都提示不了
 *   - 忽略段数：1.10 和 1.9 比较时错位
 *   - 忽略 v 前缀：GitHub tag 习惯带 v，直接比就永远"不相等"
 */
class VersionComparatorTest {

    @Test
    fun `数字段按数值比较而不是字典序`() {
        // 这条如果错了，0.9.0 之后的版本永远不会被提示
        assertTrue(VersionComparator.isNewer("0.13.0", "0.9.0"))
        assertFalse(VersionComparator.isNewer("0.9.0", "0.13.0"))
        assertTrue(VersionComparator.isNewer("1.10.0", "1.9.0"))
        assertTrue(VersionComparator.isNewer("10.0.0", "9.9.9"))
    }

    @Test
    fun `忽略 v 前缀`() {
        assertTrue(VersionComparator.isNewer("v0.14.0", "0.13.0"))
        assertTrue(VersionComparator.isNewer("0.14.0", "v0.13.0"))
        // 同版本带不带 v 都算相等，否则每次都会误报有更新
        assertEquals(0, VersionComparator.compare("v0.13.0", "0.13.0"))
        assertFalse(VersionComparator.isNewer("v0.13.0", "0.13.0"))
    }

    @Test
    fun `段数不同时缺的补零`() {
        assertEquals(0, VersionComparator.compare("1.2", "1.2.0"))
        assertTrue(VersionComparator.isNewer("1.2.1", "1.2"))
        assertTrue(VersionComparator.isNewer("2", "1.9.9"))
        assertFalse(VersionComparator.isNewer("1.2", "1.2.0"))
    }

    @Test
    fun `正式版比同号预发布版新`() {
        // 否则用户升到 1.0.0-beta 之后就再也收不到 1.0.0 正式版
        assertTrue(VersionComparator.isNewer("1.0.0", "1.0.0-beta.1"))
        assertFalse(VersionComparator.isNewer("1.0.0-beta.1", "1.0.0"))
    }

    @Test
    fun `预发布之间按后缀排序`() {
        assertTrue(VersionComparator.isNewer("1.0.0-beta.2", "1.0.0-beta.1"))
        assertFalse(VersionComparator.isNewer("1.0.0-alpha", "1.0.0-beta"))
    }

    @Test
    fun `脏 tag 不抛异常`() {
        // 作者手打的 tag 什么都可能有，检查更新不能因此崩掉
        assertEquals(0, VersionComparator.compare("", ""))
        assertFalse(VersionComparator.isNewer("", "0.13.0"))
        assertTrue(VersionComparator.isNewer("1.0.0", ""))
        // "+build" 之类的构建元数据按 semver 应被忽略
        assertEquals(0, VersionComparator.compare("1.0.0+build7", "1.0.0"))
        // 段里混入非数字时取前缀数字，不炸
        assertTrue(VersionComparator.isNewer("1.2.3", "1.2.2rc1"))
    }
}
