package com.gitmanager.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.data.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「发布」页签：把本地代码发布成 GitHub Release，并上传附件（apk 等）。
 *
 * ## 为什么放在本地仓库里
 * 发布这件事的输入全在本地：当前分支、要打的标签、要上传的构建产物。
 * 让用户先上传到 GitHub 再去网页上发版，等于把本地文件经手机浏览器中转一遍。
 *
 * ## 表单状态放在 Compose 而不是 ViewModel
 * 这些字段只在"发布"这一个动作里有意义，发布完就该清空；
 * 放进 ViewModel 反而要额外写清空逻辑，还可能被配置变更复活出一份过期草稿。
 * 只有"正在发布"和"进度"放 ViewModel —— 它们必须在旋转屏幕后存活。
 */
@Composable
fun ReleaseTab(
    slug: Pair<String, String>?,
    busy: Boolean,
    progress: String?,
    /** 本地已有的标签名：用来提前拦住重名（GitHub 会 422）*/
    existingTags: List<String> = emptyList(),
    onPublish: (
        tagName: String,
        title: String?,
        body: String?,
        draft: Boolean,
        prerelease: Boolean,
        files: List<Pair<File, String>>,
    ) -> Unit,
) {
    val context = LocalContext.current
    var tag by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf(false) }
    var prerelease by rememberSaveable { mutableStateOf(false) }
    // 附件持有"本地文件 + 上传名"两样：文件不能改名（那是用户在别处的构建产物），
    // 但上传到 GitHub 后显示的名字常常需要改（app-debug.apk → 我的应用-1.0.0.apk）。
    // 所以只改上传名，本地文件一个字节都不动。
    val attachments = remember { mutableStateListOf<Pair<File, String>>() }
    // 正在改名的附件下标； 表示没在改名
    var renamingIndex by remember { mutableStateOf<Int?>(null) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        // Uri 只能在进程内有效读取；OkHttp 上传需要能反复读的 File。
        // 复制到缓存目录是最稳的做法（也避免了发布时用户撤销授权）
        val dir = File(context.cacheDir, "release-assets").apply { mkdirs() }
        uris.forEach { uri ->
            runCatching {
                val name = context.displayName(uri)
                val target = File(dir, name)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                } ?: return@runCatching
                // 同名文件重复选择时给个后缀，否则 GitHub 会因重名拒绝上传
                var uploadName = name
                var n = 1
                while (attachments.any { it.second == uploadName }) {
                    val dot = name.lastIndexOf('.')
                    uploadName = if (dot > 0) {
                        name.substring(0, dot) + "-${n}" + name.substring(dot)
                    } else {
                        "$name-$n"
                    }
                    n++
                }
                attachments.add(target to uploadName)
            }.onFailure {
                AppLog.w("Release", "附件读取失败：$uri", it)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (slug == null) {
            Text(
                "这个仓库还没有绑定 GitHub 远端，无法发布",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "发布需要知道往哪个仓库发。请到「远程」页绑定一个 GitHub 地址" +
                    "（形如 https://github.com/用户名/仓库名），再回来发布。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
                Text(
                    "发布到 ${slug.first}/${slug.second}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "发布会把一个标签（如 v1.0.0）连同说明和附件挂到 GitHub 上，" +
                        "别人就能在 Release 页面下载到你的安装包。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(12.dp))
                // 标签重复是发布最常见的失败原因：GitHub 直接 422，
                // 而用户其实只想"给已有的标签补个 release"。在这里实时提示，
                // 比让他点了发布再看报错要好得多。
                val tagDuplicated = tag.isNotBlank() && existingTags.any { it == tag.trim() }
                OutlinedTextField(
                    value = tag,
                    onValueChange = { tag = it },
                    label = { Text("版本标签") },
                    placeholder = { Text("v1.0.0") },
                    singleLine = true,
                    enabled = !busy,
                    isError = tagDuplicated,
                    supportingText = if (tagDuplicated) {
                        { Text("已有同名标签，请换一个版本号，或到「标签」页先删掉它") }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题（可选）") },
                    placeholder = { Text("1.0.0 正式版") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("更新说明（可选）") },
                    placeholder = { Text("修了什么问题、加了什么功能") },
                    enabled = !busy,
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = draft, onCheckedChange = { draft = it }, enabled = !busy)
                    Text("存为草稿", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(12.dp))
                    Checkbox(
                        checked = prerelease,
                        onCheckedChange = { prerelease = it },
                        enabled = !busy,
                    )
                    Text("预发布", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "草稿只有你自己能看到；预发布会被包管理器默认忽略，适合 beta 版本。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "附件 ${attachments.size}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) { Text("添加文件", style = MaterialTheme.typography.labelMedium) }
                }
                if (attachments.isEmpty()) {
                    Text(
                        "还没有附件。构建好的 apk 可以在这里加进来，别人就能直接下载安装。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                } else {
                    attachments.forEachIndexed { i, entry ->
                        val (f, uploadName) = entry
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    uploadName,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    // 上传名和本地名不同时把原名也露出来，
                                    // 否则用户会以为本地文件被改了
                                    if (uploadName != f.name) "${f.name} · ${humanSize(f.length())}"
                                    else humanSize(f.length()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(
                                onClick = { renamingIndex = i },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) { Text("改名", style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { attachments.removeAt(i) },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    "移除",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        onPublish(
                            tag,
                            title.ifBlank { null },
                            // 同上：把用户输入的软换行变成硬换行再提交
                            ReleaseBodyText.forSubmit(body),
                            draft,
                            prerelease,
                            attachments.toList(),
                        )
                    },
                    // 标签是 release 的锚点，没有它 GitHub 直接 422，所以前置拦掉
                    enabled = !busy && tag.isNotBlank() && !tagDuplicated,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (busy) "发布中…" else "发布")
                }
                progress?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "注意：标签本身也要能推到远端。发布后如果仓库页没显示，" +
                        "到「标签」页点一次「推到远端」。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                )
        }
    }

    // 改名弹窗：只改上传名，本地文件不动
    renamingIndex?.let { idx ->
        val entry = attachments.getOrNull(idx)
        if (entry == null) {
            renamingIndex = null
        } else {
            var text by remember(idx) { mutableStateOf(entry.second) }
            AlertDialog(
                onDismissRequest = { renamingIndex = null },
                title = { Text("重命名附件") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = { Text("上传后的文件名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "只改上传到 GitHub 时用的名字，本地文件「${entry.first.name}」不会被修改。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val v = text.trim()
                            // 空名字 / 与其他附件重名都会让上传失败，就地拦住
                            val duplicated = attachments.withIndex()
                                .any { (i, e) -> i != idx && e.second == v }
                            if (v.isNotEmpty() && !duplicated) {
                                attachments[idx] = entry.first to v
                                renamingIndex = null
                            }
                        },
                        enabled = text.isNotBlank() &&
                            attachments.withIndex().none { (i, e) -> i != idx && e.second == text.trim() },
                    ) { Text("保存") }
                },
                dismissButton = {
                    TextButton(onClick = { renamingIndex = null }) { Text("取消") }
                },
            )
        }
    }
}

/** 从 SAF 的 Uri 里取一个可读的文件名；取不到就退化成时间戳 */
internal fun android.content.Context.displayName(uri: android.net.Uri): String {
    val fallback = "file-${System.currentTimeMillis()}"
    return runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
}

/** 人类可读的文件大小；附件动辄几十 MB，显示字节数没有意义 */
internal fun humanSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
