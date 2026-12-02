# 界面与交互验收记录

## 表单防错与状态恢复

| 检查项 | 验证结果 |
| --- | --- |
| A1 表单离开保护 | 订阅、付费记录和联合会员的未保存修改触发放弃确认。订阅表单覆盖顶栏、系统返回回调、继续编辑和重建 Activity 后的草稿。预测性返回的取消和完成已通过应用回调测试。MuMu 的系统边缘手势见环境记录。 |
| A2 联合会员校验 | 空提交显示名称和实付总额错误。折叠的子订阅卡片会在保存失败时展开、显示错误并滚动到字段。测试对照了提交前后的账本版本。 |
| A3 日期字段 | 日期字段显示错误边框和内联提示，合并语义保留日期及标签。 |
| A4 滚动定位与键盘 | 三个表单按字段顺序定位首个错误。文本输入提供「下一项」，末尾输入提供「完成」。 |
| A5 搜索框 | 左侧保留放大镜，右侧提供清除操作。订阅、联合会员、成员、应用和品牌选择使用同一组件。 |
| A6 撤销 | 订阅状态及订阅、付费记录、联合会员的删除提供撤销回执。界面测试撤销订阅归档。数据库测试验证追加恢复版本、首条记录保护和并发版本变化时的拒绝。 |
| A7 预览状态 | 历史恢复、服务区间调整与备份导入均通过重建 Activity 的流程测试。 |
| A8 危险确认 | 删除、移除分类、放弃草稿和替换账本的确认按钮使用错误色。 |

## 配色、布局与输入

| 检查项 | 验证结果 |
| --- | --- |
| B1 品牌配色 | 浅色主容器改为 `#9EF2E5`，浅色和深色主色保持 `#006B60` 与 `#00DEC9`。启动底色与两套品牌主题的 `surface` 一致。浅色、深色、品牌和动态配色的 56 组对比度断言均通过。 |
| B2 表单容器 | 关联应用与订阅图标使用高于表单分组的容器色。 |
| B3 组件风格 | 概览的到期清单具有独立容器色。成员卡片使用 `Surface`，分类菜单显示当前选项。 |
| B4 顶栏滚动 | 二级页和短屏顶栏各自记忆滚动状态，滚动内容驱动顶栏着色。 |
| B5 订阅清单 | 清单金额右置，临期、到期和待补金额保留文字及语义色，名称最多两行。金额采用等宽数字。窄屏和双栏截图已检查。 |
| B6 快捷筛选 | 快捷栏显示并可移除生效的进阶状态、分类和排序。零结果快捷条件排在有结果或已选条件之后。 |
| B7 高频输入 | 提醒预设与自定义输入双向更新，默认仍为 `7,3,0`。币种补全、候选选择和手动输入均已覆盖。 |

## 报表、联合会员与自适应导航

| 检查项 | 验证结果 |
| --- | --- |
| C1 实付流水 | 测试覆盖打开独立付费、现存联合会员和已删除联合会员的修改历史。删除联合会员前后的报表相等性通过。 |
| C2 返回本期 | 按月和按年各自通过返回当期的界面测试。 |
| C3 趋势图 | 选中柱体使用完整颜色，其他柱体降低不透明度。拖动、方向键、`SetProgress` 和重建后选中状态均通过。 |
| C4 联合会员清单 | 已通过子订阅名称检索、归档过滤与清除筛选测试。滚动条根据可用的滚动指标显示。 |
| C5 空列表 | 订阅和联合会员提供新建入口，保留原有悬浮按钮的无障碍描述。 |
| C6 品牌搜索 | 品牌搜索框固定在网格上方，品牌选择的原有测试通过。 |
| C7 导航与宽屏 | 清单项目保留排列动画。窄屏底栏在过渡期间连续保留系统底部边距。测试覆盖尺寸切换、右侧详情关闭、导航轨偏好重建恢复，以及 `Ctrl+N` 和 `Esc`。 |
| C8 关于与隐私 | 测试核对包管理器读取的版本、账本概况和本地隐私说明。 |

## 构建和测试

| 检查项 | 验证结果 |
| --- | --- |
| D1 账本约定 | 撤销通过原有恢复机制追加版本。Room 数据表、备份格式和计费公式保持原有定义。 |
| D2 触控、字体与配色 | 已执行 320 dp、1.45 倍字体的表单无障碍测试，检查日期和管理控件的触控区域。已检查约 434 dp 和 1000 dp 的实际界面截图。四套配色均通过对比度测试。 |
| D3 单元测试 | `gradlew.bat testDebugUnitTest` 通过，32 项。 |
| D4 Debug 构建 | `gradlew.bat assembleDebug assembleDebugAndroidTest` 通过。 |
| D5 仪表化测试 | 51 项中 50 项已通过。在 MuMu Android 15 上运行 `gradlew.bat connectedDebugAndroidTest`，对归档后的撤销使用 `-Pandroid.testInstrumentationRunnerArguments.class=icu.gxb.subtrace.ui.SubscriptionFlowTest#savesSubscriptionAndPaymentThenReadsHistoryAfterRecreation` 复验。另用 `adb shell am instrument -w -r` 执行宽度切换、窄屏和宽屏展示、应用关联及联网汇率测试。应用回调的预测性返回通过，系统边缘手势见环境记录。 |

已从 Android 系统文件选择器实际保存并读取两份 CSV，校验付费和摊销明细。MuMu 的下载提供器会拒绝写入其返回的部分文件地址。应用会提示系统未授予写入权限；CSV 测试通过本机存储的 Download 文件夹验证。

实体折叠屏开合与实体键盘的组合仍待真机验证。MuMu 的 `qemu.hw.mainkeys=1` 隐藏系统导航栏，启用手势覆盖层后，基准版本 `6919876` 与当前版本的系统边缘手势用例都在完成返回时超时。Android Studio API 36 模拟器在本次运行中无法连接 ADB，系统边缘手势仍待具备系统导航栏的设备验证。

## 文件清单

| 目录 | 文件 |
| --- | --- |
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
- `SubscriptionFlowTest` 覆盖三种表单的离开保护、提醒预设同步、历史恢复和服务区间预览重建、归档后撤销。
- `SettingsFlowTest` 覆盖备份导入预览重建、版本号、账本概况和隐私说明。
- `FormAccessibilityTest` 扩展币种候选和手动输入断言。
- `PredictiveBackTest` 覆盖应用返回回调的取消与完成。
- `ReportFlowTest` 和 `ReportsTest` 覆盖实付流水钻取、返回本期、记录标识及删除联合会员前后的报表相等性。
- `WideLayoutTest` 覆盖关闭详情、导航轨偏好持久化和键盘快捷键。
