# 界面与交互验收记录

## 表单防错与状态恢复

| 检查项 | 验证结果 |
| --- | --- |
| A1 表单离开保护 | 三种表单均通过顶栏返回、系统边缘手势和系统返回键的放弃确认测试，选择「继续编辑」后保留草稿。未修改的三个表单均可直接返回。设置页、订阅详情和未修改的订阅表单已通过系统手势返回检查，设置页和订阅表单取消手势后仍保留当前页面。订阅草稿通过重建 Activity 的恢复测试。 |
| A2 联合会员校验 | 空提交显示名称和实付总额错误。折叠的子订阅卡片在保存失败时展开，展开动画结束后滚动到出错字段。短屏测试核对错误提示进入可视区，以及提交前后的账本版本一致。 |
| A3 日期字段 | 日期字段显示错误边框和内联提示。320 dp、1.45 倍字体测试核对同一个合并语义节点包含日期、标签和具体错误，日期触控区域达到 48 dp。 |
| A4 滚动定位与键盘 | 界面测试验证订阅名称、付费退款金额和联合会员子订阅的首个错误自动滚入可视区。「下一项」会移动焦点，分类输入框会同时关闭候选菜单。 |
| A5 搜索框 | 左侧保留放大镜，右侧提供清除操作。订阅、联合会员、成员、应用和品牌选择使用同一组件。 |
| A6 撤销 | 订阅状态变更及订阅、付费记录、联合会员的删除提供撤销回执。撤销提示使用 `SnackbarDuration.Long`，同时提供关闭按钮。测试覆盖撤销归档，以及提示自动收起后保留归档状态。数据库测试验证追加恢复版本、首条记录保护和并发版本变化时的拒绝。 |
| A7 预览状态 | 历史恢复、服务区间调整与备份导入均通过重建 Activity 的流程测试。 |
| A8 危险确认 | 删除、移除分类、放弃草稿和替换账本的确认按钮使用错误色。 |

## 配色、布局与输入

| 检查项 | 验证结果 |
| --- | --- |
| B1 品牌配色 | 浅色主容器改为 `#9EF2E5`，浅色和深色主色保持 `#006B60` 与 `#00DEC9`。启动底色与两套品牌主题的 `surface` 一致。浅色、深色、品牌和动态配色的 56 组对比度断言均通过。 |
| B2 表单容器 | 关联应用与订阅图标使用高于表单分组的容器色。 |
| B3 组件风格 | 概览的到期清单具有独立容器色。成员卡片使用 `Surface`，分类菜单显示当前选项。 |
| B4 顶栏滚动 | 二级页和短屏顶栏各自记忆滚动状态，滚动内容驱动顶栏着色。 |
| B5 订阅清单 | 清单右侧金额区随字体缩放。按本月摊销排序时，已归档条目显示「本月未计入报表」。选中条目保留临期、到期和待补金额文字，并使用选中容器的配对前景色。名称最多两行，金额采用等宽数字。 |
| B6 快捷筛选 | 快捷栏显示并可移除生效的进阶状态、分类和排序。零结果快捷条件排在有结果或已选条件之后。 |
| B7 高频输入 | 提醒预设与自定义输入双向更新，默认仍为 `7,3,0`。币种补全、候选选择和手动输入均已覆盖。 |

## 报表、联合会员与自适应导航

