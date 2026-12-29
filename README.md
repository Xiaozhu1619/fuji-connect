# 富士互联 · Fuji Connect

用 Android 手机浏览富士相机里的照片和视频，选好后直接下载原文件。双卡机型可以分别查看两张卡，也可以按拍摄日期和文件类型筛选。

[下载安装包](https://github.com/Xiaozhu1619/fuji-connect/releases/latest) · [更新日志](CHANGELOG.md) · [反馈问题](https://github.com/Xiaozhu1619/fuji-connect/issues)

> 富士互联是免费、非商业的个人项目，使用 AI 辅助开发。相机连接、读卡和下载服务基于 [tiaxter 的 Fuji Transfer](https://github.com/tiaxter/fuji-transfer)。感谢原作者开放源码，让我们得以在此基础上加入双卡槽浏览、中文界面和新的相册交互。

## 安装与兼容性

- **手机**需运行 Android 10 或更高版本，支持 ARM64（`arm64-v8a`）。
- **相机**已实测 X-H2 和 X-T5。其他机型尚未验证，兼容性可能受相机固件和手机系统影响。
- **安装**请从本仓库的 [Releases](https://github.com/Xiaozhu1619/fuji-connect/releases) 下载 APK，按 Android 提示允许安装。下文介绍当前源码的功能，已发布安装包的版本以 Releases 为准。
- **更新**从 1.0.29 起，可在「设置 → 关于 → 检查更新」中下载新版并交由系统安装。连接相机热点时如果无法访问 GitHub，请先完成传输，再切回可上网的网络。

## 从相机导入照片

1. **连接相机**。在首页选择 Wi-Fi，按提示完成蓝牙配对并加入相机热点，也可以手动连接热点。使用 USB 时，请用支持数据传输的线缆连接手机和相机，选择 PTP 或联机拍摄模式，并允许手机访问相机。
2. **找到照片**。进入相册后，用右上角的卡槽、文件类型和日历按钮缩小范围。默认显示全部文件，可单独查看 JPG、RAW 或视频。点日历顶部的年月可快速跳转，只有当前筛选下有文件的日期可选。
3. **选择并下载**。点开大图检查细节，或在网格中多选，再点底部的「下载」。下载页分别显示总进度和当前文件进度，支持中断后续传。
4. **核对原文件**。下载完成后，在手机相册或文件管理器中确认文件可用。首页的缓存相册可离线查看缩略图，看到缩略图并不代表原文件已经保存。

### 下载到哪里？

从 1.0.30 起，JPG、RAW 和视频共用以下默认目录。

| 手机系统 | 默认保存位置 |
| --- | --- |
| Android 11 及以上 | `Pictures/Fuji-Connect/` |
| Android 10 | `DCIM/Fuji-Connect/` |

可在设置中自定义目录。升级会保留已有的自定义设置，也不会移动已下载的文件。

## 从源码构建

准备 JDK 17 和 Android SDK 36。在仓库根目录运行协议自测并构建调试版（Windows 使用 `.\gradlew.bat`）。

```sh
./gradlew :core:selfTest :app:assembleDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/`。调试版与发布版签名不同时无法直接覆盖安装。请将签名密钥、密码和本机配置保留在本地。

- [app](app/) 包含 Kotlin 和 Jetpack Compose 界面、系统存储及安装流程，支持中英文和跟随系统切换深浅色。
- [core](core/) 包含独立于 Android 的 Java 相机协议、文件列表、缩略图、分块传输和断点续传逻辑。

## 使用许可

本项目有权授权的原创部分采用 [MIT + NO CLAUDE 1.0（MITNC-1.0）](LICENSE)。允许使用、修改、再分发和商用，但不向 Anthropic 及协议列明的关联方授权。因存在使用者限制，该协议不符合 [OSI 开源定义](https://opensource.org/osd)。

- 再分发时须遵守 MITNC-1.0 的声明保留与下游约束条款。

上述条款仅覆盖本项目有权授权的原创部分。上游 [Fuji Transfer](https://github.com/tiaxter/fuji-transfer) 的原有代码不在授权范围内，使用或分发这些代码须另有合法依据。字体和其他第三方材料适用各自的许可。

## 字体与许可

| 用途 | 字体 | 作者与许可 |
| --- | --- | --- |
| 西文与数字 | [Manrope](https://github.com/googlefonts/manrope) | The Manrope Project Authors · [SIL OFL 1.1](app/src/main/assets/licenses/Manrope-OFL.txt) |
| 中文 | [思源黑体 Source Han Sans CN](https://github.com/adobe-fonts/source-han-sans) | Adobe · [SIL OFL 1.1](app/src/main/assets/licenses/SourceHanSans-OFL.txt) |

## 非官方声明

本项目与富士胶片（FUJIFILM）及其关联公司无隶属、合作、授权或背书关系。相关名称、商标、第三方标识及产品图归各自权利人所有。应用图标中的 LAJIFILM 为非官方设计。

应用按现状免费提供，无法保证所有设备均兼容或每次传输都无误。请备份重要文件，在删除相机原件或格式化存储卡前核对下载结果。使用者自行承担使用风险。在适用法律允许的范围内，作者不对使用本应用造成的数据丢失、设备故障或其他损失承担责任。
