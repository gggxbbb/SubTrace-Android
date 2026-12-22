# SubTrace Android

SubTrace 是一款本地优先、零数据收集的个人订阅账本 Android 应用（包名：`icu.gxb.subtrace`），专注于清晰记录每一笔订阅付费、服务区间、联合会员分摊与真实日均摊销成本。

- 最低支持 **Android 8.0（API 26）**
- 基于 **Jetpack Compose** 与 **Material 3** 构建，适配手机与平板/宽窗口
- **完全本地存储、无账号、无追踪 SDK**，详见 [隐私政策 / Privacy Policy](PRIVACY.md)
- 开源协议：[MIT License](LICENSE)

---

## 核心功能

### 订阅管理与应用关联
- 支持直接录入订阅，也可从已安装应用中选择并自动带入应用名称与系统图标；每笔订阅的应用关联均可随时更换或解除。
- 图标支持自动识别、内置品牌图标、自定义配色图形或从系统相册选择本地图片，自选图标会随账本备份与历史版本一并保存。
- 新建或编辑订阅时可以选用「域名」字段模板，和普通订阅一样登记续费及到期日。「设置 → 字段模板」也可以创建包含文本、链接、数字、日期、是非和单选字段的模板。

### 记录日期、续费与套餐升级
- 添加定期订阅时填写名称和到期日即可。实付金额可选，填入 0 表示本次免费。每段服务按北京时间日期记录。
- 添加终身订阅时填写名称和权益开始日期，可以稍后补录付款。终身购买计入实付和现金流水。实际结束与退款时，可分别登记权益结束日和退款日期。
- 续费时点击「记一笔」。默认接续有效服务，断档后从付款日重新开始。日期可直接修改，也可以沿用上次期限或用月、年快捷项填写。
- 更换套餐时选择「折算升级」。旧套餐的剩余成本、新套餐的实付和商户抵扣各自记录。账本保留原付款日期和金额，报表按实际服务日期分配成本。
- 周期套餐买断时，在「记一笔」选择「终身买断」。原套餐服务在终身权益生效日结束，买断实付、商户抵扣和升级损失分别记录。
- 新建订阅时，套餐名称可留空。折算升级时填写新套餐名称，例如从 Lite 升至 Standard。要更正当前套餐，打开订阅详情并点击「编辑」。要更正过去某一期，打开对应服务记录并点击「编辑记录」。
- 提醒采用设备当地时间，由 Android 后台任务调度。提醒时刻与到期后提醒设置随账本备份和恢复。支持到期、预计续费、试用结束、预计首次扣款、宽限期结束、附加权益到期、预购权益生效、暂停结束及价格变更提醒。错过提醒日时补发最近适用的一条，续费与首次扣款提醒可打开「记一笔」，并核对当前账本和权益版本。

### 联合会员与费用分摊
- 支持为打包购买的联合会员在付款日一次记录实付总额，并分别登记各子订阅的服务区间与分摊金额。
- 手填份额先分配，剩余金额可按完整标准价比例分配或均摊。标准价待补齐时保留待分摊余额，赠送成员可明确记为零元。定期权益按服务日期摊销，终身权益的份额留在购买明细中。
- 标准价权重按购买时的标准价与子订阅实际服务区间计算，购买明细中的已确认分摊和待分摊依据可单独更正。

### 总览卡片与支出报表
- 首页展示有效订阅、到期事项和已记录的支出。报表按套餐显示已记录摊销与实付，现金流水及其 CSV 仅包含已登记的收付款。
- 报表基于已登记的付款、退款、服务区间与联合会员分摊计算，支持按月、按年或自定义日期范围统计，并可导出为 **CSV** 文件。
- 本月和本年默认截至今天，并与上期同期比较。切换到完整期间可查看已购服务在整个期间的摊销。新归档的订阅保留原有统计选择，订阅详情支持单独更改「计入报表」。

### 修改历史与分类管理