| 检查项 | 验证结果 |
| --- | --- |
| C1 实付流水 | 测试覆盖打开独立付费、现存联合会员和已删除联合会员的修改历史。删除联合会员前后的报表相等性通过。 |
| C2 返回本期 | 按月和按年各自通过返回当期的界面测试。 |
| C3 趋势图 | 选中柱体使用完整颜色，其他柱体降低不透明度。拖动、方向键、`SetProgress` 和重建后选中状态均通过。 |
| C4 联合会员清单 | 已通过子订阅名称检索、归档过滤与清除筛选测试。搜索经过无匹配状态后恢复原有滚动位置。标题最多显示两行，超出部分显示省略号。 |
| C5 空列表 | 订阅和联合会员提供引导文字和新建入口，保留原有悬浮按钮的无障碍描述。 |
| C6 品牌搜索 | 品牌搜索框固定在网格上方，品牌选择的原有测试通过。 |
| C7 导航与宽屏 | 清单项目保留排列动画。窄屏底栏在过渡期间连续保留系统底部边距。测试覆盖窄屏与 1000 × 900 dp 双栏之间的切换、右侧详情关闭、导航轨偏好重建恢复，以及 `Ctrl+N` 和 `Esc`。 |
| C8 关于与隐私 | 测试核对包管理器读取的版本、账本概况和本地隐私说明。 |

## 构建和测试

| 检查项 | 验证结果 |
| --- | --- |
| D1 账本约定 | 撤销通过原有恢复机制追加版本。Room 数据表、备份格式和计费公式保持原有定义。 |
| D2 触控、字体与配色 | 已执行 320 dp、1.45 倍字体的表单无障碍测试，检查日期和管理控件的触控区域。已检查约 434 dp 和 1000 dp 的实际界面截图。四套配色均通过对比度测试。 |
| D3 单元测试 | `gradlew.bat testDebugUnitTest` 通过，32 项。 |
| D4 Debug 构建 | `gradlew.bat assembleDebug assembleDebugAndroidTest` 通过。 |
| D5 仪表化测试 | 实施验收在 MuMu Android 15 上分批通过 53 项。运行 `gradlew.bat connectedDebugAndroidTest`，并使用 `-Pandroid.testInstrumentationRunnerArguments.class` 分别指定 `SubscriptionFlowTest#savesSubscriptionAndPaymentThenReadsHistoryAfterRecreation` 和 `FormAccessibilityTest`，验证归档撤销及表单无障碍。使用 `adb shell am instrument -w -r` 验证宽度切换、窄屏和宽屏展示、应用关联及联网汇率。评审修复的验证结果见下方。 |

已从 Android 系统文件选择器实际保存并读取两份 CSV，校验付费和摊销明细。MuMu 的下载提供器会拒绝写入其返回的部分文件地址。应用会提示系统未授予写入权限；CSV 测试通过本机存储的 Download 文件夹验证。

系统边缘手势在独立的 MuMu Android 15 实例上执行。该实例启用系统导航栏和手势导航，宽度为 432 dp。测试通过 `UiAutomation` 注入边缘触摸事件，使用 `input keyevent KEYCODE_BACK` 验证系统返回键。实体折叠屏开合和实体键盘组合仍待真机验证。

## 文件清单

| 目录 | 文件 |
| --- | --- |
| `app/src/main` | `AndroidManifest.xml` |
| `app/src/main/java/icu/gxb/subtrace` | `MainActivity.kt`、`LedgerViewModel.kt` |
| `data`、`domain` | `LedgerStore.kt`、`Reports.kt` |
| `platform` | `LinkedApps.kt`、`SubscriptionIconField.kt` |
| `ui` 表单与设置 | `FormInteraction.kt`、`FormComponents.kt`、`Subscriptions.kt`、`SubscriptionPayments.kt`、`Payments.kt`、`Bundles.kt`、`HistorySettings.kt`、`ExchangeSettings.kt`、`SubscriptionCategories.kt` |
| `ui` 导航与展示 | `SubTraceApp.kt`、`SubTraceTheme.kt`、`SubscriptionDirectory.kt`、`LedgerOverview.kt`、`MotionComponents.kt`、`ReportScreen.kt` |
| `app/src/main/res` | `values/themes.xml`、`values-night/themes.xml` |
| `app/src/test` | `ReportsTest.kt` |
| `app/src/androidTest` | `LedgerStoreTest.kt`、`BundleFlowTest.kt`、`FormAccessibilityTest.kt`、`PredictiveBackTest.kt`、`ReportFlowTest.kt`、`SettingsFlowTest.kt`、`SubscriptionFlowTest.kt`、`WideLayoutTest.kt` |
| `docs/plans` | `ui-ux-polish-and-interaction-validation.md` |

