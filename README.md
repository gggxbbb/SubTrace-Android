# SubTrace Android

SubTrace 是个人订阅账本。可以记录固定周期订阅、充值和到期日，登记实付与退款，按子订阅分摊联合会员费用，并查看支出报表。订阅可关联已安装的 Android 应用，直接使用系统图标。

账目保存在本机。订阅、付费和联合会员可以查看修改历史，将旧内容恢复为一个新版本。完整备份同时保存账目和版本历史。每笔变更保存稳定标识和父版本，为以后在设备间同步保留依赖关系。

## 本地构建

使用 JDK 17、Android SDK 36 和项目提供的 Gradle Wrapper。应用最低支持 Android 8.0。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

发布构建从 `.secrets/signing.properties` 或对应的环境变量读取 `ANDROID_KEYSTORE_PATH`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。GitHub Actions 中的 `ANDROID_KEYSTORE_BASE64` 可解码为密钥文件，并将其路径传入构建。

## 版本规则

应用包名为 `icu.gxb.subtrace`，版本从 `0.0.1` 开始，遵循 [SemVer 2.0.0](https://semver.org/)。面向用户的操作约定、Android 账本备份和 CSV 导出格式属于公开兼容范围。

- 主版本号用于破坏公开兼容性的变更。
- 次版本号用于向后兼容的新功能，也用于标记公开功能弃用。
- 修订号用于向后兼容的错误修复。
- 预发布版本可使用 `0.1.0-rc.1`。发布标签使用 `v` 加版本号，例如 `v0.0.1`，每个已发布标签对应固定的构建内容。

`gradle.properties` 中的 `subtrace.versionName` 是应用显示版本，构建会校验其格式。每次发布递增 `subtrace.versionCode`，供 Android 判断 APK 的升级顺序。数据库表结构、账目版本记录和备份文件各自维护格式版本。
