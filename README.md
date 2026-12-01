# SubTrace Android

SubTrace 是个人订阅账本。可以直接填写订阅，也可以从已安装应用中选择，带入名称和系统图标。每笔订阅的应用关联都可以在编辑页更换或解除。

每笔订阅可使用自动识别的图标、内置品牌、带配色的图形或自己选择的图片。自选图标随账本备份和历史版本保存。手机使用底部导航，宽窗口可以同时查看清单和详情。

每笔续费由用户登记付款日期、金额和服务区间。固定周期和标准价用于填写下一笔付款，单独填写到期日也可以收到提醒。首页大卡片显示北京时间当天的日均摊销和本月实付，支持查看到期清单和支出趋势。报表根据已登记的付款、退款、服务区间和联合会员分摊，按月、年或自选日期计算，支持导出 CSV。外币支持手动汇率、立即获取报价和每日更新。

本机 Room 数据库保存账本标识与版本历史。订阅列表、金额汇总和报表由原始记录计算。恢复历史会追加一个版本，完整备份保留原有标识和父版本。通知投递状态、应用图标缓存和外观偏好保存在各自的设备上。

## 本地构建

使用 JDK 17、Android SDK 37 和项目提供的 Gradle Wrapper。应用最低支持 Android 8.0。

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
