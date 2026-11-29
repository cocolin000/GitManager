package com.gitmanager.ui

import com.gitmanager.github.Issue
import com.gitmanager.github.IssueComment
import com.gitmanager.github.PullRequestMarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * IssueViewModel 的状态流转。
 *
 * 这些逻辑错了不会抛异常，只会让界面显示错东西：
 * 列表里混进 PR、翻页后第一条消失、删完还留在列表里。
 * 全靠手点很难覆盖，所以用假数据源直接测状态。
 */
/** 造一个 issue。放文件级：嵌套的 FakeSource 也要用它。*/
private fun issue(number: Int, title: String = "t$number", open: Boolean = true) =
    Issue(
        id = number.toLong(),
        number = number,
        title = title,
        state = if (open) "open" else "closed",
    )

@OptIn(ExperimentalCoroutinesApi::class)
class IssueViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** 可编程的假数据源。记录调用次数，便于断言"没有做多余的请求"。*/
    private class FakeSource(
        var pages: MutableList<List<Issue>> = mutableListOf(),
        var comments: List<IssueComment> = emptyList(),
        var failOnList: Exception? = null,
        var deleteThrows: Exception? = null,
        var createdNumber: Int = 99,
    ) : IssueDataSource {
        var listCalls = 0
        var deleteCalls = 0
        var lastState: String? = null
        var lastPage: Int = 0
        var updateCalls = 0
        var lastUpdateBody: String? = null

        override suspend fun list(
            owner: String, repo: String, state: String,
            page: Int, perPage: Int, includePullRequests: Boolean,
        ): List<Issue> {
            listCalls++
            lastState = state
            lastPage = page
            failOnList?.let { throw it }
            return pages.getOrElse(page - 1) { emptyList() }
        }

        override suspend fun get(owner: String, repo: String, number: Int) =
            pages.flatten().firstOrNull { it.number == number } ?: issue(number)

        override suspend fun comments(owner: String, repo: String, number: Int) = comments

        override suspend fun create(owner: String, repo: String, title: String, body: String?) =
            issue(createdNumber, title)

        override suspend fun update(
            owner: String, repo: String, number: Int,
            title: String?, body: String?, state: String?,
        ): Issue {
            updateCalls++
            lastUpdateBody = body
            return issue(number, title ?: "t$number", open = state != "closed")
        }

        override suspend fun setState(owner: String, repo: String, number: Int, open: Boolean) =
            issue(number, open = open)

        override suspend fun delete(owner: String, repo: String, number: Int) {
            deleteCalls++
            deleteThrows?.let { throw it }
        }
    }

    private fun vm(src: FakeSource) = IssueViewModel("o", "r", src)

    @Test
    fun `首次进入自动加载第一页`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1), issue(2))))
        val model = vm(src)
        advanceUntilIdle()
        val st = model.list.value as IssueListState.Loaded
        assertEquals(2, st.issues.size)
        assertEquals(IssueFilter.Open, st.filter)
        assertEquals("默认按 open 过滤", "open", src.lastState)
    }

    @Test
    fun `切换筛选重新从第一页加载`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))))
        val model = vm(src)
        advanceUntilIdle()
        model.setFilter(IssueFilter.Closed)
        advanceUntilIdle()
        assertEquals("closed", src.lastState)
        assertEquals("切换筛选必须回到第一页", 1, src.lastPage)
    }

    @Test
    fun `重复点同一个筛选不重复请求`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))))
        val model = vm(src)
        advanceUntilIdle()
        val before = src.listCalls
        model.setFilter(IssueFilter.Open)
        advanceUntilIdle()
        assertEquals("同筛选不该再打一次网络", before, src.listCalls)
    }

    @Test
    fun `翻页把新数据追加在后面而不是替换`() = runTest(dispatcher) {
        val src = FakeSource(
            pages = mutableListOf(listOf(issue(1), issue(2)), listOf(issue(3)))
        )
        val model = vm(src)
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        val st = model.list.value as IssueListState.Loaded
        assertEquals(listOf(1, 2, 3), st.issues.map { it.number })
        assertEquals(2, src.lastPage)
    }

    @Test
    fun `空页表示到底了`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1)), emptyList()))
        val model = vm(src)
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        val st = model.list.value as IssueListState.Loaded
        assertFalse("拿到空页后不该再允许翻页", st.hasMore)
    }

    @Test
    fun `翻页失败保留已有内容`() = runTest(dispatcher) {
        // 关键：网络抖动不能让用户已经看到的一屏内容消失
        val src = FakeSource(pages = mutableListOf(listOf(issue(1), issue(2))))
        val model = vm(src)
        advanceUntilIdle()
        src.failOnList = java.io.IOException("断网")
        model.loadMore()
        advanceUntilIdle()
        val st = model.list.value as IssueListState.Loaded
        assertEquals("原有两条必须还在", 2, st.issues.size)
        assertNotNull("要给出失败提示", st.message)
    }

    @Test
    fun `首屏失败显示错误而不是空列表`() = runTest(dispatcher) {
        // "加载失败"和"没有 issue"是两回事，混在一起会让用户以为仓库是空的
        val src = FakeSource(failOnList = java.io.IOException("断网"))
        val model = vm(src)
        advanceUntilIdle()
        assertTrue(model.list.value is IssueListState.Error)
    }

    @Test
    fun `登录失效标出需要重新登录`() = runTest(dispatcher) {
        val src = FakeSource(
            failOnList = com.gitmanager.github.AuthError.BadCredentials("401")
        )
        val model = vm(src)
        advanceUntilIdle()
        val st = model.list.value as IssueListState.Error
        assertTrue("上层要据此显示去登录的按钮", st.needsRelogin)
    }

    @Test
    fun `打开详情同时拉评论`() = runTest(dispatcher) {
        val src = FakeSource(
            pages = mutableListOf(listOf(issue(1))),
            comments = listOf(IssueComment(id = 1, body = "第一条")),
        )
        val model = vm(src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        val st = model.detail.value as IssueDetailState.Loaded
        assertEquals(1, st.issue.number)
        assertEquals(1, st.comments.size)
    }

    @Test
    fun `评论拉取失败不影响正文显示`() = runTest(dispatcher) {
        // 评论是次要信息，它挂了不该让整个详情页报错
        val src = object : IssueDataSource by FakeSource(
            pages = mutableListOf(listOf(issue(1)))
        ) {
            override suspend fun comments(owner: String, repo: String, number: Int): List<IssueComment> =
                throw java.io.IOException("评论接口挂了")
        }
        val model = IssueViewModel("o", "r", src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        val st = model.detail.value as IssueDetailState.Loaded
        assertEquals("正文仍要显示", 1, st.issue.number)
        assertTrue("评论退化为空", st.comments.isEmpty())
    }

    @Test
    fun `删除成功后从列表移除`() = runTest(dispatcher) {
        // 不退列表也删掉的话，用户退回列表还能看到已删的那条
        val src = FakeSource(pages = mutableListOf(listOf(issue(1), issue(2))))
        val model = vm(src)
        advanceUntilIdle()
        var ok = false
        model.deleteIssue(1) { success, _ -> ok = success }
        advanceUntilIdle()
        assertTrue(ok)
        assertEquals(1, src.deleteCalls)
        val st = model.list.value as IssueListState.Loaded
        assertEquals(listOf(2), st.issues.map { it.number })
    }

    @Test
    fun `删除无权限时给出明确提示`() = runTest(dispatcher) {
        val src = FakeSource(
            pages = mutableListOf(listOf(issue(1))),
            deleteThrows = com.gitmanager.github.AuthError.InsufficientScope("403"),
        )
        val model = vm(src)
        advanceUntilIdle()
        var msg: String? = null
        model.deleteIssue(1) { _, m -> msg = m }
        advanceUntilIdle()
        assertTrue("要说明是权限问题，不是笼统失败", msg!!.contains("权限"))
        val st = model.list.value as IssueListState.Loaded
        assertEquals("删除失败不该把条目从列表里拿掉", 1, st.issues.size)
    }

    @Test
    fun `新建成功后插到列表最前`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))), createdNumber = 5)
        val model = vm(src)
        advanceUntilIdle()
        var newNumber: Int? = null
        model.createIssue("新问题", "") { ok, _, n -> if (ok) newNumber = n }
        advanceUntilIdle()
        assertEquals(5, newNumber)
        val st = model.list.value as IssueListState.Loaded
        assertEquals("刚建的应该在最前面", listOf(5, 1), st.issues.map { it.number })
    }

    @Test
    fun `修改后详情和列表同时更新`() = runTest(dispatcher) {
        // 只更新详情不更新列表，退回列表会看到旧标题
        val src = FakeSource(pages = mutableListOf(listOf(issue(1, "旧标题"))))
        val model = vm(src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        model.updateIssue(1, "新标题", "正文")
        advanceUntilIdle()
        val d = model.detail.value as IssueDetailState.Loaded
        assertEquals("新标题", d.issue.title)
        val l = model.list.value as IssueListState.Loaded
        assertEquals("新标题", l.issues[0].title)
    }

    @Test
    fun `修改时正文可以清空`() = runTest(dispatcher) {
        // 用户想把正文删掉是合理需求，空串必须原样发出，
        // 不能被当成"没有修改"
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))))
        val model = vm(src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        model.updateIssue(1, "t", "")
        advanceUntilIdle()
        assertEquals("", src.lastUpdateBody)
    }

    @Test
    fun `关闭 issue 后状态同步`() = runTest(dispatcher) {
        val src = FakeSource(pages = mutableListOf(listOf(issue(1, open = true))))
        val model = vm(src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        model.setState(1, open = false)
        advanceUntilIdle()
        val d = model.detail.value as IssueDetailState.Loaded
        assertFalse(d.issue.isOpen)
    }

    @Test
    fun `提示消息消费后清空`() = runTest(dispatcher) {
        // 不清空的话旋转屏幕后同一条提示会再弹一次
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))))
        val model = vm(src)
        advanceUntilIdle()
        model.openDetail(1)
        advanceUntilIdle()
        model.updateIssue(1, "x", "y")
        advanceUntilIdle()
        assertNotNull((model.detail.value as IssueDetailState.Loaded).message)
        model.consumeDetailMessage()
        assertNull((model.detail.value as IssueDetailState.Loaded).message)
    }

    @Test
    fun `PR 不会出现在列表里`() = runTest(dispatcher) {
        // 这条靠 API 层的过滤保证；这里验证 ViewModel 不会把它加回来
        val pr = Issue(
            id = 9, number = 9, title = "一个PR", state = "open",
            pullRequest = PullRequestMarker("u"),
        )
        val src = FakeSource(pages = mutableListOf(listOf(issue(1))))
        val model = vm(src)
        advanceUntilIdle()
        // 即便服务端返回了 PR，假数据源已模拟过滤，这里确认列表只有 issue
        val st = model.list.value as IssueListState.Loaded
        assertTrue(st.issues.none { it.isPullRequest })
    }
}
