# GitManager

在 Android 手机上管理 GitHub 仓库的工具。支持浏览远端仓库、克隆到本地、
提交/推送、分支与标签管理、发布 Release，以及本地仓库的日常操作。

此外它内置一个 **MCP 服务**：把手机上的 GitHub 接口与本地仓库操作暴露给
AI 客户端（Claude Desktop、Cherry Studio 等支持 MCP 的客户端），
让 AI 直接读写你的仓库。默认只暴露只读工具，写操作需要另外开闸。

本包是**源码包**，只包含构建所需的文件（不含构建产物、缓存、IDE 配置）。

## 环境要求

- JDK 17
- Android SDK（compileSdk 34）
- Gradle 8.5（已自带 wrapper，无需单独安装）

## 构建前必做

1. 在项目根目录创建 `local.properties`，指向你本机的 SDK：

```properties
sdk.dir=/path/to/your/android-sdk
```

2. （可选）配置 GitHub OAuth Client ID。

   `gradle.properties` 里已有一个可用的 Client ID，可以直接构建。
   若想用自己的，去 https://github.com/settings/developers 新建 OAuth App，
   **必须勾选 Enable Device Flow**（不勾会报 `device_flow_disabled`），
   然后替换 `GITHUB_CLIENT_ID` 的值。

   Client ID 不是密钥，可以公开；本项目不需要 client_secret。

## 构建

```bash
./gradlew :app:assembleDebug     # 调试包 → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease   # 发布包（R8 混淆 + 资源压缩）
```

release 包默认**不签名**（产出 `app-release-unsigned.apk`），安装前需自行签名。
官方发布的包是用 Android 调试证书签名的，这样老版本能直接覆盖安装：

```bash
./gradlew :app:assembleRelease
BT=$ANDROID_HOME/build-tools/34.0.0
$BT/zipalign -p -f 4 app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
$BT/apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android \
  --ks-key-alias androiddebugkey --out app-release.apk aligned.apk
```

## 桌面版 MCP（stdio）

`mcp-server` 模块除了被 App 内嵌，也能单独打成 jar，给只支持 stdio 的客户端用
（这条路径不注册本地仓库相关工具）：

```bash
./gradlew :mcp-server:fatJar   # → mcp-server/build/libs/gitmanager-mcp.jar
java -jar mcp-server/build/libs/gitmanager-mcp.jar
```

令牌从环境变量 `GITHUB_TOKEN`（或 `GH_TOKEN`）读取。

## 运行测试

```bash
./gradlew test
```

## 模块结构

| 模块 | 职责 |
| --- | --- |
| `app` | UI（Jetpack Compose）、ViewModel、本地设置存储、应用内 MCP 服务（HTTP） |
| `core-github` | GitHub REST API 客户端（仓库、Release、检查更新） |
| `core-git` | JGit 封装，负责本地仓库操作 |
| `mcp-server` | MCP 协议层（JSON-RPC）与工具实现，纯 JVM，App 与桌面共用 |

## 说明

- 应用图标为自适应图标（`mipmap-anydpi-v26`），并附各密度位图兜底。
- 「检查版本更新」查询的仓库地址由 `UPDATE_REPO_OWNER` / `UPDATE_REPO_NAME`
  两个常量决定，见 `app/src/main/java/com/gitmanager/ui/SettingsScreen.kt`。
- App 需要「所有文件访问」（JGit 要真实路径）、通知与悬浮窗（MCP 服务保活）三项权限，
  在 设置 → 安全与权限 → 权限获取 里有逐项引导。
- 许可证：Apache License 2.0，见仓库根目录 `LICENSE`。
- 各版本改动见 `更新说明-*.md`。
