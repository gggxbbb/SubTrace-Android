# SubTrace 在国产 Android 系统上的提醒可靠性

调研日期为 2026 年 12 月 23 日。代码依据为 `02fa863`，适用于可运行 SubTrace Android 包的系统，应用最低支持 Android 8.0，目标 API 为 36。[构建配置](../../app/build.gradle.kts#L35-L36)

建议把提醒安排在用户仍能采取行动的时间。按[账本术语](../../GLOSSARY.md#L69)，5 月 1 日到期的订阅最后一个有效日是 4 月 30 日。对于用户标记为重要的订阅，建议在 4 月 30 日早上提示「明天到期」，当天傍晚仍待处理时再汇总一次。5 月 1 日的消息用于核对续费结果。商户实际扣款时刻和取消截止时间可能更早，只有日期时，文案只写已知日期与「预计」。

建议由系统安排本地定时提醒。WorkManager 定期核对遗漏，应用回到前台时再检查一次。对不能错过的事项，用户可以额外保存一条系统日历提醒。沿用[本地账本与设备私有状态的边界](../../README.md#L64-L71)。下文新增的时间、频次和验收指标均为设计建议。

## 本地提醒实现与验证

P0 由[提醒计划](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderPlan.kt)统一计算时刻、静默时段和补发条件。[设备状态](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderDevice.kt)在账本写入前使旧计划失效，保存当前计划和本机操作。[闹钟接收器](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderAlarms.kt)与[后台任务](../../app/src/main/java/icu/gxb/subtrace/platform/RenewalReminders.kt)共用发布记录。近期页展示待处理事项，用户可以稍后处理或关闭本期提醒。

P1 提供[订阅重要提醒和系统日历入口](../../app/src/main/java/icu/gxb/subtrace/ui/SubscriptionReminders.kt)、[提醒检查页](../../app/src/main/java/icu/gxb/subtrace/ui/ReminderCheckScreen.kt)及[本机诊断](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderDiagnostics.kt)。应用用通用标题打开日历，用户在日历中选择账户并决定是否保存。

2026 年 12 月 23 日在 Android 16 模拟器上开启准时提醒，预约两分钟后的重要渠道测试，返回桌面、熄屏并终止后台应用进程。系统在目标时刻后 27 毫秒启动接收器进程，应用在目标时刻后 1.365 秒记录触发，1.414 秒记录发布请求。随后在系统通知栏查看并确认了通知。这是一次模拟器观测，适用范围仅限该次测试。模拟器缺少能接收日程的应用，日历验证范围为预填参数、确认界面和旧日程检查提示。

## 调研时的提醒机制与遗漏原因

新订阅默认在到期前七天、三天和当天提醒，计划时刻默认为设备当地时间 09:00。任务延迟后，每个事项只补最近适用的一次。到期后提醒默认关闭，开启后，仍符合条件的事项可在到期后七天内补发一次。预购权益生效、暂停结束及套餐变更等事项在日期过去后可能直接退出候选范围。待补录金额按指定日期单独处理。[订阅默认值](../../app/src/main/java/icu/gxb/subtrace/domain/Models.kt#L63)、[提醒策略](../../app/src/main/java/icu/gxb/subtrace/domain/ReminderPolicy.kt#L6)、[补发计算](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderTiming.kt#L16-L28)、[事项查询](../../app/src/main/java/icu/gxb/subtrace/data/eventlog/LedgerQueries.kt#L131-L210)

程序使用 WorkManager 一次性延时任务，每次执行时先读取账本，再安排下一个提醒时刻。读取失败且重试耗尽时，后续任务可能中断。启动应用、修改账本或提醒设置、设备时间与时区变化可以重新触发扫描。恢复前台的权限检查仅在通知从关闭变为开启时追加扫描。[任务安排及恢复](../../app/src/main/java/icu/gxb/subtrace/platform/RenewalReminders.kt#L66-L97)、[执行及重试](../../app/src/main/java/icu/gxb/subtrace/platform/RenewalReminders.kt#L126-L149)、[权限恢复](../../app/src/main/java/icu/gxb/subtrace/platform/RenewalReminders.kt#L161-L176)、[启动入口](../../app/src/main/java/icu/gxb/subtrace/MainActivity.kt#L86)、[账本修改入口](../../app/src/main/java/icu/gxb/subtrace/LedgerViewModel.kt#L20)

目前所有事项使用默认重要性的通知渠道，更新已展示的通知时保持静音。`notify()` 返回后，程序就会记录本次发布。用户划除后，同一提醒不会再次出现，下一次计划提醒会替换较早的通知。程序无法据此确认用户看到或处理了通知。近期页已经使用同一套日程查询。[通知渠道](../../app/src/main/java/icu/gxb/subtrace/platform/RenewalReminders.kt#L100-L115)、[投递去重](../../app/src/main/java/icu/gxb/subtrace/platform/LedgerReminderDelivery.kt#L91-L104)、[通知呈现](../../app/src/main/java/icu/gxb/subtrace/platform/LedgerReminderDelivery.kt#L149-L178)、[近期日程](../../app/src/main/java/icu/gxb/subtrace/ui/RecentAgenda.kt#L36-L49)

现有测试覆盖跨日延迟、通知显示及划除后的去重。国产手机长时间待机、重启、后台受限时的任务实际执行情况，以及通知是否发出横幅或声音，还需要在对应厂商系统中实测。[时间计算测试](../../app/src/test/java/icu/gxb/subtrace/platform/ReminderTimingTest.kt#L13-L46)、[通知集成测试](../../app/src/androidTest/java/icu/gxb/subtrace/platform/PlatformIntegrationTest.kt#L296-L341)

## 提醒如何在应用进程退出后执行

| 设备状态 | 系统行为与设计依据 |
| --- | --- |
| 应用进程被回收 | 系统保存通过 `PendingIntent` 注册的闹钟，触发时可启动接收方。仅依赖进程内监听器的闹钟可能随进程消失。[AlarmManager](https://developer.android.com/reference/android/app/AlarmManager?hl=en) |
| 熄屏、Doze 或长期未使用 | WorkManager 的初始延迟是最短等待时间。普通任务会受维护窗口影响。允许空闲时执行的闹钟仍有频次限制，Android 给出的受限待机分组参考额度为每日一次闹钟，额外的傍晚提醒也可能延迟。[任务时间](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)、[电源管理配额](https://developer.android.com/topic/performance/power/power-details) |
| 用户把后台活动设为「受限」 | 厂商决定实际限制。Android 开源系统可以同时阻止闹钟和后台任务。目标 API 33 及以上的应用还可能延迟收到开机广播。[后台限制](https://developer.android.com/topic/performance/background-optimization) |
| 用户在应用详情中强行停止 | Android 15 起会取消应用的全部 `PendingIntent`。等用户再次激活应用后，重建计划并显示遗漏事项。要把这个场景和从最近任务划走应用分开验证。[Android 15 停止状态](https://developer.android.com/about/versions/15/behavior-changes-all) |
| 关机与重启 | 关机会清除已注册闹钟。WorkManager 自带跨重启恢复机制。当前 Debug 合并清单已有 WorkManager 的 `RescheduleReceiver` 和开机广播权限。新增的提醒闹钟需由 SubTrace 自行重建。[闹钟生命周期](https://developer.android.com/reference/android/app/AlarmManager?hl=en)、[WorkManager 持久任务](https://developer.android.com/develop/background-work/background-tasks/persistent) |

### 提前准备，到点直接发布

1. **生成本机提醒计划。** 在账本提交、撤销、导入、切换和提醒设置变更后，复用 [LedgerQueries.notices](../../app/src/main/java/icu/gxb/subtrace/data/eventlog/LedgerQueries.kt#L131-L210) 与 [ReminderProof](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderProof.kt#L10-L24)。提前准备未来 14 天可执行的提醒，另记窗口外最近一个需要重新计算的时刻。按设备当地时间选择时刻，换算为账本业务日期后判断资格。计划只存在设备私有目录，保留必要的显示内容、版本和跳转凭据。
2. **只预约下一个有事项的时刻。** 相同时刻合并唤醒，采用 `RTC_WAKEUP`、指向应用内部接收器的不可变 `PendingIntent` 和一次性 `setAndAllowWhileIdle()`。Android 12 及以上在没有省电限制时通常允许最多一小时偏差。仅当用户明确需要指定分钟提醒时，提供「准时提醒」选项。Android 12 及以上检查 `canScheduleExactAlarms()`，经用户授权后用 `setExactAndAllowWhileIdle()`。Android 14 上符合条件的新安装默认缺少该授权。按 [Android 闹钟文档](https://developer.android.com/develop/background-work/services/alarms)和 [Google Play 权限政策](https://support.google.com/googleplay/android-developer/answer/16558241?hl=en)，选用用户授权的 `SCHEDULE_EXACT_ALARM`，避开面向核心闹钟、计时器和日历用途的 `USE_EXACT_ALARM`。
3. **让接收器只做短操作。** 核对计划版本、有效时间、已确认状态和通知权限，安排下一次唤醒并直接发布有效内容。写账本前将旧计划标为待重建，提交成功后原子替换，进程中途退出或版本不匹配时交给后台重新计算，避免发出错误扣款提示。完整账本读取和历史计算留给后台任务。项目 [ADR 0010](../adr/0010-jsonl-ledger-event-journal.md#L30-L38) 的 Debug 模拟器实测中，1 万条事件启动编译耗时 21.20 秒，5 万条耗时 137.96 秒。[广播接收器](https://developer.android.com/reference/android/content/BroadcastReceiver#goAsync()) 通常只有约 10 秒执行时间，`goAsync()` 同样受限。
4. **独立检查遗漏。** 预约最近一次重要提醒时，同时登记一个唯一的 WorkManager 延时任务，最早在目标时刻 30 分钟后检查该次发布记录。已发布或已失效就结束，仍待发送就补发。再用一个固定名称的周期任务每 12 小时检查计划是否中断。系统可能同时延迟这两类任务，30 分钟是检查起点。[WorkManager 调度规则](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
5. **在环境变化后修复计划。** 回到前台、重启解锁、应用更新、时间或时区调整、权限恢复时重新核对。相同设置只保留一个有效计划，旧回调按版本失效。撤销精确闹钟权限会终止应用并取消精确闹钟，下一次获得执行机会时重建普通闹钟。保留跨日补发规则，同一事项只发最新有效提醒，多个遗漏合成一条摘要。[授权变动](https://developer.android.com/develop/background-work/services/alarms)、[补发测试](../../app/src/test/java/icu/gxb/subtrace/platform/ReminderTimingTest.kt#L11-L47)

### 模块职责

账本查询负责判断哪些权益、预计扣款和待补录金额符合条件。单独的提醒计划生成器接收查询结果、用户偏好、本机处理记录和当前时间，输出下一次时间及有效事项。Android 平台层负责注册闹钟、修复计划、发布通知和记录执行结果。Compose 界面展示状态并提交用户操作。这样可以分别验证日期计算、设备调度和界面行为，继续沿用[账本事实与展示分离的约定](../adr/0003-ledger-facts.md)。

## 用户忽略第一次提醒后如何处理

当前版本已经可以在「编辑订阅 → 到期提醒」勾选「提前 1 天」，也可以在「设置 → 通知」调整当地提醒时刻、开启到期后补发。[订阅表单](../../app/src/main/java/icu/gxb/subtrace/ui/Subscriptions.kt#L359-L376)、[通知设置](../../app/src/main/java/icu/gxb/subtrace/ui/HistorySettings.kt#L685-L702)

建议保留用户已经选择的天数，按订阅提供「重要提醒」选项。启用时展示将新增的时间，用户确认后才生效。以本地时间和账本时区相同、5 月 1 日到期为例。

| 时间 | 普通提醒 | 用户开启重要提醒后 |
| --- | --- | --- |
| 4 月 24 日、28 日 09:00 | 按已选天数汇总近期事项 | 沿用普通提醒 |
| 4 月 30 日 09:00 | 仅在已选「提前 1 天」时提醒 | 显示「明天到期」或「明天预计首次扣款」。同一时刻合并重复项 |
| 4 月 30 日 19:00 | 当天提醒结束 | 仅对仍待处理的重要事项再提醒一次。早间提醒迟到时，距离上一次不足 4 小时就合并或跳过 |
| 5 月 1 日及以后 | 遵循「当天」和「到期后提醒」设置 | 按实际情况提示「今天到期」或「请核对是否已扣款」，结束前一天的重复提醒 |

**控制打扰。** 每项每天最多两次自动提醒。用户可以调整第二个时刻和静默时段。用户主动要求的「稍后提醒」替代相邻的自动提醒。多个事项一起到达时发一条摘要，单项直达详情，多项进入「近期」待处理列表。摘要里区分预计扣款、已确认到期和待补录金额。Android 15 引入连续通知冷却机制，短时间多次通知可能被降低音量、振动和视觉提示。[Android 通知冷却](https://developer.android.com/develop/ui/compose/notifications#cooldown)

**把处理权交给用户。** 建议单项通知提供「登记续费／补录金额」「稍后提醒」「本期不再提醒」。保留锁屏隐私设置，敏感操作进入应用确认。通过 [删除通知回调](https://developer.android.com/reference/android/app/Notification.Builder#setDeleteIntent(android.app.PendingIntent)) 记录用户划除，当次保持静默，下一次仅按事先确认的计划触发。查看详情后退出仍保留待处理项。「本期不再提醒」只关闭该事项当前周期的后续提示。用户登记付款、调整权益、归档或更正记录后，依据新账本撤销或替换旧提醒。所有按钮执行前重新核对凭据，预计扣款始终由用户确认后才登记为实付。[预计续费日](../../GLOSSARY.md#L103-L105)、[凭据校验](../../app/src/main/java/icu/gxb/subtrace/platform/ReminderProof.kt#L14-L26)

**统一去重。** 保留[现有到期事项标识](../../app/src/main/java/icu/gxb/subtrace/platform/LedgerReminderDelivery.kt#L25-L40)，同一周期下分别记录首提醒、傍晚提醒和用户指定的稍后提醒。账本版本用于判断内容有效性，修改备注等无关事件不会重新响铃。闹钟、后台任务和前台核对共用一个串行发布入口。每个计划时刻使用稳定通知标识，重复回调只刷新内容。通知权限关闭时只记录阻塞原因。设备本地保存已请求发布、已划除、已打开、稍后提醒和本期关闭状态。账本导入另一台设备时独立建立计划。

**保留应用内入口。** 「近期」页突出列出尚待处理的事项，底部导航显示数量。用户开启重要提醒时，提供独立的高重要性渠道（`IMPORTANCE_HIGH`），说明声音和横幅会受系统设置影响。普通事项继续使用既有渠道。Android 8 起渠道重要性创建后由用户控制，已有渠道被用户关闭时尊重该选择。Android 13 起检查通知运行时权限。[通知渠道](https://developer.android.com/develop/ui/compose/notifications/channels)、[通知权限](https://developer.android.com/develop/ui/compose/notifications/notification-permission)

## 国产系统的提醒检查页

在「设置 → 通知」增加「检查提醒」。先显示应用通知总开关、各渠道状态、精确提醒授权、可读取的后台限制、下次计划时刻、上次实际触发和发布时刻。厂商独有开关无法可靠读取时显示「请在系统设置核对」。优先打开 [Android 渠道设置](https://developer.android.com/reference/android/provider/Settings#ACTION_CHANNEL_NOTIFICATION_SETTINGS) 或应用详情页，再提供下表关键词。按实际问题给出单个应用的操作建议，说明对电量的影响。[后台限制查询](https://developer.android.com/reference/android/app/ActivityManager#isBackgroundRestricted())、[电池优化豁免的适用条件](https://developer.android.com/training/monitoring-device-state/doze-standby)

| 系统 | 在对应固件中优先核对的项目 |
| --- | --- |
| 小米、Redmi 澎湃 OS | 搜索「自启动」「后台自启动」。小米说明应用自启动默认受限，可按应用授权。另查「闹钟和提醒」。[小米自启动管理](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1624)、[Android 14 适配](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1718) |
| OPPO、一加的 ColorOS | 搜索「应用耗电管理」「允许后台活动」「自启动」。OPPO 的 ColorOS 14、15 支持资料把后台活动放在电池设置，其他版本入口可能在应用设置。国内一加具体路径需按机型复核。[OPPO 支持](https://support.oppo.com/en/answer/?aid=2167255) |
| vivo、iQOO 的 OriginOS | 核对悬浮或锁屏通知、自启动、后台耗电管理。仅夜间延迟时检查睡眠模式。以 vivo 官方说明作为排查依据，iQOO 各版本需实测。[vivo 支持](https://kefu.vivo.com.cn/robot/imgmsgData/3dfcdb616d0542b4baa4e9ead6d75c5e/index_1.html) |
| 荣耀 MagicOS | 检查应用启动管理中的手动管理、自启动和后台活动。消息已在通知栏但没有声音时，再检查通知类别、横幅、锁屏和免打扰。[荣耀支持](https://www.honor.com/cn/support/content/zh-cn00685514/) |
| 华为 EMUI 和可运行 Android 应用的系统 | 搜索「应用启动管理」，手动检查允许自启动和后台活动。日历提醒另有通知方式及默认时间。[华为启动管理](https://consumer.huawei.com/cn/support/content/zh-cn00414587/)、[华为日历](https://consumer.huawei.com/cn/support/content/zh-cn15769022/) |
| realme UI | 在应用电池用量中核对允许后台活动和自动启动。资料来自海外支持页，国内固件按实际名称展示。[realme 支持](https://www.realme.com/in/support/kw/doc/2083586?articleIndex=8&queryId=b9315d60d21a47459ea616c4eb81ba00) |

提供两项相互独立的自检。**立即测试通知**使用实际渠道发布通用文案，让用户核对横幅和声音。**锁屏定时测试**使用正式调度路径，安排两分钟后的测试，由用户返回桌面并锁屏，记录计划时刻、接收广播、调用发布及用户确认的时间。普通模式显示可能的延迟，两分钟只是目标时刻。诊断记录只留在本机，省略订阅名称、金额、账户和备注。

| 观察到的现象 | 下一步排查 |
| --- | --- |
| 立即测试正常，锁屏后迟迟没有触发记录 | 检查计划是否已注册、是否发生重启、精确提醒权限是否被撤销、应用是否受后台限制 |
| 已触发但没有请求发布 | 查看计划版本、通知权限、用户确认记录、任务异常和补发条件 |
| 已请求发布，用户没有注意到 | 核对通知栏是否存在该消息，以及声音、横幅、锁屏、免打扰和系统分类。应用仅将用户主动操作记作确认 |

## 重要事项的独立提醒

**日历由用户选择。** 在详情页提供「添加到系统日历」。用 `ACTION_INSERT` 预填一条有具体时间的一次性日程，默认标题「核对订阅」，时间选在到期前一天，由用户在日历中核对通知时间、日历账户和保存结果。这样无需申请日历读写权限，保存后的提醒由日历应用负责。标准接口缺少通用的提醒分钟数和保存结果保证，界面只提示已打开日历。预先检查设备能否处理该请求。日程复制后独立存在，用户续费或改期时提示同步检查旧日程。[Android 日历接口](https://developer.android.com/identity/providers/calendar-provider)、[荣耀个人事务中心](https://www.honor.com/cn/support/content/zh-cn15847128/)

如需让日历随账本自动改期和撤销，须单独征得用户同意，申请对应的日历读写权限。经用户选择的日历需支持通知方式和提醒数量。仅维护 SubTrace 创建的日程，核对日程身份和用户修改后再更新，尊重手动删除。优先使用本地日历，保存前说明账户同步风险。[日历账户与提醒限制](https://developer.android.com/identity/providers/calendar-provider)、[华为云空间日历同步](https://consumer.huawei.com/cn/support/content/zh-cn16010818/)

**厂商远程推送涉及产品隐私选择。** 小米系统通知栏消息可以在应用进程退出后显示。按设备投递需要注册标识，服务端要提前拿到提醒时间，设备联网后才能接收消息，超过有效期的离线消息可能被丢弃。这样会引入新的外部数据接收方，还需解决用户离线改期、撤销和本地通知重复的问题。当前[隐私政策](../../PRIVACY.md#L43-L48)明确采用本地提醒，建议默认维持离线。若产品选择远程服务，另行评估用户主动授权、令牌删除、失效时间、厂商接入条件和数据披露。即便通知只显示通用文案，设备标识和时间仍会离开本机。[小米推送产品说明](https://dev.mi.com/distribute/doc/details?pId=1533)、[荣耀服务端下行接口](https://developer.honor.com/cn/kitdoc?category=%25E5%259F%25BA%25E7%25A1%2580%25E6%259C%258D%25E5%258A%25A1&docId=downlink-message.md&kitId=11002&navigation=ref&token=)

## 如何用真机判断是否改善

以当前版本和改进版本的相同业务事项进行对照。每个品牌至少选一台国行设备，记录型号、固件版本、Android 版本、通知渠道、精确提醒授权和电池设置。分别测出厂默认状态与按应用调整后的状态，分开报告。复用同一批真实登记的测试订阅，覆盖以下情形。

| 情形 | 验收重点 |
| --- | --- |
| 熄屏过夜、离线、低电量、连续 72 小时未打开应用 | 分别记录目标时刻、首次执行、系统通知出现和用户确认。重点核对最后一个有效日结束前能否收到提醒 |
| 划走最近任务、系统回收进程、手动强行停止、重启后首次解锁 | 分开记录各状态。强行停止期间记录系统限制，恢复后立即核对遗漏事项和下一次安排 |
| 调整时区、跨日延迟、撤销精确权限、关闭通知再恢复 | 业务日期保持一致，旧回调失效，恢复后每项只补最新有效提醒 |
| 续费、归档、撤销、改期、导入其他账本、划除与稍后提醒 | 检查旧通知与过期操作是否失效。闹钟和后台任务同时触发时，每个时刻只响一次 |
| 多条同时到期、重要事项未处理、用户选择本期关闭 | 检查摘要、频次上限、静默时间、应用内入口和本期关闭范围 |
| 大账本冷启动、写入中断、日历账户切换 | 记录广播处理耗时、计划重建结果，检查失效内容、重复日程和隐私暴露 |

分别统计目标后 5 分钟、30 分钟、60 分钟内出现系统通知的比例，以及截止日前出现比例、漏发数、重复提醒数、错误提醒数和耗电变化。每项同时报告样本量。后台实际运行、通知栏出现、用户确认分别计数，设备侧通过系统通知记录和人工观察核对。对精确模式和普通模式分别报告。额外保留一组不连接调试线的夜间试验，避免充电影响省电行为。[Android 省电测试](https://developer.android.com/topic/performance/power/test-power)、[Doze 验证](https://developer.android.com/training/monitoring-device-state/doze-standby)

本次完成源码审查和官方资料核对。真机覆盖率与延迟分布仍待按上述条件测量。
