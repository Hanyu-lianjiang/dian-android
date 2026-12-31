# 電 Android 应用

版本 `1.0.2`，版本代码 `20`。Kotlin、Jetpack Compose、MVVM、Gradle、Android Jetpack；登录、总览、导入、详情、设置和小组件配置使用官方 Miuix `0.5.1` 组件。最低 Android 8（API 26），编译和目标 SDK 35。

## 使用

使用本系统账号登录，在“添加宿舍”依次选择校区、楼栋、宿舍并确认。管理员与普通用户的日常列表都只显示本人添加的宿舍；全局管理通过设置中的管理后台入口访问。只有管理员可以更新学校授权 JSON。

注册进入独立页面，要求确认密码。个人低电量阈值在设置中保存。会话由 Android Keystore 加密保存，应用与桌面小组件共用；失效后重新登录。学校授权保留在服务端，不保存到客户端。

小组件只从本人已添加的宿舍中选择，点击在应用内打开详情。设置页保留一个更换宿舍入口；存在多个小组件时先选择目标组件。状态标签使用与卡片协调的柔和色底，正常跟随主题、低电量使用琥珀色、异常使用红色；配色变化即时更新已有小组件，并保留当前状态。“数据”表示学校最近一次采样时间，“同步”表示本机收到响应的时间。

趋势图按中国标准时间显示采样点。通过图表上方的分段选择器切换时段，“5分钟”档查看最近一小时的五分钟采样。字号较大且一行放不下时，四个选项会分成两行。单条历史也可显示，不要求至少两个采样。总览隐藏电表总用电量、历史采样数量，详情中保留。

“主题与外观”支持跟随系统、浅色、深色，Android 12 起可使用壁纸动态配色；另提供五组柔和配色及自选 HEX 颜色。可调整纯黑背景、悬浮底栏、液态玻璃、添加入口、紧凑卡片和趋势缩略图。设置即时保存到本机，小组件同步使用所选配色。应用图标采用插头与负形闪电组合标志，并提供系统主题图标资源。菜单页头显示对应图标与名称；关于页展示应用标志、名称、产品口号与版本。

## 自动同步

- 总览和详情在前台约每分钟读取一次。回到页面时，距离上次成功同步已超过 15 秒会立即补拉。学校仍在首次查询时，应用会在约 15 秒后再查。设置和添加页面不会轮询电量。
- 总览可以下拉或点刷新，详情可以单独刷新当前时段。刷新不锁定导航，网络失败时保留旧读数和图表。失败后按 15 秒、30 秒、1 分钟逐步退避，最长间隔 5 分钟，网络恢复时提前重试。退出账号、登录失效或宿舍被移除时会清除对应显示。
- 总览成功后直接更新所有已绑定的小组件。详情刷新只更新对应宿舍，多个小组件共用一次后台列表请求。点组件右下角的刷新图标会立即尝试同步，超时或网络中断时由系统联网任务补偿。
- 后台目标间隔为 5 分钟，另有约 15 分钟一次的系统周期任务兜底。开启“设置 → 桌面小组件 → 允许精确定时”有助于减少延迟。即使允许精确定时，Android 休眠、厂商省电策略和网络状况仍可能推迟刷新。被强行停止后需要重新打开应用。
- 以上时间是客户端查询计划。学校采样或服务端数据源没有变化时，读数和“数据”时间会保持不变。

## 导航与反馈

设置切页不发起请求；进入提醒设置才读取个人阈值。添加页保留选择进度，选项按路径缓存五分钟，重复请求合并；服务端在实际导入时重新检查权限与选项。请求失败在对应区域重试。玻璃导航在 Android 12 起复用 Compose 图层做背景模糊，较旧系统使用半透明高光；可关闭效果。滚动列表保留底部安全间距，确认操作单独占位。

关于页从服务端 GET /api/client-config 读取 qqGroup，点击已配置卡片复制群号，空值显示暂未设置。管理后台的客户端设置维护该字段；本客户端仓库不包含服务端实现。内部版本代码保持递增，以便沿用签名覆盖旧安装。

