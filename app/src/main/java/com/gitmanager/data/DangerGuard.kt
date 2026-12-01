package com.gitmanager.data

/**
 * 高危操作的验证强度。
 *
 * 只有在**已设置安全密码**时才真正生效；没设密码时三档都等于"不拦"
 * （见 [effective]），因为那时候没有东西可以用来验证。
 */
enum class DangerGuard(val key: String, val label: String, val description: String) {

    /**
     * 只有删除类的操作要验证。
     *
     * 默认档。删除是不可恢复的，误点代价最大；
     * 强制推送虽然也危险，但它至少有远端记录可以找回来。
     */
    DeleteOnly(
        key = "delete_only",
        label = "仅删除类操作",
        description = "删除仓库、发行版、附件等不可恢复的操作需要验证",
    ),

    /**
     * 所有高危操作都要验证。
     *
     * 包括强制推送、改仓库可见性这类非删除但会改变既有状态的操作。
     */
    AllDangerous(
        key = "all",
        label = "所有高危操作",
        description = "删除、强制推送、改可见性等操作都需要验证",
    ),

    /**
     * 不验证。
     *
     * 明确允许用户关掉。安全设置强迫用户"必须更安全"通常的结果是
     * 他把密码设成 1234 或者干脆不设密码 —— 不如让愿意承担风险的人
     * 明确关掉，其余人保持默认。
     */
    Never(
        key = "never",
        label = "不验证",
        description = "任何操作都不再要求输入安全密码",
    );

    /**
     * 这次操作到底要不要验证。
     *
     * @param hasPassword 是否设置过安全密码。没设过就没法验证，直接放行。
     * @param isDelete 这次操作是不是删除（不可恢复）
     */
    fun effective(hasPassword: Boolean, isDelete: Boolean): Boolean = when {
        !hasPassword -> false
        this == Never -> false
        this == AllDangerous -> true
        else -> isDelete
    }

    companion object {
        val DEFAULT = DeleteOnly

        /**
         * 进入「危险操作验证」页面前是否需要先验密码。
         *
         * 单独抽成函数而不是写死在 UI 里，因为它是个**安全判断**：
         * 写错的表现是"页面直接打开了"，而界面看起来完全正常，
         * 没有测试盯着就永远发现不了。
         *
         * 未设置密码时返回 false —— 没有可校验的东西，
         * 硬拦只会把用户锁在门外。
         */
        fun requiresPasswordToEnter(hasPassword: Boolean): Boolean = hasPassword

        /** 未知值回落到默认，不抛异常（旧版本存的值可能已不存在）。*/
        fun fromKey(key: String?): DangerGuard =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
