package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gitmanager.data.TokenStore

/**
 * 新增账号页。
 *
 * 复用 LoginScreen 而不是另写一套表单：登录有设备码轮询和 PAT 校验
 * 两条完整流程（含倒计时、取消、网络自检），复制一份必然产生分叉。
 *
 * 关键点是**进入和退出的状态处理**：
 *
 * - 进入时调 tokenStore.beginAddAccount()，把「当前身份」清空。
 *   不做这一步的话，登录流程里的 saveToken() 会把新 token 写进
 *   旧账号的槽位，直接毁掉旧账号的凭据 —— 这是本页最容易踩的坑。
 *
 * - 退出（无论成功还是放弃）都要收拾干净：
 *   成功 → 新账号已是当前账号，通知上层重建会话
 *   放弃 → abortAddAccount 恢复到进入前的账号，否则当前槽位是空的，
 *          主界面会莫名变成未登录
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(
    tokenStore: TokenStore,
    onDone: (Boolean) -> Unit,
) {
    // 记住进入本页时的账号，放弃时用它恢复
    val previousLogin = remember { tokenStore.currentLogin() }

    // 进入新增模式必须放在副作用里：
    // 组合阶段直接改存储属于「组合期间产生副作用」，
    // 重组时可能执行多次，也会让首帧状态不可预测。
    LaunchedEffect(Unit) { tokenStore.beginAddAccount() }

    val vm: LoginViewModel = viewModel(
        key = "add-account",
        factory = viewModelFactory { initializer { LoginViewModel(tokenStore) } },
    )
    val state by vm.state.collectAsState()

    // 登录成功：新账号已经落位（saveToken + saveUser 都走完了）
    LaunchedEffect(state) {
        if (state is LoginState.Success) onDone(true)
    }

    // 放弃 / 返回：恢复原账号
    val abort: () -> Unit = {
        tokenStore.abortAddAccount(previousLogin)
        onDone(false)
    }
    BackHandler(enabled = true) { abort() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("添加账号") },
                navigationIcon = {
                    IconButton(onClick = abort) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "取消添加")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            LoginScreen(
                state = state,
                onStart = vm::startLogin,
                onCancel = vm::cancel,
                onPatLogin = vm::loginWithPat,
                onDiagnose = vm::diagnose,
            )
        }
    }
}
