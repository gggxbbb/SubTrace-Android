# SubTrace 隐私政策 / Privacy Policy

[中文](#隐私政策) | [English](#privacy-policy)

---

## 隐私政策

**生效日期**：2026 年 12 月 1 日  
**最后更新日期**：2026 年 12 月 26 日\
**应用名称**：SubTrace  
**Android 应用包名**：`icu.gxb.subtrace`  
**开发者**：gggxbbb

### 1. 概述

SubTrace 是一款仅在本地设备运行的个人订阅账本应用。我们高度重视并保护您的隐私。本隐私政策旨在清晰说明本应用对数据的处理方式、所使用的系统权限、数据安全措施以及您的控制权。

**SubTrace 不会收集、追踪或出售您的个人数据或使用数据。账本保存在本机。您可以主动选择将日程写入系统日历，或将备份和报表导出到指定位置。**

### 2. 数据收集与共享声明（对应 Google Play 数据安全说明）

- **不收集任何用户数据**：本应用无需注册或登录账号，不会将任何个人信息、财务或订阅账目内容、应用活动记录、位置信息、设备或其他标识符、崩溃日志或诊断信息传输离开您的设备。
- **用户控制的数据访问**  您授权写入系统日历的内容可供具有相应权限的应用读取。您选择的日历或文件存储服务可能按其设置同步信息。
- **无第三方追踪或广告 SDK**：本应用未集成任何广告、数据分析、用户画像、归因或崩溃上报 SDK。

### 3. 本地数据处理与存储

您在 SubTrace 中创建和管理的所有内容均**仅在您的设备本地处理并存储**，包括：

- 订阅条目（含自行填写的商户、账号标识、服务网址及备注）、字段模板及其填写内容、服务模板、预算、付款与退款记录、商户余额、服务周期及账本版本历史（存储在应用私有 JSONL 账本文件中）；
- 自定义订阅图标、汇率配置、基准币种、业务时区、提醒时间及界面偏好；
- 本机提醒设置、提醒计划（含显示所需的订阅名称、日期及账本事项标识）、通知投递和用户操作记录、已关联应用的本地名称/图标缓存及汇率刷新状态（存储在应用私有本地存储中）。提醒诊断同样保存在本机，记录运行状态、测试渠道、计划时刻、触发时间、发布请求时间和用户确认时间。

本应用不会将这些数据上传至开发者服务器。

### 4. 权限与系统能力说明

SubTrace 遵循最小权限原则，仅在您使用相应本地功能时调用以下系统能力：

1. **已安装应用可见性（`<queries>`，应用关联功能）**  
   SubTrace **未申请** `QUERY_ALL_PACKAGES` 权限，用于应用关联的查询范围仅包含桌面可启动应用（`ACTION_MAIN` / `CATEGORY_LAUNCHER`）。当您主动选择将某笔订阅关联到已安装应用时，系统仅在本地读取应用名称和系统图标供您选择，并仅在本地缓存所选关联应用的图标与名称。已安装应用列表不会被收集、共享或传输至设备外部。
2. **通知权限（`POST_NOTIFICATIONS`，可选）**  
   仅用于通过 Android 闹钟（AlarmManager）及本地后台任务（WorkManager）在您的设备上发送订阅到期、权益变更、标准价变化等提醒和测试通知。通知可包含订阅名称、事项类型和日期，锁屏显示、声音和横幅由系统通知设置控制。本应用不使用任何远程推送服务（如 FCM）。
3. **闹钟授权与重启恢复（`SCHEDULE_EXACT_ALARM`，可选，以及 `RECEIVE_BOOT_COMPLETED`）**\
   在 Android 12 及以上版本，您可主动开启准时提醒并通过系统设置授权。您可以随时在应用中关闭准时提醒或在系统设置中撤销授权，应用下次获得执行机会时会使用普通闹钟调度。设备重启、应用更新及时间变化后，应用收到系统事件即可重新安排本机提醒。「检查提醒」在本机读取可用的系统通知、闹钟授权和电源管理状态，并支持打开系统设置进行调整。
4. **系统日历（可选）**
   - 默认关闭同步。您确认开启并授予日历读写权限（`READ_CALENDAR`、`WRITE_CALENDAR`）后，应用在 Android 上创建本机 SubTrace 账户及只读的「订阅提醒」日历。该账户用于标识日历归属，无需登录。应用只查询和维护专属日历中的日程和提醒。
   - 应用将当前账本中今天和未来的订阅名称、事项类型、时间、日程标识及提醒设置写入系统日历，并随账本变更更新。其他拥有日历读取权限的应用也可能读取这些信息。日历提醒由日历应用发送。
   - 同步关闭时，您也可以在订阅详情通过 `ACTION_INSERT` 将通用标题「核对订阅」及起止时间交给日历应用。由您选择账户并保存，云端日历账户可能按其设置同步日程。
5. **系统图片选择器与文件选择器（Photo Picker / SAF）**\
   当您为订阅挑选自定义图片，或手动导出及导入 JSONL 账本备份与 CSV 报表时，本应用通过 Android 系统选择器访问您明确指定的图片或文件。定时备份需要您主动授权一个目录，应用在该目录内创建及验证备份，并按您设置的保留数量清理此前由本应用创建且已经验证的备份。您可以关闭定时备份或撤销目录授权。应用无需申请广泛的文件存储读写权限。
6. **网络访问权限（`INTERNET`，仅用于可选的外币汇率获取）**\
   - **默认离线**：您需要在本机授权当前账本的汇率接口联网，随后主动获取报价或开启外币每日自动更新，应用才会发起汇率网络请求。导入的不同账本或不同汇率来源需要重新授权，您可以随时撤销授权。
   - **触发条件与请求内容**：应用向默认公共汇率接口（[ExchangeRate-API](https://www.exchangerate-api.com)，`https://open.er-api.com/v6/latest/{base}`）或您授权的自定义 HTTPS 接口发起 `GET` 请求。请求地址包含三位基准币种代码（例如 `CNY`、`USD`）。如您为自定义接口填写令牌，应用通过 HTTPS 请求头或您配置的 `{token}` 地址变量向该接口发送令牌。令牌通过 Android Keystore 密钥加密后保存在本机私有存储中，不写入账本或备份。汇率请求不会发送订阅内容或设备标识符。
   - **第三方服务端说明**：与任何标准网络请求一样，上述第三方汇率服务提供方（或您自行配置的接口服务端）可能会按其自身隐私政策接收常规网络层元数据（例如 IP 地址、请求时间等）。如您希望应用完全不产生任何网络流量，可全程使用手动汇率并保持自动更新关闭。

7. **桌面小组件（可选）**
   - 添加小组件后，桌面应用会收到近期事项的日期和类型。订阅名称默认隐藏。您可以在设置中允许本机桌面显示当前账本的订阅名称，也可以随时关闭。能看到桌面的人也能看到小组件中的内容。

### 5. 数据安全措施

- **系统沙盒隔离**：所有由应用管理的本地数据均存放在 Android 应用私有存储目录中，受操作系统沙盒机制及您的设备级安全机制（如锁屏密码与系统文件级加密）保护。
- **疑似凭据检查**　应用未对账本额外加密。请勿保存密码、私钥、API 密钥或恢复码。应用在本机检查手工输入、导入的备份和将要写回的历史记录，发现疑似凭据时要求再次确认。已经保存的内容可能保留在账本历史和导出的备份中。
- **禁用自动云备份与自动迁移**：本应用显式禁用了 Android 系统自动云备份（`allowBackup="false"`）及设备间自动数据提取规则（`data_extraction_rules.xml`），防止您的账本数据在未经您主动操作的情况下被自动同步至云端。
- **传输加密**：可选的汇率获取功能强制使用 HTTPS（TLS），校验域名解析及实际连接地址，拒绝非公网地址和 HTTP 重定向，并限制响应体大小及请求时间。
- **备份与导出文件的安全提示**：默认 JSONL 账本备份与 CSV 报表为明文文件。备份包含已提交的账本历史。您可选择使用 age 口令加密账本备份。加密和解密均在本机执行。定时加密备份的口令通过 Android Keystore 密钥加密后保存在本机私有存储中，账本与导出文件仅保存备份加密设置。请妥善保管口令。手动导出和定时备份均写入您授权的位置。如果您选择由云盘提供方管理的目录，提供方可能按其设置同步备份文件。

### 6. 数据保留与删除政策

- **本机账户与数据留存**  日历同步使用的 Android 账户只存在于本机。开发者不在服务器上保存您的账本或日程。
- **本地留存期限**：您的账本与设置数据仅保留在您的设备本地，直至您主动修改或删除。
- **如何删除全部数据**：
  - 您可随时在应用内编辑或删除单条订阅记录及关联信息；
  - 如需彻底删除应用在本地保存的全部数据，请前往 Android **系统设置 > 应用 > SubTrace > 存储和缓存 > 清除存储空间**，或直接卸载 SubTrace；
  - 存放在设备共享存储或云盘的手动导出文件和定时备份独立于应用私有目录。定时备份在下一份备份写入并校验成功后，按照您设置的数量清理本应用此前创建且已经验证的旧备份。您也可以自行管理或删除这些文件。
  - 在「设置 → 通知 → 系统日历」关闭同步可移除本机 SubTrace 账户及专属日历。撤回权限会中断更新。手动保存的一次性日程由您在相应日历中修改或删除。

### 7. 儿童隐私

SubTrace 并非面向儿童设计的应用，且不会有意或无意地收集任何年龄段用户（包括 13 周岁以下儿童或您所在司法管辖区规定之法定数字同意年龄以下的未成年人）的个人信息。

### 8. 您的隐私权利

由于 SubTrace 不收集、不上传也不在服务器端保存任何个人数据，开发者不持有您的任何个人信息。无论您受何种隐私法规保护（包括但不限于 GDPR、CCPA/CPRA、中华人民共和国个人信息保护法等），您均可在设备本地直接、即时地行使访问、导出（JSON/CSV）、更正和完全删除数据的全部权利。

### 9. 隐私政策的变更

如因应用功能调整或合规要求需要更新本隐私政策，我们将在本页面发布更新后的版本，并同步更新顶部的“最后更新日期”。重大变更将在生效前通过更新说明提示您。

### 10. 联系我们

如果您对本隐私政策或 SubTrace 的隐私保护有任何疑问、建议或反馈，请通过以下方式联系开发者：

- **开发者**：gggxbbb
- **隐私联系邮箱**：<gggxbbb@gmail.com>
- **问题反馈（GitHub Issues）**：<https://github.com/gggxbbb/SubTrace-Android/issues>

---

## Privacy Policy

**Effective Date:** December 1, 2026  
**Last Updated:** December 26, 2026\
**Application:** SubTrace  
**Android Package Name:** `icu.gxb.subtrace`  
**Developer:** gggxbbb

### 1. Overview

SubTrace is a local-first personal subscription ledger app that operates directly on your device. We respect and protect your privacy. This Privacy Policy explains how SubTrace handles data, what system permissions it uses, how local data is protected, and how you control your data.

**SubTrace does not collect, track, or sell personal or usage data. Your ledger stays on your device. You can choose to write events to the system calendar or export backups and reports to a location you select.**

### 2. Data Collection & Sharing (Google Play Data Safety Alignment)

- **No Data Collected**  SubTrace requires no registration or sign-in and does not transmit any personal information, financial or subscription records, app activity, location data, device or other identifiers, crash logs, or diagnostics off your device.
- **Access you control**  Apps with calendar access may read events you authorize SubTrace to write. Calendar or file storage services you choose may synchronize data according to their settings.
- **No Third-Party Tracking or Ad SDKs:** SubTrace contains no advertising, analytics, profiling, attribution, or crash-reporting SDKs.

### 3. On-Device Data Processing & Storage

All information you create and manage in SubTrace is **processed and stored exclusively on your device**, including:

- Subscription entries (including merchant names, account labels, service URLs and notes entered by you), field templates and their values, service templates, budgets, payment and refund records, merchant balances, billing periods, and ledger version history (stored in the app's private local JSONL ledger file).
- Custom subscription icons, exchange rate settings, base currency configuration, business timezone, reminder timing, and presentation preferences;
- Device-specific reminder preferences, reminder schedules (including subscription names, dates, and ledger item identifiers needed for display), notification delivery and user action records, locally cached names/icons of linked apps, and exchange rate refresh status (stored in app-private local storage). Reminder diagnostics are also stored on-device and record operational status, test channels, scheduled times, trigger times, publication request times, and user confirmation times.

None of this data is transmitted to the developer.

### 4. Permissions & System Capabilities

SubTrace follows the principle of least privilege and uses the following Android capabilities only when needed for local functionality:

1. **Installed Apps Visibility (`<queries>`, App Linking Feature)**  
   SubTrace does **not** request the `QUERY_ALL_PACKAGES` permission. The scope of app-linking queries (`ACTION_MAIN` / `CATEGORY_LAUNCHER`) includes only launchable apps when you choose to link a subscription to an installed app. This is used solely on-device to display app names and system icons for your selection and to cache the selected app's label/icon locally. Your installed apps list is never collected, shared, or transmitted off your device.
2. **Notifications (`POST_NOTIFICATIONS`, Optional)**  
   Used solely to deliver reminders about subscription expiry, entitlement changes, and standard price changes, as well as test notifications, via Android AlarmManager and WorkManager on your device. Notifications may include subscription names, item types, and dates. Lock-screen display, sound, and banners depend on system notification settings. No remote push notification service (such as FCM) is used.
3. **Alarm Authorization & Restart Recovery (`SCHEDULE_EXACT_ALARM`, Optional, and `RECEIVE_BOOT_COMPLETED`)**\
   On Android 12 or later, you can enable precise reminders and grant authorization in system settings. You can disable precise reminders in the app or revoke authorization in system settings at any time. The app will use standard alarm scheduling the next time it runs. The app reschedules local reminders when it receives system events following device restart, app updates, and time changes. The reminder check page reads available system notification, alarm authorization, and power management status on your device and provides access to system settings.
4. **System Calendar (Optional)**
   - Sync is off by default. When you confirm and grant calendar access (`READ_CALENDAR` and `WRITE_CALENDAR`), SubTrace creates a local Android account and a read-only calendar called “订阅提醒” (Subscription reminders). The account identifies the calendar owner and requires no sign-in. SubTrace reads and maintains events and reminders only in its own calendar.
   - SubTrace writes subscription names, event types, times, event identifiers, and reminder settings for today and future dates to the system calendar. Changes to the current ledger update these entries. Other apps with calendar access may read them. Your calendar app delivers calendar alerts.
   - With sync off, you can use `ACTION_INSERT` from subscription details to send the generic title “核对订阅” (Check subscription) and the start and end times to a calendar app. You choose the account and save the event. A cloud calendar account may sync it according to its settings.
5. **System Photo Picker & Document Picker (Photo Picker / SAF)**\
   When selecting a custom subscription icon or manually exporting or importing JSONL backups and CSV reports, SubTrace uses Android's system pickers to access the image or file you choose. Scheduled backups require you to authorize a specific directory. In that directory, the app creates and verifies backups and removes older verified backups it created according to your retention setting. You can disable scheduled backups or revoke directory access. The app requires no broad storage permissions.
6. **Internet Access (`INTERNET`, Optional Exchange Rate Fetching Only)**\
   - **Offline by Default:** Exchange requests require authorization on your device for the current ledger and exchange-rate source, followed by a manual quote request or enabled daily updates. Importing a different ledger or source requires renewed authorization. You can revoke authorization at any time.
   - **What Is Sent:** The app sends an HTTPS `GET` request to the default public exchange rate provider ([ExchangeRate-API](https://www.exchangerate-api.com), `https://open.er-api.com/v6/latest/{base}`) or a custom endpoint you authorize. The URL includes the three-letter base currency code (e.g., `CNY`, `USD`). If you provide a token, it is sent to that endpoint in the HTTPS request header or using your configured `{token}` URL placeholder. The token is encrypted with an Android Keystore key and kept in app-private local storage, outside the ledger and backup files. Exchange requests do not include subscription records or device identifiers.
   - **Third-Party Endpoint Notice:** As with any standard HTTPS request, the third-party exchange rate provider (or your custom endpoint) may receive standard network metadata (such as your IP address and request timestamp) governed by its own privacy policy. If you prefer strictly zero network traffic, use manual exchange rates and keep automatic updates disabled.

7. **Home screen widget (optional)**
   - When you add the widget, your launcher receives the dates and types of upcoming events. Subscription names are hidden by default. You can allow the launcher on this device to display names from the current ledger and turn this setting off at any time. Anyone who can see your home screen can see the widget's contents.

### 5. Data Security

- **OS Sandboxing:** All app-managed local data is stored within Android's app-private sandbox and protected by the operating system's sandboxing and your device-level security (such as screen lock and Android file-based encryption).
- **Suspected credentials.** SubTrace adds no encryption to the local ledger. Please avoid saving passwords, private keys, API keys, or recovery codes. The app checks manual input, imported backups, and data being written back from history on your device. It asks you to confirm any suspected credentials. Saved content may remain in ledger history and exported backups.
- **Cloud Backup & Auto-Transfer Disabled:** Android Auto Backup (`allowBackup="false"`) and automatic device-to-device data extraction (`data_extraction_rules.xml`) are explicitly disabled so your ledger data is not automatically synced to cloud storage without your action.
- **Encryption in Transit:** Optional exchange rate requests require HTTPS (TLS), verify DNS resolution and the connected address, reject non-public addresses and HTTP redirects, and enforce response size and request time limits.
- **Backup and Export Files:** Default JSONL ledger backups and CSV reports are plain-text files. Backups contain the committed ledger history. You can choose age passphrase encryption for ledger backups. Encryption and decryption take place on your device. The passphrase for scheduled encrypted backups is encrypted with an Android Keystore key and stored in the app's private local storage. The ledger and backup files store the encryption preference. Please keep your passphrase secure. Manual exports and scheduled backups are written to locations you authorize. If you choose a directory managed by a cloud storage provider, that provider may synchronize the backup files according to its settings.

### 6. Data Retention & Deletion Policy

- **Local account and data retention**  The optional Android calendar account exists only on your device. The developer does not store your ledger or calendar events on a server.
- **On-Device Retention:** Your ledger data remains on your device only for as long as you choose to keep it.
- **How to Delete Your Data:**
  - You can edit or delete individual subscription entries inside the app at any time.
  - To permanently delete all app-managed local data, go to Android **Settings > Apps > SubTrace > Storage & cache > Clear storage**, or uninstall SubTrace.
  - Manually exported files and scheduled backups in shared device storage or cloud drives remain independent of the app's private storage. After a new scheduled backup is written and verified, older verified files created by the app are removed according to your retention setting. You can also manage or delete these files yourself.
  - Turn off sync in Settings → Notifications → System calendar to remove the local SubTrace account and its calendar. Revoking calendar access interrupts updates. You can edit or delete manually saved one-time events in the calendar where you saved them.

### 7. Children's Privacy

SubTrace is not directed to children and does not knowingly or unknowingly collect personal information from anyone, including children under 13 (or the applicable minimum age of digital consent in your jurisdiction, such as 13–16 in the EEA/UK).

### 8. Your Privacy Rights

Because SubTrace collects no personal data and maintains no server-side storage, the developer holds no personal information about you. Regardless of applicable privacy laws (including GDPR, CCPA/CPRA, PIPL, and others), you exercise direct, immediate control on your device to access, export (JSON/CSV), modify, and permanently delete all of your local data.

### 9. Changes to This Privacy Policy

If future updates to the app or legal requirements necessitate changes to this Privacy Policy, the revised policy will be posted at this location with an updated "Last Updated" date. Material changes will be highlighted in release notes when applicable.

### 10. Contact Us

If you have any questions, requests, or concerns regarding this Privacy Policy or SubTrace's privacy practices, please contact the developer:

- **Developer:** gggxbbb
- **Privacy Contact Email:** <gggxbbb@gmail.com>
- **Issue Tracker (GitHub Issues):** <https://github.com/gggxbbb/SubTrace-Android/issues>