## 从 GitHub 发布 Android 更新

在 [Android release](https://github.com/Hanyu-lianjiang/dian-android/actions/workflows/android-release.yml) 点 **Run workflow**，选择 `main` 和运行模式。工作流只接受手动触发。推送提交或打开 PR 都不会发布。

| 模式 | 执行内容 |
| --- | --- |
| `check`（默认） | 单元测试、Lint、设备测试代码编译、无签名 Release 构建和包信息核对。无需密钥。 |
| `sign` | 通过检查后在独立机器签名，生成可在该次运行的 Artifacts 下载的 `signed-…` 文件，保留 7 天。 |
| `publish` | 完成检查与签名后，先上传到发布草稿。核对三个文件的校验值，通过后公开为最新正式版。 |

### 首次配置

在 [Settings → Environments](https://github.com/Hanyu-lianjiang/dian-android/settings/environments) 新建 `android-release`，将 Deployment branches and tags 限制为分支 `main`，按需要启用审批。将以下四项保存为该环境的 **Secrets**。保持原签名文件的离线备份，切勿在提交、Issue、日志或聊天里粘贴密钥或密码。

| Secret | 取值 |
| --- | --- |
| `DORM_RELEASE_KEYSTORE_BASE64` | 原版签名文件的完整 Base64 单行文本 |
| `DORM_RELEASE_KEY_ALIAS` | 正式密钥别名 |
| `DORM_RELEASE_STORE_PASSWORD` | 密钥库密码 |
| `DORM_RELEASE_KEY_PASSWORD` | 密钥密码。两种密码相同时也要填这一项。 |

原签名电脑已配置下节的本地环境变量时，可用登录了仓库管理员账号的 GitHub CLI 和 PowerShell 运行 `./scripts/configure-signing.ps1` 一次。脚本核对构建 18 的公开证书，向上述环境写入或替换四项 Secrets，无需手动转换 Base64。它不会上传 APK 或发版。建议先运行 `sign`，检查安装包能否覆盖旧版本。

### 以后发布

1. 在 `app/build.gradle` 递增 `versionCode`，需要时调整 `versionName`。在 `release-assets/v版本名.版本码/release-notes.md` 编写版本说明。没有说明且需要新建草稿时使用 GitHub 自动生成的说明。
2. 将通过评审的代码合入 `main`，手动选择 `publish`。签名只在独立步骤中读取 Secrets。Gradle 不接触密钥，只有最后的发布任务能写入 Releases。
3. 工作流核对证书、包名、版本、签名前后的文件内容和下载校验值，发布 `dian-版本名.apk`、`SHA256SUMS.txt`、`update.json`。发布前会复查 `main` 提交、最新版本码和标签，拒绝覆盖已发布的版本。
4. 中断后用同一提交重新运行可续传内容完全相同的草稿。若提示校验值冲突，检查未发布草稿里的附件来源后再处理。已上线版本的修复应递增版本码。

## 本地正式签名构建

需要 JDK 21、Android SDK 35 与可用的 build-tools。Gradle Wrapper 和 `app/gradle.lockfile` 固定构建依赖。设置本机环境变量，密码只通过当前进程环境提供：

- `JAVA_HOME`：JDK 21 目录
- `ANDROID_HOME`：SDK 目录
- `DORM_RELEASE_KEYSTORE`：正式签名文件路径
- `DORM_RELEASE_KEY_ALIAS`：签名别名
- `DORM_RELEASE_STORE_PASSWORD`、`DORM_RELEASE_KEY_PASSWORD`：签名密码

Windows 在本目录执行：

```powershell
./build-release.ps1
```

脚本在新的英文临时目录构建，执行 `assembleRelease`、`testReleaseUnitTest` 和 `lintRelease`，校验签名后复制正式 APK 至 `app/build/outputs/apk/release/dorm-electric-1.0.2.apk`，检查报告至 `app/build/verification/`。临时目录保留供检查构建诊断。不会生成用于安装的调试 APK。

脚本也会用通过签名验证的同一份 APK 生成 `app/build/outputs/apk/release/publish/v1.0.2.20/`。目录名取自实际版本名和版本代码。发布时将目录中的 `dian-1.0.2.apk`、`update.json` 和 `SHA256SUMS.txt` 一起附到对应标签的 GitHub Release，保留原文件名。脚本只生成本地文件。

在英文路径也可直接运行：

```powershell
./gradlew.bat :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease
```

首次需联网下载依赖；常规构建不使用 `--write-locks`。有意升级依赖后才更新锁文件，并复核差异。不要将签名文件、密码或 `local.properties` 提交到仓库。本地脚本和 GitHub 发布工作流都核对构建 18 的证书，覆盖安装需沿用同一签名。

自动化覆盖历史缓存、趋势点选择、前台刷新与失败退避、多组件调度、并发请求合并和取消。编译、Lint 与单元测试不能替代真机页面、小组件调度和点击行为验收；交付报告会分别标明。

## 隔离设备检查

使用 `./build-release.ps1 -IncludeDeviceChecks` 额外生成独立的正式签名 instrumentation APK，位于 `app/build/verification/visual-verification.apk`；它不包含在交付应用中。仅在隔离模拟器上安装正式 APK 和该检查 APK，再运行：

```powershell
python ./verify-device.py --adb <ADB路径> --serial <模拟器序列号> --output ./dist/1.0.2
```

该脚本使用本地虚拟数据检查界面，输出截图与 `device-verification.json`。不提供生产会话，不调用真实宿舍接口；不要在日常使用的手机上运行此检查。真实上游连接、厂商系统适配和桌面小组件的系统调度仍需独立验收。

品牌界面专项检查使用相同模拟器和检查 APK：

```powershell
python ./verify-device.py --adb <ADB路径> --serial <模拟器序列号> --output ./dist/brand-1.0.2 --focus brand
```

专项检查覆盖菜单页头、关于页、品牌图标、更新与群号复制，以及 320dp 窄屏大字体和横屏滚动；输出 `brand-verification.json`、界面截图和系统绘制的图标资源预览。

使用 `--focus refresh` 验证前台补刷、请求合并、手动刷新绕过详情缓存、在查看其他时段时保留选择、断网保留读数和退出后丢弃旧请求。该场景用虚拟服务和可控时钟，不向实际宿舍接口发请求。输出 `refresh-instrumentation.log`。仍需单独检查启动器、后台限制和真实上游延迟。

使用 `--focus widget` 检查 132 组原生小组件渲染：全部预设和壁纸配色、自定义极端颜色、深浅色与纯黑背景、正常及告警状态，并验证主题重着色保留文字与状态。输出实际渲染图片和 `widget-verification/checks.json`。

追加 `--focus import-update` 可检查确认添加、小屏大字体、贴边底栏与更新状态。最后一步会对公开更新源执行只读 GET。

## 更新发布

应用启动时自动查询公开仓库 `Hanyu-lianjiang/dian-android` 的最新正式 GitHub Release。保留在后台的应用再次打开时，距上次成功检查满 6 小时会补查。失败时 30 分钟后再次回到应用可重试，关于页随时支持手动检查。发现较新版本后显示提示。客户端根据 `update.json` 中的 `apkName` 选择安装包，核对 SHA-256、应用包名、签名及内部版本码后调用 Android 系统安装器。首次安装更新时，系统可能要求允许安装此应用下载的更新，最终安装仍须由用户确认。`update.json` 也用于支持版本名不变时的内部版本码升级。

已安装版本代码 14 的旧版更新器只能通过旧下载流程完成首次升级；升级到版本代码 15 后，后续更新可在应用内下载并安装。

GitHub 仓库和 Releases 只用于客户端分发；学校授权与个人数据由现有服务端管理。签名文件及访问凭据不进入公开仓库。
