package com.gitmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 「关于」分组里的两份说明：开源许可、免责声明。
 *
 * 为什么用对话框而不是二级页：这两份东西是**查一下就走**的内容，
 * 不会反复修改、也没有可操作项。为它们各建一个二级页（还要在
 * MinePage 里加两个分支）不值当。
 *
 * 为什么内容写死在代码里而不是读资源文件：这些是**许可合规**文字，
 * 改动必须跟着依赖一起改 —— 写在一个和 build.gradle 相邻的常量里，
 * 升级依赖的人更容易看到。放到 res/raw 里反而没人想起来去对。
 */

/** 一条组件许可。[url] 是许可全文（用通用文本地址，不是各项目的 README）。*/
data class LicenseEntry(
    val name: String,
    val license: String,
    val url: String,
)

private const val APACHE_2 = "https://www.apache.org/licenses/LICENSE-2.0"
private const val BSD_2 = "https://opensource.org/license/bsd-2-clause"
private const val MIT = "https://opensource.org/license/mit"
private const val EDL_1 = "https://www.eclipse.org/legal/edl-v10.php"

/**
 * 第三方组件清单。
 *
 * 来源：`gradle :app:dependencies --configuration debugRuntimeClasspath`
 *（即真正打进 APK 的那些）。**升级/新增依赖时要回来补一行** ——
 * 漏了就是许可合规问题，不是小事。
 *
 * 用「项目」而不是「每个 jar 一行」：AndroidX 有几十个 artifact，
 * 逐一列出只会把这张表变成一堵墙，而它们的许可本来就是同一个。
 */
val THIRD_PARTY_LICENSES: List<LicenseEntry> = listOf(
    LicenseEntry("JGit", "Eclipse Distribution License 1.0", EDL_1),
    LicenseEntry("Kotlin 标准库", "Apache License 2.0", APACHE_2),
    LicenseEntry("kotlinx.coroutines", "Apache License 2.0", APACHE_2),
    LicenseEntry("kotlinx.serialization", "Apache License 2.0", APACHE_2),
    LicenseEntry("AndroidX（core / activity / lifecycle）", "Apache License 2.0", APACHE_2),
    LicenseEntry("Jetpack Compose（UI / Foundation / Material 3）", "Apache License 2.0", APACHE_2),
    LicenseEntry("OkHttp / Okio", "Apache License 2.0", APACHE_2),
    LicenseEntry("Coil", "Apache License 2.0", APACHE_2),
    LicenseEntry("commonmark-java", "BSD 2-Clause", BSD_2),
    LicenseEntry("jsoup", "MIT", MIT),
    LicenseEntry("SLF4J", "MIT", MIT),
    LicenseEntry("AndroidSVG", "Apache License 2.0", APACHE_2),
    LicenseEntry("Tink（加密库，随 security-crypto 引入）", "Apache License 2.0", APACHE_2),
    LicenseEntry("Gson", "Apache License 2.0", APACHE_2),
    LicenseEntry("JavaEWAH（JGit 依赖）", "Apache License 2.0", APACHE_2),
    LicenseEntry("autolink（commonmark 扩展依赖）", "Apache License 2.0", APACHE_2),
    LicenseEntry("Accompanist drawablepainter", "Apache License 2.0", APACHE_2),
)

/** 本应用自身的许可（仓库里的 LICENSE 文件）。*/
const val APP_LICENSE_URL = "https://github.com/cocolin000/GitManager/blob/main/LICENSE"

/**
 * 免责声明正文，逐段一条。
 *
 * 每条都对着代码里真实的行为写，不写「本软件不承担任何责任」这种空话：
 * 用户要能看出"点下去到底会发生什么、风险在哪"。
 */
val DISCLAIMER_PARAGRAPHS: List<String> = listOf(
    "本应用是开源软件，按「现状」提供，不附带任何明示或暗示的担保。",
    "· 操作会直接写入真实数据：删除仓库、删除分支或标签、强制推送等立即生效且不可恢复。" +
        "请确认目标后再点确认，数据丢失的后果由使用者自行承担。",
    "· 令牌保存在本机（Android Keystore 加密），本应用不会把它发往 GitHub 之外的服务器。" +
        "但令牌一旦泄露，任何拿到它的人都能以你的身份操作 GitHub —— 请及时到 GitHub 网页吊销。",
    "· 开启「MCP 服务」后，本机会监听一个端口，同一网段的设备也连得上；" +
        "持有令牌的请求可以用你的身份调用 GitHub 接口和本地仓库操作。" +
        "请只在可信网络下启用，并保持令牌校验开启。",
    "· 登录时为了绕开 DNS 污染，可能通过公共 DoH（DNS over HTTPS）服务解析 github.com，" +
        "此时你的 DNS 查询会发往该服务商。",
    "· 仓库里的 README、发行版说明等内容由仓库作者提供，其中的链接可能指向外部站点，内容与本应用无关。",
    "· 本应用与 GitHub, Inc. 没有关联，也未获其认可或支持；GitHub 是 GitHub, Inc. 的商标。",
)

/** 「开源许可」对话框：本应用许可 + 第三方组件清单。*/
@Composable
fun LicensesDialog(onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("开源许可") },
        text = {
            Column(
                // 列表比屏幕高时必须在对话框里自己滚：AlertDialog 的
                // 内容区不会自动滚动，溢出就点不到底下的条目
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "GitManager 以 Apache License 2.0 发布。下面是它用到的第三方组件及其许可，" +
                        "点击可查看许可全文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                LicenseRow("GitManager（本应用）", "Apache License 2.0", APP_LICENSE_URL, onOpenUrl)
                THIRD_PARTY_LICENSES.forEach { item ->
                    Spacer(Modifier.height(10.dp))
                    LicenseRow(item.name, item.license, item.url, onOpenUrl)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "清单里的传递依赖（如 kotlin-stdlib、okio）使用与上表相同或兼容的许可。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun LicenseRow(
    name: String,
    license: String,
    url: String,
    onOpenUrl: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clickable { onOpenUrl(url) },
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium)
        Text(
            license,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** 「免责声明」对话框。*/
@Composable
fun DisclaimerDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("免责声明") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                DISCLAIMER_PARAGRAPHS.forEachIndexed { i, para ->
                    if (i > 0) Spacer(Modifier.height(8.dp))
                    Text(
                        para,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (i == 0) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
    )
}
