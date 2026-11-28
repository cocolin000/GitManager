package com.gitmanager.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 提交改动弹窗的挂载位置回归测试。
 *
 * 真实 bug：在提交列表页点击某条提交没有反应，退回仓库详情页才弹出。
 *
 * 根因：`openedSha` 这个「正在查看哪条提交」的状态提升在共享的
 * [RepoDetailUi] 里，但渲染它的 `CommitDetailSheet` 只挂在
 * `RepoDetailScreen`。于是提交列表页点击只改了状态、页面上没有
 * 任何东西消费它 —— 表现为"点了没反应"；退回详情页后，详情页里
 * 挂着的那个 sheet 读到状态，才把弹窗补出来。
 *
 * 这类 bug 单元测试很难覆盖（要跑 Compose），但它的**成因是可以静态
 * 检查的**：凡是能触发 `onOpenCommit` 的页面，都必须渲染弹窗宿主。
 * 本测试就用源码扫描把这条约束钉住，防止以后新增页面时再犯。
 */
class CommitSheetMountTest {

    private fun source(name: String): String {
        // 测试运行在 module 根目录（Gradle 默认 workingDir）
        val candidates = listOf(
            File("src/main/java/com/gitmanager/ui/$name"),
            File("app/src/main/java/com/gitmanager/ui/$name"),
        )
        val f = candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("找不到源文件 $name，尝试过：$candidates")
        return f.readText()
    }

    @Test
    fun 提交列表页必须挂载弹窗宿主() {
        val src = source("CommitsScreen.kt")
        assertTrue(
            "CommitsScreen 能触发 onOpenCommit，就必须渲染 CommitDetailHost，" +
                "否则点击提交只会改状态、弹窗不出现（退回详情页才补出来）",
            src.contains("CommitDetailHost("),
        )
    }

    @Test
    fun 仓库详情页仍然挂载弹窗宿主() {
        val src = source("RepoDetailScreen.kt")
        assertTrue(
            "RepoDetailScreen 也能触发 onOpenCommit，同样必须渲染宿主",
            src.contains("CommitDetailHost("),
        )
    }

    @Test
    fun 不应有页面直接调底层Sheet() {
        // 统一走 CommitDetailHost：直接调 Sheet 会绕过"判空 + 挂载"的一致性，
        // 正是这个 bug 的温床（每个页面各自复制一遍容易漏）
        val uiDir = listOf(
            File("src/main/java/com/gitmanager/ui"),
            File("app/src/main/java/com/gitmanager/ui"),
        ).first { it.exists() }

        val offenders = uiDir.listFiles { f -> f.name.endsWith(".kt") }
            ?.filter { it.name != "CommitDetailSheet.kt" }   // 定义所在文件
            ?.filter { it.readText().contains("CommitDetailSheet(") }
            ?.map { it.name }
            .orEmpty()

        assertTrue(
            "这些页面直接调用了 CommitDetailSheet，应改用 CommitDetailHost：$offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun 弹窗不额外注册BackHandler() {
        // 规范附录 H.9：弹窗再额外注册 BackHandler 会导致状态错乱。
        // ModalBottomSheet 是独立 Dialog 窗口，自带返回处理。
        val src = source("CommitsScreen.kt")
        // 只允许页面级那一个无条件注册
        val count = Regex("""BackHandler\(""").findAll(src).count()
        assertTrue(
            "CommitsScreen 里注册了 $count 个 BackHandler，页面级只应有 1 个；" +
                "弹窗的返回由 ModalBottomSheet 自己处理",
            count == 1,
        )
    }
}