## 自动化测试新增覆盖

- `LedgerStoreTest` 覆盖撤销追加恢复版本和拒绝过期回执。
- `BundleFlowTest` 覆盖空提交、折叠成员校验、归档过滤与按子订阅检索。
- `SubscriptionFlowTest` 覆盖订阅与付费表单的离开保护和自动滚动定位、提醒预设同步、历史恢复和服务区间预览重建、归档后撤销。
- `SettingsFlowTest` 覆盖备份导入预览重建、版本号、账本概况和隐私说明。
- `FormAccessibilityTest` 覆盖币种候选和手动输入、日期错误的合并语义，以及软键盘「下一项」的焦点移动。
- `PredictiveBackTest` 覆盖应用回调和系统边缘手势的取消与完成，以及三种表单的系统返回键保护。
- `ReportFlowTest` 和 `ReportsTest` 覆盖实付流水钻取、返回本期、记录标识及删除联合会员前后的报表相等性。
- `WideLayoutTest` 覆盖关闭详情、导航轨偏好持久化和键盘快捷键。

## 评审修复复核

| 检查项 | 实现文件 | 自动化验证 |
| --- | --- | --- |
| R1 撤销提示 | `SubTraceApp.kt` | `FormAccessibilityTest` 检查 `Long`、撤销按钮、关闭按钮配置，以及提示自动收起后归档状态仍然有效。`SubscriptionFlowTest` 验证点击撤销恢复归档前的状态。 |
| R2 归档摊销 | `SubscriptionDirectory.kt` | `SubscriptionFlowTest` 在清单模式切换「本月摊销」和「今日摊销」，核对归档状态、待补金额标记和右侧文案。 |
| R3 字体与选中对比度 | `SubscriptionDirectory.kt` | `FormAccessibilityTest` 检查 320 dp、1.45 倍字体下三位小数外币金额为一行，核对四套配色的选中摘要文字颜色及对比度。 |
| R4 摊销明细语义 | `ReportScreen.kt` | `ReportFlowTest` 核对摊销明细的可点击行包含名称、金额和日均信息，并能打开订阅详情。 |
| R5 联合会员清单 | `Bundles.kt` | `BundleFlowTest` 核对无匹配结果后恢复查询时的滚动位置，以及长标题的两行省略效果。 |
| R6 分类键盘流转 | `SubscriptionCategories.kt` | `FormAccessibilityTest` 触发「下一项」，核对候选菜单关闭、分类文本保留和焦点转移。 |

### V1 构建与回归测试

- `gradlew.bat testDebugUnitTest assembleDebug` 通过。32 项单元测试全部通过，Debug APK 构建成功。
- 独立 MuMu Android 15 实例使用 `gradlew.bat connectedDebugAndroidTest` 分批执行 28 项，全部通过。通过 `-Pandroid.testInstrumentationRunnerArguments.class` 指定下表的测试类或具体方法。
- 使用 `-Pandroid.testInstrumentationRunnerArguments.resizeCheck=true` 验证窗口切换，单独在 1000 × 900 dp 验证双栏详情和快捷键。启用系统手势导航后，用 `-Pandroid.testInstrumentationRunnerArguments.edgeBackCheck=true` 验证系统边缘返回。

| 测试类 | 通过数 |
| --- | ---: |
| `SubscriptionFlowTest` | 7 |
| `FormAccessibilityTest` | 6 |
| `BundleFlowTest` | 5 |
| `ReportFlowTest` | 4 |
| `WideLayoutTest` | 2 |
| `PredictiveBackTest` | 2 |
| `LedgerColorContrastTest` | 1 |
| `SubscriptionCategoryFlowTest` | 1 |
