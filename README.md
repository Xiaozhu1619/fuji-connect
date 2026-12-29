# 富士互联 · fuji-connect

一个由用户自行通过 AI 辅助编程（vibe coding）制作的非官方 Android 相机连接与照片传输工具。提供给所有人免费使用，项目不以商业盈利为目的。

## 非官方声明与责任说明

本项目由个人独立开发，与富士胶片（FUJIFILM）及其关联公司无隶属、合作、授权或背书关系。FUJIFILM 等名称及相关商标归各自权利人所有，仅用于说明兼容对象。项目中的第三方标识及产品图归其权利人所有。

本应用免费提供，按现状使用，不保证适用于所有相机、固件和手机，也不保证数据传输永远无误。使用者应自行备份重要照片，核对传输结果，并自行承担使用风险。在适用法律允许的范围内，作者不对使用本应用造成的数据丢失、设备故障或其他损失承担责任。使用本项目即表示理解上述说明。

## 功能

- 蓝牙配对与相机 Wi‑Fi 连接，支持手动 Wi‑Fi 和 USB PTP 连接。
- 双卡相册浏览、日期与卡槽筛选、照片预览、多选和原图下载。
- JPG、RAW、视频浏览与视频播放；照片位置可在地图中查看。
- 分块传输、断点续传、实时下载进度与单张／整体传输状态。
- 浅色、深色与跟随系统三种外观，支持中文与英文界面。
- 可自定义保存目录、屏幕常亮、后台保活提示及应用内更新检查。
- Android 10 及以上（minSdk 29，目标 Android 15）。

## 安装

从 [Releases](https://github.com/Xiaozhu1619/fuji-connect/releases) 下载 APK。首次安装需在 Android 系统中允许对应来源安装应用。请仅从本仓库的 Release 下载。

更新记录见 [CHANGELOG.md](CHANGELOG.md)。

## 构建

需要 JDK 17 和 Android SDK（compileSdk 36）。项目使用 Gradle Wrapper，可直接运行：

```bash
./gradlew :core:selfTest        # 模拟富士相机的协议自测
./gradlew :app:assembleDebug    # 调试 APK
```

APK 输出到 `app/build/outputs/apk/debug/`。也可使用 `./docker-build.sh` 在 Docker 中执行协议自测并生成调试 APK。

若需要生成与官方发布证书一致的 APK，请提供自有签名密钥并通过环境变量传入：

- `ANDROID_KEYSTORE`：密钥文件路径
- `ANDROID_KEY_ALIAS`
- `ANDROID_STORE_PASS`
- `ANDROID_KEY_PASS`

未提供密钥时，Gradle 使用标准的本地调试签名。密钥与密码不得提交到仓库；自行签名的 APK 无法覆盖安装由其他证书签名的版本，升级前请先备份应用数据。

## 仓库结构

- `app/`：Android 应用，Kotlin + Jetpack Compose，使用 MapLibre 显示拍摄地点，用 Media3 播放视频。
- `core/`：不依赖 Android 的纯 Java 协议与传输核心，包含蓝牙、Wi‑Fi 与 USB PTP、相机列表、缩略图、分块下载、断点续传及 EXIF 解析。
- `docs/`：协议、蓝牙、元数据与历史 UI 文档。
- `docker/`、`Dockerfile`、`docker-build.sh`：容器化构建环境。

版本 1.0.27 使用包名 `com.fujisuper.transfer`（arm64-v8a），签名证书与 1.0.0 兼容，可直接覆盖安装并保留已有配对及设置。
