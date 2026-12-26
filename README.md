# 富士互联 · FUJIFILM-Connect

一个由用户自行通过 AI 辅助编程（vibe coding）制作的非官方 Android 相机连接与照片传输工具。提供给所有人免费使用，项目不以商业盈利为目的。

## 非官方声明与责任说明

本项目由个人独立开发，与富士胶片（FUJIFILM）及其关联公司无隶属、合作、授权或背书关系。FUJIFILM 等名称及相关商标归各自权利人所有，仅用于说明兼容对象。项目中的第三方标识及产品图归其权利人所有。

本应用免费提供，按现状使用，不保证适用于所有相机、固件和手机，也不保证数据传输永远无误。使用者应自行备份重要照片，核对传输结果，并自行承担使用风险。在适用法律允许的范围内，作者不对使用本应用造成的数据丢失、设备故障或其他损失承担责任。使用本项目即表示理解上述说明。

## 功能

- 蓝牙配对与相机 Wi-Fi 连接
- 双卡相册浏览、预览、多选与原图下载
- 分块传输与断点续传
- 实时取景与远程快门
- Android 10 及以上

## 安装

从 [Releases](https://github.com/Xiaozhu1619/FUJIFILM-Connect/releases) 下载 APK。首次安装需在 Android 系统中允许对应来源安装应用。请仅从本仓库的 Release 下载。

更新记录见 [CHANGELOG.md](CHANGELOG.md)。

## 构建

准备 JDK 17 或以上、Android SDK 35、Python 3 和 Bash。需要 SDK 的 `platforms/android-35` 与 `build-tools/35.0.0`。

设置 `ANDROID_SDK_ROOT` 为 SDK 路径。自行准备 Android 签名密钥，设置 `ANDROID_KEYSTORE`、`ANDROID_KEY_ALIAS`、`ANDROID_STORE_PASS` 和 `ANDROID_KEY_PASS` 后执行 `bash build.sh`。密钥和密码请勿提交到仓库。

协议自测入口为 `bash test.sh`。脚本中的 Java 类路径使用 Windows 分隔符，其他系统可将类路径中的分号改为冒号。

本仓库包含 Android 源码、资源、构建脚本和模拟测试源码。版本 1.0.0 使用包名 `com.fujisuper.transfer`。自行签名的 APK 无法覆盖安装由其他证书签名的版本，请先备份应用数据。
