# GitManager

在 Android 手机上管理 GitHub 仓库的工具。支持浏览远端仓库、克隆到本地、
提交/推送、分支与标签管理、发布 Release，以及本地仓库的日常操作。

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
./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

## 运行测试

```bash
./gradlew test
```

## 模块结构

| 模块 | 职责 |
| --- | --- |
| `app` | UI（Jetpack Compose）、ViewModel、本地设置存储 |
| `core-github` | GitHub REST API 客户端（仓库、Release、检查更新） |
| `core-git` | JGit 封装，负责本地仓库操作 |

## 说明

- 应用图标为自适应图标（`mipmap-anydpi-v26`），并附各密度位图兜底。
- 「检查版本更新」查询的仓库地址由 `UPDATE_REPO_OWNER` / `UPDATE_REPO_NAME`
  两个常量决定，见 `app/src/main/java/com/gitmanager/ui/SettingsScreen.kt`。
