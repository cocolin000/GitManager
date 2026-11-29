package com.gitmanager.ui

import com.gitmanager.github.Release
import com.gitmanager.github.ReleaseAsset

/**
 * 编辑发行版时的本地草稿。
 *
 * ## 为什么要有草稿层
 * 编辑对话框里对附件的增 / 删 / 改名**不立即生效**，全部记在这里，
 * 只有用户点「保存」才一起提交。这样：
 *  - 用户改错了可以直接取消，服务端一点没动
 *  - 不会出现"我先删了一个附件，然后放弃编辑"却已经把附件删掉的情况
 *
 * ## 为什么单独一个文件
 * 这些是纯函数（草稿 → 操作列表），不依赖 Android、不依赖网络，
 * 可以直接单测。混进 ViewModel 就必须模拟网络才能验证"取消后到底做了什么"。
 */
data class ReleaseEditDraft(
    /** 原始发行版，用来对比出"改了什么" */
    val original: Release,
    val title: String = original.name.orEmpty(),
    val body: String = original.body.orEmpty(),
    val draft: Boolean = original.draft,
    val prerelease: Boolean = original.prerelease,
    /** 现有附件（保留原记录）。被标记删除的从这里去掉 */
    val assets: List<DraftAsset> = original.assets.map { DraftAsset.Existing(it) },
) {

    /** 是否什么都没改。用来决定"保存"按钮是否可以点。*/
    val isDirty: Boolean
        get() {
            if (title != original.name.orEmpty()) return true
            if (body != original.body.orEmpty()) return true
            if (draft != original.draft) return true
            if (prerelease != original.prerelease) return true
            // 附件有任何增删改都算改过
            val existing = assets.filterIsInstance<DraftAsset.Existing>()
            if (existing.size != original.assets.size) return true
            if (existing.any { it.deleted }) return true
            if (existing.any { it.renamedTo != null && it.renamedTo != it.asset.name }) return true
            if (assets.any { it is DraftAsset.New }) return true
            return false
        }

    /** 本次要删除的已有附件（点了删除的）。*/
    val toDelete: List<DraftAsset.Existing>
        get() = assets.filterIsInstance<DraftAsset.Existing>().filter { it.deleted }

    /** 本次要改名的附件。[Pair] 是 (assetId, 新名字)。*/
    val toRename: List<Pair<Long, String>>
        get() = assets.filterIsInstance<DraftAsset.Existing>()
            .filter { !it.deleted }
            .mapNotNull { a ->
                val newName = a.renamedTo ?: return@mapNotNull null
                if (newName == a.asset.name) null else a.asset.id to newName
            }

    /** 本次要新增的附件。*/
    val toUpload: List<DraftAsset.New>
        get() = assets.filterIsInstance<DraftAsset.New>()

    // ---------------------------------------------------------- 修改动作

    fun withTitle(v: String) = copy(title = v)
    fun withBody(v: String) = copy(body = v)
    fun withDraft(v: Boolean) = copy(draft = v)
    fun withPrerelease(v: Boolean) = copy(prerelease = v)

    /** 标记删除一个已有附件。只是标记，真正删除要等保存。*/
    fun markDeleted(assetId: Long) = copy(
        assets = assets.map {
            if (it is DraftAsset.Existing && it.asset.id == assetId) it.copy(deleted = true) else it
        }
    )

    /** 撤销删除标记。*/
    fun undoDelete(assetId: Long) = copy(
        assets = assets.map {
            if (it is DraftAsset.Existing && it.asset.id == assetId) it.copy(deleted = false) else it
        }
    )

    /**
     * 改一个已有附件的新名字。同样只是记下来。
     *
     * 传空串等价于撤销改名（回到原名）。
     */
    fun rename(assetId: Long, newName: String) = copy(
        assets = assets.map {
            if (it is DraftAsset.Existing && it.asset.id == assetId) {
                it.copy(renamedTo = newName.takeIf { n -> n.isNotBlank() })
            } else it
        }
    )

    /** 加一个待上传的文件。*/
    fun addFile(file: java.io.File, name: String) =
        copy(assets = assets + DraftAsset.New(file, name))

    /** 移除一个还没上传的待传项。*/
    fun removePending(index: Int) = copy(
        assets = assets.filterIndexed { i, a ->
            !(a is DraftAsset.New && pendingIndexOf(i) == index)
        }
    )

    /**
     * 把"整体列表里的下标"换算成"待上传项里的下标"。
     *
     * 因为已有附件和待上传项混在同一个列表里，直接按整体下标删会删错。
     */
    private fun pendingIndexOf(overallIndex: Int): Int {
        var p = -1
        assets.forEachIndexed { i, a ->
            if (a is DraftAsset.New) p++
            if (i == overallIndex) return p
        }
        return -1
    }

    /** 附件名是否与其它附件重名（GitHub 会 422）。*/
    fun nameConflict(name: String, exceptAssetId: Long?): Boolean {
        val target = name.trim()
        return assets.filterIsInstance<DraftAsset.Existing>()
            .filter { !it.deleted && it.asset.id != exceptAssetId }
            .any { (it.renamedTo ?: it.asset.name) == target } ||
            assets.filterIsInstance<DraftAsset.New>()
                .any { it.name == target }
    }
}

/** 草稿里的一项附件：已有 或 待上传。*/
sealed interface DraftAsset {
    /** 服务端已存在的附件。*/
    data class Existing(
        val asset: ReleaseAsset,
        /** 点了删除。保存时才真删。*/
        val deleted: Boolean = false,
        /** 改的新名字； 表示不改。*/
        val renamedTo: String? = null,
    ) : DraftAsset {
        /** 界面上显示的名字：改过就显示新名，否则原名。*/
        val displayName: String get() = renamedTo ?: asset.name
    }

    /** 本地选好、还没上传的文件。*/
    data class New(
        val file: java.io.File,
        val name: String,
    ) : DraftAsset
}