- 在「设置 → 修改历史」搜索订阅、分类或操作名称。展开一条操作可查看各项改动、打开只读历史账本或撤销此次操作。撤销会预览受影响的账目，并保留后续独立付款。
- 在「设置 → 分类管理」打开分类或「未分类」，选择订阅后可批量移动，也可以在移动时新建分类。移空的分类可留待下次使用。普通报表采用当前归类，历史版本中的报表采用当时的归类。

### 多币种与汇率管理
- 支持自定义账本主币种，切换主币种时按用户确认的换算汇率统一折算历史报表，同时完整保留每笔付款的原币金额与入账依据。
- 订阅详情支持登记指定套餐、周期及生效日期的标准价，浏览价格历史、查看未来涨价提示。续费建议使用对应生效日期的标准价或符合条件的历史实付。
- 外币支持手动输入汇率、直接填写实际结算金额、立即获取报价及每日自动更新。默认汇率来源为 [ExchangeRate-API](https://www.exchangerate-api.com)，并支持配置自定义 HTTPS 汇率接口。

### 自适应界面与外观偏好
- 手机端使用底部导航，宽窗口及平板设备可同时浏览订阅清单与详情。
- 支持应用内外观主题偏好设置。设置中的「关于」可查看应用版本、构建号和包名，也可打开 GitHub 项目和隐私协议全文。

---

## 数据架构与隐私设计

- **账本事实与版本历史**：应用私有目录中的 JSONL 事件文件保存账本标识、业务事实及版本关系。当前账本及所选历史版本由已提交事件编译得到。
- **恢复与备份**　撤销操作和恢复历史版本都会追加事件。JSONL 备份保存完整已提交历史，导出文件读回校验通过后即可用来恢复账本。首次运行创建新版账本，导入入口支持新版 JSONL 及 age 口令加密备份。
- **定时备份**　可在设置中授权备份目录、设置备份间隔及保留数量，并随时手动备份或撤销授权。系统后台任务会在新备份写入并读回校验成功后清理旧备份。实际执行时间由 Android 调度，云盘目录的同步由您选择的文档提供方负责。
- **敏感信息**　本地账本与默认导出文件为明文。手动备份及定时备份支持 age 口令加密，定时备份口令通过 Android Keystore 密钥加密后保存在本机。请妥善保管备份口令，避免在账本内保存密码、私钥、API 密钥或恢复码。输入或导入疑似凭据时，应用在本机提示并要求再次确认。
- **设备私有状态分离**：通知投递状态、已关联应用图标与名称缓存、汇率刷新状态、备份目录授权及最近备份结果、外观偏好仅保存在各自设备的本地私有存储中。
- **零数据收集与默认离线**：应用无账号系统、无广告与统计 SDK，默认禁用 Android 自动云备份与设备间自动数据迁移；仅在用户主动获取报价或开启外币每日自动更新时发起 HTTPS 汇率请求。完整说明请阅读 [PRIVACY.md](PRIVACY.md)。

---

## 所用技术与目录结构

- **语言与界面**：Kotlin 2.2、Jetpack Compose、Material 3、Adaptive Navigation 3
- **账本文件与后台任务**：JSONL 事件日志、WorkManager
- **序列化与导出**：kotlinx.serialization（JSON）、Apache Commons CSV
- **构建环境**：JDK 17、Android Gradle Plugin 9.1、`minSdk 26`、`targetSdk 36`、`compileSdk 37`

```text
SubTrace-Android/
├── app/src/main/java/icu/gxb/subtrace/
│   ├── domain/      # 领域模型、计费/摊销、多币种汇率、报表与汇总计算
│   ├── data/        # JSONL 事件日志、事实编译、版本历史与账本仓库
│   ├── platform/    # 本地提醒、汇率拉取、已安装应用读取与图标处理
│   └── ui/          # Compose 页面、主题与自适应导航
├── docs/
│   ├── adr/         # 架构决策记录（ADR）
│   └── agents/      # 协作与文档约定
├── GLOSSARY.md      # 领域术语表
├── PRIVACY.md       # 中英双语隐私政策
└── LICENSE          # MIT License
```

---

## 本地构建与测试

构建项目需要 **JDK 17**、**Android SDK 37**、**Android NDK 29.0.14206865**、**Go 1.26.5** 以及仓库提供的 Gradle Wrapper。

在 Windows（PowerShell）下运行：

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

在 macOS / Linux 下可将 `.\gradlew.bat` 替换为 `./gradlew`。

### 正式包体积与性能测试

正式构建使用 R8 压缩代码和资源。AAB 包含与该次构建对应的混淆映射，供 Google Play 还原崩溃报告中的类名和方法名。

仓库中的 Baseline Profile 覆盖冷启动进入订阅清单、从详情打开「记一笔」和首次查看报表。启动配置只收录进入清单的路径。修改这些界面后，可连接一部专用的 Android 13 或更高版本手机，重新采集配置并测量耗时。测试会在手机上建立一笔年费 120 元的订阅。

```powershell
.\gradlew.bat :app:generateReleaseBaselineProfile
.\gradlew.bat :baselineprofile:connectedBenchmarkReleaseAndroidTest
```

### 发布签名

发布构建会优先从环境变量读取以下配置，若未设置则回退读取 `.secrets/signing.properties`：

- `ANDROID_KEYSTORE_PATH`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

在 GitHub Actions 等 CI 环境中，可将 `ANDROID_KEYSTORE_BASE64` 解码为密钥库文件并将其路径传入 `ANDROID_KEYSTORE_PATH`。

---

## 版本与兼容性规则

应用包名为 `icu.gxb.subtrace`，版本从 `0.0.1` 开始，遵循 [SemVer 2.0.0](https://semver.org/)。Alpha 阶段允许直接启用新的账本数据格式。正式稳定版本将面向用户的操作约定、Android 账本备份格式和 CSV 导出格式纳入公开兼容范围。

- **主版本号（MAJOR）**：破坏公开兼容性的变更。
- **次版本号（MINOR）**：向后兼容的新功能，或标记公开功能弃用。
- **修订号（PATCH）**：向后兼容的问题修复。
- **预发布与标签**：预发布版本可使用如 `0.1.0-rc.1`；发布标签采用 `v` 加版本号（如 `v0.0.1`），每个已发布标签对应固定的构建内容。

`gradle.properties` 中的 `subtrace.versionName` 为应用显示版本，构建脚本会自动校验其 SemVer 格式。每次发布需递增 `subtrace.versionCode`，供 Android 系统判断升级顺序。JSONL 文件协议、记录类型及事件载荷各自独立维护格式版本号。

---

## 相关文档

- [版本变更记录](changelog.md)
- [隐私政策 / Privacy Policy](PRIVACY.md)
- [领域术语表（GLOSSARY）](GLOSSARY.md)
- [架构决策记录（ADR）](docs/adr/)
  - [0001：联合会员在购买时记录实付](docs/adr/0001-bundle-payment-and-allocation.md)
  - [0002：主币种切换采用确认时的汇率](docs/adr/0002-reporting-currency.md)
  - [0003：从账本事实重建界面](docs/adr/0003-ledger-facts.md)
  - [0004：通过新版本撤销一次账本操作](docs/adr/0004-revert-a-ledger-operation.md)
  - [0005：用内容寻址的快照保存账本版本](docs/adr/0005-content-addressed-ledger-snapshots.md)
  - [0006：分类可以独立于订阅存在](docs/adr/0006-subscription-category-identity.md)
  - [0007：字段模板独立于分类](docs/adr/0007-field-templates-independent-of-categories.md)
  - [0008：终身购买金额计入实付和现金流水](docs/adr/0008-lifetime-purchase-in-cash-reports.md)
  - [0009：写入疑似凭据前要求再次确认](docs/adr/0009-confirm-suspected-credentials-before-writing.md)
- [MIT License](LICENSE)
