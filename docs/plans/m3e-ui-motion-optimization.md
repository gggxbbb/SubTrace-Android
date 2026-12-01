# SubTrace Android — Material 3 Expressive (M3E) UI 与动效优化实施及验收方案

> **适用角色**：编码 Agent（按本方案分阶段实现与自检）、设计/验收评审（依据第 6 节逐项验收）。
> **领域约束**：所有界面文案、字段命名与测试断言须遵循根目录 `GLOSSARY.md`（订阅、付费记录、服务区间、标准价、联合会员、待分摊金额、主币种、折算金额、摊销、账本摘要）以及 `docs/adr/` 下的既有架构决策。

---

## 1. 背景、技术基线与设计原则

### 1.1 现状诊断

项目已引入 Material 3 Expressive 主题和部分新组件（如 `MaterialExpressiveTheme`、`ShortNavigationBar`、`SegmentedListItem`、`Cookie9Sided`、`ContainedLoadingIndicator`），但整体体验仍显粗糙，主要源于以下结构性问题：

1. **动效硬切与高频闪屏**：报表切换周期与列表切 Tab 时将派生状态清为 `null`，导致已加载账本内容瞬间塌陷并闪烁 `LoadingLedger`；全部 3 处 `ModalBottomSheet` 在按钮关闭时直接移除组合节点而失去退场动画；应用壳层（顶栏、底栏、FAB、`NavDisplay`）与全站折叠区块普遍缺少平滑过渡；`LedgerOverview` 外层 `animateContentSize` 与底层网格 `animateItem` 叠加引发双弹簧抖动。
2. **新旧组件混用与交互割裂**：同时存在 `SingleChoiceSegmentedButtonRow`（M3E 已淘汰）与 `ConnectedChoices`；基线 `ExtendedFloatingActionButton` 与 `SmallExtendedFloatingActionButton` 混用；`LinkedAppPicker` 仍把列表塞进 `AlertDialog`；`CircularProgressIndicator` 与 `LoadingIndicator` 混用；`Icons.Default.*` 锐角图标与 `Icons.Rounded.*` 圆角图标混用。
3. **信息层级与页面布局粗糙**：订阅列表顶部工具区堆叠过多层级挤压首屏内容；详情页低频与危险操作以裸 `TextButton` 散落堆积；表单头部控件未分组且 `DateField` 与输入框高度/圆角不齐；报表与修改历史列表未统一为 M3E 分段容器；`LinkedAppAvatar` 硬编码尺寸导致详情页与联合会员头像比例异常。

### 1.2 技术基线

依据 `app/build.gradle.kts` 当前依赖与 SDK 配置：

- `androidx.compose.material3:material3:1.5.0`
- `androidx.navigation3:navigation3-ui:1.2.2`
- `androidx.compose.material3.adaptive:adaptive-navigation3:1.3.0`
- `compileSdk = 37` / `targetSdk = 36` / `minSdk = 26`

### 1.3 设计原则

1. **动效物理统一由 `MaterialTheme.motionScheme` 驱动**：所有自定义动效与转场均须取用 `MaterialTheme.motionScheme`（`fast` / `default` / `slow` × `Spatial` / `Effects`），禁止手写固定 `tween` 时长去包裹或卡死弹簧动画。
   - **Spatial（空间类）**：位置、尺寸、缩放、形状、旋转等位移/几何变化，使用 `*SpatialSpec()`（允许轻微物理回弹）。
   - **Effects（效果类）**：透明度、颜色等原地视觉变化，使用 `*EffectsSpec()`（无回弹，避免闪烁噪点）。
2. **遵循强度预算（Intensity Budget）**：
   - `quiet`：常规表单输入、日常列表行、工具设置项保持克制平稳；
   - `clear`：导航切换、选中态、区块层级、次级操作清晰明确；
   - `expressive`：主要动作（FAB / 核心按钮形变）及 1–2 个产品高光时刻（Hero Moments：概览英雄卡、报表趋势图拖滑检视）。
3. **无障碍与数据语义零妥协**：系统开启「移除动画 / 减弱动态效果」时（`animationsDisabled` / reduced motion），动效须自然退化且终态完整可读；严格保留 `GLOSSARY.md` 业务逻辑与现有持久化行为。
4. **参考规范**：实施前及遇到组件选型疑问时，查阅仓库内技能文档 `.agents/skills/m3e/`、`.agents/skills/material-design-3/` 与 `.agents/skills/adaptive/`。

---

## 2. 分阶段改造规格（P0 / P1 / P2）

> 编码 Agent 应按 **P0 → P1 → P2** 顺序分阶段推进，每完成一阶段即执行构建与测试验证。

### P0：动效止血与基础稳定性

#### P0-1 消除切 Tab 与报表切期的 Loading 闪屏

- **现状与位置**：
  - `app/src/main/java/icu/gxb/subtrace/ui/SubscriptionDirectory.kt`（`SubscriptionList` 中 `produceState<DirectoryContent?>(null, state, today)`）：每次切换底部 Tab 离开又返回「订阅」时，组合重建导致 `content` 归 `null`，闪现全屏 `LoadingLedger()`。
  - `app/src/main/java/icu/gxb/subtrace/ui/ReportScreen.kt`（`ReportScreen` 中 `produceState<ReportPage?>(null, state, range, today, customError)` 及 `#198-200`）：每次切换月份/年份/周期时显式执行 `value = null`，页面内容整块销毁并塌陷为 `96.dp` 的 `LoadingLedger()`，数毫秒计算完成后再整页撑开，闪烁极剧烈。
  - `app/src/main/java/icu/gxb/subtrace/LedgerViewModel.kt`：目前仅暴露原始 `state: StateFlow<LedgerState?>`，未缓存派生视图数据。
- **目标设计**：
  - 账本已常驻内存时，切换 Tab、切换报表周期或更新筛选条件，**绝不允许**将已呈现的内容清成 `null` 或替换成占位 Loading。
- **实现要点与 API 要求**：
  1. 在 `LedgerViewModel`（或跨 Tab 保留的 state holder）中缓存最近一次计算的 `DirectoryContent` 与 `ReportPage`（stale-while-revalidate 策略）。
  2. 切换周期或 `LedgerState` 变更时，保留上一帧有效 `page` / `directory` 渲染，后台协程计算完成后直接平滑替换为新快照。
  3. 若极端大数据量下确实需要等待提示，仅在计算超过 ~150ms 后在局部展示轻量 `LinearWavyProgressIndicator` / `LoadingIndicator`，不可销毁已有内容高度。

#### P0-2 修复全部 3 处 `ModalBottomSheet` 按钮关闭无退场动画

- **现状与位置**：
  - `app/src/main/java/icu/gxb/subtrace/ui/SubscriptionDirectory.kt`（筛选面板「完成」按钮，且混用了 `rememberBottomSheetState`）
  - `app/src/main/java/icu/gxb/subtrace/ui/Bundles.kt`（`MemberPicker` 关闭按钮与选中列表项）
  - `app/src/main/java/icu/gxb/subtrace/platform/SubscriptionIconField.kt`（`IconPicker`「取消」与「使用图标」按钮）
  - 以上 3 处点击按钮时均直接将布尔状态置为 `false`，导致 `ModalBottomSheet` 被直接移出组合树，完全丢失下滑退场动画。
- **目标设计**：
  - 无论是手势下拉还是点击「完成 / 取消 / 选择某一项」，底部面板均呈现完整的平滑下滑退场动效。
- **实现要点与 API 要求**：
  1. 统一使用 `rememberModalBottomSheetState(skipPartiallyExpanded = true)`，移除 `rememberBottomSheetState` 混用。
  2. 封装统一关闭函数：在 `rememberCoroutineScope()` 中先调用 `sheetState.hide()`，并在 `invokeOnCompletion` / `try-finally` 中再把显示开关设为 `false`（注意防止重复触发点击导致异常）。

#### P0-3 重构应用壳层转场与联动（`SubTraceApp.kt`）

- **现状与位置**：`app/src/main/java/icu/gxb/subtrace/ui/SubTraceApp.kt`
  - 顶栏硬切与折叠重置：`if (largeTitle)` 硬切 `MediumFlexibleTopAppBar` 与 `TopAppBar`；`key(home, screen.page)` 导致从详情页返回列表页时 `scrollBehavior` 状态丢失，列表在中部但顶栏弹回完全展开态。
  - 底栏硬切跳变：`if (!wide && stack.size == 1)` 直接移除 `ShortNavigationBar`，导致 `Scaffold` 的 `innerPadding` 单帧跳变 64dp+，内容区瞬间向下拉扯。
  - FAB 闪现与联动失灵：切到「报表」或进入详情/表单页时 FAB 无缩放动画；宽屏 `WideNavigationRail` 头部 FAB 同理；`expanded` 绑定 `scroll.state.collapsedFraction < 0.65f`，在 `largeTitle == false`（如横屏/短屏）时因未挂载 `nestedScroll` 导致 FAB 永不收起；「订阅 ↔ 联合会员」切换时 FAB 文案直接硬跳。
  - Tab 与 `NavDisplay` 无转场动效：切 Tab 完全硬切；`NavDisplay` 未配置 `transitionSpec` / `popTransitionSpec` / `predictivePopTransitionSpec`，双栏更换右侧详情亦无平滑过渡。
- **目标设计**：
  - 全壳层动效层次分明：Tab 同级轻过渡、页面进退带空间轴向、底栏与 FAB 各自独立平滑显隐、返回列表保留原滚动与顶栏折叠状态。
- **实现要点与 API 要求**：
  1. **Tab 切换**：用 `AnimatedContent(targetState = home)` 包裹内容区，采用 `fadeIn(fastEffectsSpec) + scaleIn(initialScale = 0.98f, fastSpatialSpec)` 与 `fadeOut(fastEffectsSpec)`（顶级同级切换不使用左右滑动位移）。
  2. **`NavDisplay` 转场**：显式配置 `transitionSpec`、`popTransitionSpec` 与 `predictivePopTransitionSpec`，基于 `MaterialTheme.motionScheme` 实现 M3E Shared Axis X（轻微水平位移 + `fastEffectsSpec` 淡入淡出，空间位移用 `defaultSpatialSpec`），支持预测性返回手势；双栏右侧更换选中项（`stack[stack.lastIndex] = detail`）使用轻量 crossfade，避免整页推进感。
  3. **`ShortNavigationBar` 过渡**：使用 `AnimatedVisibility`（`slideInVertically { it } + fadeIn` / `slideOutVertically { it } + fadeOut`，分别使用 `fastSpatialSpec` / `fastEffectsSpec`）；为避免列表随底栏显隐突变高度，实现 Edge-to-Edge 底部留白（由列表 `contentPadding` 消费系统底栏/导航栏高度）。
  4. **FAB 独立动效**：按 M3E 规范与正文转场解耦。用 `AnimatedVisibility`（`scaleIn + fadeIn` / `scaleOut + fadeOut`，`fastSpatialSpec`）控制显隐（含窄屏浮动 FAB 与宽轨头部 FAB）；「新建订阅」与「新建联合会员」切换时用 `AnimatedContent` 平滑切换文本；将列表滚动方向状态（向下滚动收起、向上滚动或置顶展开）回传给壳层驱动 `expanded`，不再依赖 `TopAppBar` 的 `collapsedFraction`。
  5. **顶栏状态保持**：为 3 个顶级 Tab 分别维护独立的 `TopAppBarState`（`rememberTopAppBarState()`），避免从详情返回后重置顶栏折叠位置。

#### P0-4 消除折叠区硬切与 `LedgerOverview` 双弹簧抖动

- **现状与位置**：
  - `app/src/main/java/icu/gxb/subtrace/ui/LedgerOverview.kt`（`#83`, `#136-155`）：外层 `Column` 使用欠阻尼 `animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())`，但内部 `if (expanded)` 直接条件渲染，导致展开面板瞬间硬出，同时外层回弹与下方 `SubscriptionDirectory.kt` `LazyVerticalGrid` 的 `Modifier.animateItem()` 形成**双重弹簧叠加抖动**。
  - 全站折叠区块硬切与图标硬换：
    - `Bundles.kt`（`MemberForm` 折叠面板与 `KeyboardArrowUp`/`Down` 硬切）
    - `HistorySettings.kt`（`HistoryScreen` 历史记录 Diff 展开与箭头硬切）
    - `SubscriptionPayments.kt`（区间核对面板、付费筛选面板）
    - `Subscriptions.kt`（`SubscriptionForm` 条件计费设置与首笔付费区块）
    - `FormComponents.kt`（`MoneyFields` 外币折算金额区）
  - 列表项动画不一致：`SubscriptionDirectory.kt` 卡片与列表使用无参 `animateItem()`，清单/卡片切换硬跳，而 `Bundles.kt` / `ReportScreen.kt` / `HistorySettings.kt` 均未配置 `animateItem`。
- **目标设计**：
  - 全站所有展开/收起区平滑伸缩且不引起列表双重抖动；折叠箭头旋转丝滑；动态列表增删重排节奏统一。
- **实现要点与 API 要求**：
  1. `LedgerOverview` 移除外层会与网格项冲突的 `animateContentSize`，改为仅对可折叠概览子区使用 `AnimatedVisibility(enter = expandVertically(defaultSpatialSpec()) + fadeIn(fastEffectsSpec()), exit = shrinkVertically(fastSpatialSpec()) + fadeOut(fastEffectsSpec()))`。
  2. 上述全部折叠区块统一接入 `AnimatedVisibility`（`expandVertically` + `fadeIn` / `shrinkVertically` + `fadeOut`，由 `MotionScheme` 驱动）。
  3. 全部折叠箭头改用**单一图标** + `Modifier.graphicsLayer { rotationZ = rotation }`（`animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec())`），不再切换两张图标。
  4. `SubscriptionDirectory` 的清单/卡片视图切换用 `AnimatedContent` 柔和过渡；全站动态列表的 `animateItem(...)` 显式传入主题 `MotionScheme` 的 `fadeInSpec`、`placementSpec`、`fadeOutSpec`。

#### P0-5 修复头像尺寸 Bug（`LinkedApps.kt`）

- **现状与位置**：`app/src/main/java/icu/gxb/subtrace/platform/LinkedApps.kt`（`LinkedAppAvatar` `#223` 及 `AppAvatar` `#386`、`#395`）。
  - 内部硬编码了 `modifier.size(40.dp)` 与 `padding(8.dp)`，导致 `SubscriptionDetail` 传入 `size = 64.dp` 或 `BundleListItem` 传入 `size = 28.dp` 时，实际头像尺寸与内部图标/文字比例错乱。
- **目标设计**：
  - 所有调用点传入的 `size`（`28.dp`、`40.dp`、`64.dp` 等）均能精确控制外框与内部图标/首字母比例。
- **实现要点与 API 要求**：
  - 为 `LinkedAppAvatar` 和 `AppAvatar` 增加 `size: Dp = 40.dp` 参数（并在 `SubscriptionAvatar` 中透传 `size`）；内部图标 `padding`（如 `size * 0.2f`）与回退首字样式按 `size` 等比缩放。

---

### P1：M3E 组件规范化、信息层级与一致性

#### P1-1 替换 M3E 淘汰与割裂组件

- **现状与位置**：
  1. `app/src/main/java/icu/gxb/subtrace/platform/SubscriptionIconField.kt`（`IconSourceSelector` `#120-126`）：使用了 M3E 已不再推荐的 `SingleChoiceSegmentedButtonRow` + `SegmentedButton`。
  2. `app/src/main/java/icu/gxb/subtrace/ui/SubTraceApp.kt`（`#279`）：使用了基线已淘汰的 `ExtendedFloatingActionButton`。
  3. `app/src/main/java/icu/gxb/subtrace/platform/LinkedApps.kt`（`LinkedAppPicker` `#338-374`）：使用 `AlertDialog` 包裹搜索框和 `LazyColumn`，且把「取消」按钮放进了 `confirmButton` 槽位。
  4. `app/src/main/java/icu/gxb/subtrace/ui/FormComponents.kt`（`SaveButton` `#266`）、`LinkedApps.kt`（`#352`）、`SubscriptionIconField.kt`（`#251`）：仍使用旧版 `CircularProgressIndicator`。
  5. 全应用图标混用：`Icons.Default.*`（锐利）与 `Icons.Rounded.*`（圆润）混用；`ReportScreen.kt` 的 `PeriodArrows`（`#321-323`）使用 `ArrowBack` / `ArrowForward` 切换上一月/下一月，与顶栏导航返回语义冲突。
- **目标设计与实现要点**：
  1. `IconSourceSelector` 复用项目已有的 `ConnectedChoices`（`ui/ConnectedChoices.kt`，Connected `ToggleButton` 组），统一全应用单选分段组语言。
  2. 窄屏主 FAB 替换为 `SmallExtendedFloatingActionButton`（56dp，M3E 规范推荐尺寸）。
  3. `LinkedAppPicker` 迁移为 `ModalBottomSheet`（配置 `rememberModalBottomSheetState(skipPartiallyExpanded = true)` 并遵守 P0-2 平滑关闭，保留搜索、列表与关闭操作）。
  4. 局部/按钮内加载指示统一换用 M3E `LoadingIndicator`（与 `ContainedLoadingIndicator` 形成完整视觉家族）。
  5. 全应用统一为 `Icons.Rounded.*`；`PeriodArrows` 改用 `Icons.Rounded.KeyboardArrowLeft` / `KeyboardArrowRight`（或 `AutoMirrored.Rounded.KeyboardArrowLeft` / `Right`）。

#### P1-2 订阅列表顶部工具区瘦身与全站搜索栏统一

- **现状与位置**：`app/src/main/java/icu/gxb/subtrace/ui/SubscriptionDirectory.kt`（`#177-210`）及各选择器内部搜索框。
  - 概览卡下方垂直堆叠 3 层控件（`FilterChip` 行 + 搜索框 + 筛选 Chip/`TextButton` 行），将订阅列表严重压向屏幕下半区；多处搜索框样式不统一。
- **目标设计与实现要点**：
  1. 抽取可复用的胶囊搜索栏组件（`surfaceContainerHigh` + `CircleShape` + 透明指示线），统一应用于 `SubscriptionDirectory`、`MemberPicker`、`IconPicker`、`LinkedAppPicker`。
  2. 订阅列表头部瘦身为两层紧凑结构：
     - **搜索与视图行**：胶囊搜索栏右侧内嵌「筛选与排序」`IconButton`（有生效筛选时叠加 `Badge`）与「清单/卡片切换」`IconToggleButton`；
     - **快捷筛选行**：单行可横向滚动（`horizontalScroll`）的 `FilterChip` 行（临期 / 待补金额等），为首屏腾出更多订阅列表空间。
  3. 若将「切换为卡片 / 切换为清单」改为图标切换按钮，**必须**同步设置明确的 `contentDescription` 并按第 4 节契约更新测试定位方式。

#### P1-3 详情页操作区层级重构（消灭散落裸 `TextButton`）

- **现状与位置**：
  - `app/src/main/java/icu/gxb/subtrace/ui/Subscriptions.kt`（`SubscriptionDetail` `#85-90`, `#111-121`）
  - `app/src/main/java/icu/gxb/subtrace/ui/Payments.kt`（`PaymentDetail` `#60-65`, `#75-83`）
  - `app/src/main/java/icu/gxb/subtrace/ui/Bundles.kt`（`BundleDetail` `#171-177`, `#205-215`）
  - 主操作与低频/破坏性操作（取消订阅、归档、顺延、删除）均以大量裸 `TextButton` 散落在页面中上部和底部，主次不清，观感类似调试表单。
- **目标设计与实现要点**：
  1. **主操作区**：采用 M3E 标准 `ButtonGroup`（自带按压邻键压缩动画及 `overflowIndicator` 溢出处理）或「高强调 `Button` + `FilledTonalButton`」组合；「修改历史」保持直接可见可点击入口（保障高频溯源与测试可达）。
  2. **管理/危险操作收敛**：将「取消/恢复订阅、归档、顺延后续服务区间、删除」收敛到页面底部独立的「管理」`SegmentedListItem` 分组（带前导图标，删除项采用 `MaterialTheme.colorScheme.error` 语义色），或统一收进顶栏「更多」`DropdownMenuGroup`（采用 `MenuDefaults.itemShape`），彻底消灭裸 `TextButton` 堆叠。

#### P1-4 `LedgerOverview` 概览英雄卡精细化

- **现状与位置**：`app/src/main/java/icu/gxb/subtrace/ui/LedgerOverview.kt`（`#85-155`）
  - 大字体下 `Cookie9Sided` 日期徽章（`72.dp * scale`）会过度膨胀挤压左侧金额；可点击的 `summaryLines` 仅为普通文字行，缺少可点击暗示；「查看概览」仅为裸 `TextButton`；展开后的「未来 30 天到期」为裸 `Row`。
- **目标设计与实现要点**：
  1. 限制 `Cookie9Sided` 日期徽章最大尺寸（如 `(72.dp * scale).coerceAtMost(88.dp)`），保证大字体下左侧金额排版稳定。
  2. 可跳转订阅的 `summaryLines` 包装为带微弱反差底色、前导提示图标与尾部箭头的圆角提示条，明确可交互性。
  3. 展开/收起触发器升级为带旋转箭头的 `FilledTonalButton`（或明确胶囊按钮），保持高对比度。
  4. 展开后的「未来 30 天到期」列表改用 `SegmentedListItem` 渲染，并在右侧展示简洁倒计时标签（如「明天」「X 天后」）。

#### P1-5 表单与列表风格全站统一

- **现状与位置**：
  - `Subscriptions.kt`（`SubscriptionForm` `#228-233`）：顶部 4 个字段（名称、关联应用、订阅图标、分类）裸露在表单分组外。
  - `FormComponents.kt`（`DateField` `#172-183`）：使用 `OutlinedCard`（12dp 圆角、64dp 高）紧邻 `OutlinedTextField`（4dp 圆角、56dp 高），高度与圆角明显错位。
  - `ReportScreen.kt`（`#232-261`）：摊销明细用裸 `Row`，实付流水用 `Column` + `HorizontalDivider`。
  - `HistorySettings.kt`（`#129-137`）：每条历史都硬编码 `ListItemDefaults.segmentedShapes(0, 1)`，丢失同日分组感。
  - `SubscriptionDirectory.kt`（卡片模式 `Surface`）与 `Bundles.kt`（`BundleListItem` `Card`）容器写法与底色角色不统一。
- **目标设计与实现要点**：
  1. `SubscriptionForm` 顶部 4 个基础字段归入 `FormGroup("基本信息")`，并将 `LinkedAppField` 与 `SubscriptionIconField` 的背景/圆角与分组容器对齐。
  2. `DateField` 改为与 `OutlinedTextField` / `SelectField` 一致的外框高度、圆角与标签视觉（可通过只读 `OutlinedTextField` + 点击层或统一轮廓容器实现，同时保持合并语义文本包含标签与日期）。
  3. `ReportScreen` 的「摊销明细」与「实付流水」全部升级为 `SegmentedListItem`（`ListItemDefaults.segmentedShapes(index, size)`），并为 `LazyColumn` 增加充足底部留白。
  4. `HistoryScreen` 按日期分组计算组内索引与总数，传入 `ListItemDefaults.segmentedShapes(indexInDay, dayGroup.size)`。
  5. 统一「订阅卡片模式」与「联合会员卡片」的容器组件、圆角与表面色阶（未选中 `surfaceContainerLow`，选中态 `secondaryContainer`）。

#### P1-6 全量核心按钮启用 M3E 按压形变与微状态动画

- **现状与位置**：全应用 `Button` / `FilledTonalButton` / `OutlinedButton` 均使用旧重载（按压无圆角形变）；`SaveButton` 加载态切换硬切；`SubscriptionIconField.kt` 的 `IconTile` 与色板圆点选中态颜色/边框硬切。
- **目标设计与实现要点**：
  1. 主次按钮（`SaveButton`、详情主操作、面板确认/取消等）迁移至 `material3:1.5.0` 的 M3E 重载（传入 `shapes = ButtonDefaults.shapes()` 或 `ButtonDefaults.shapesFor(...)`），呈现按压时的圆角形变反馈。
  2. `SaveButton` 内部图标与 `LoadingIndicator` 间切换用 `AnimatedContent` 过渡。
  3. `IconTile` 及色调圆点的容器色、边框与指示缩放使用 `animateColorAsState(fastEffectsSpec)` 与 `animateDpAsState(fastSpatialSpec)` 平滑过渡。

---

### P2：Expressive 表现力高光与大屏细节

#### P2-1 主题层完备化（`SubTraceTheme.kt`、`ThemePreference.kt`、`SubTraceApp.kt`）

- **现状与位置**：`SubTraceTheme.kt` 未传定制 `typography` 与 8 档 `shapes`；非动态色回退为偏保守的 `Tonal Spot`；无动态取色开关；`MediumFlexibleTopAppBar` 未使用 `subtitle` 槽位。
- **目标设计与实现要点**：
  1. 使用 Material Color Utilities 的 `Expressive`（或 `Vibrant`）方案基于种子色 `#006B60` 重新生成高辨识度且满足无障碍对比度的浅/深色品牌回退色板。
  2. 在 `ThemePreference.kt` 与设置页「外观」分组中新增 **「跟随壁纸动态取色」** `Switch`（API 31+ 默认开启，低版本或关闭时稳定回退品牌色板）。
  3. 在 `MaterialExpressiveTheme` 中显式配置 M3E 8 档 `Shapes`（含 `largeIncreased`、`extraLargeIncreased`、`extraExtraLarge`）与系统化 `Typography`（顶栏、卡片主标题、英雄卡数字、Section 标题强化 `*Emphasized` 字阶对比）。
  4. 一级页面 `MediumFlexibleTopAppBar` 启用 `subtitle` 槽位，呈现精炼上下文摘要（如订阅页「进行中 N 项」、联合会员页「进行中 N 组」、报表页当前周期名称）。

#### P2-2 报表趋势图 Hero Moment（`ReportScreen.kt`）

- **现状与位置**：`ReportScreen.kt` 的 `ReportTrend` 选中框瞬间跳格、切周期柱高硬跳、分类占比进度条硬跳，且仅支持点击不支持横向拖滑检视。
- **目标设计与实现要点**：
  1. **选中滑块弹簧滑动**：`ReportTrend` 选中柱背景 X 偏移通过 `animateFloatAsState(fastSpatialSpec)` 驱动；柱高与分类 `LinearProgressIndicator` 进度经 `animateFloatAsState(defaultSpatialSpec)` 平滑插值。
  2. **跟手拖滑检视 + 触觉反馈**：为 `Canvas` 增加 `detectHorizontalDragGestures`，手指横滑实时切换选中时段；每次跨越时段柱体触发一次 `HapticFeedbackType.TextHandleMove`。
  3. **图表可读性与金额动效**：补充轻量基线/最大刻度参考线与首尾时段刻度标注；`AmountFigure` 切换周期数值变化时使用轻盈的 `AnimatedContent` 过渡。

#### P2-3 大屏宽轨与质感细节打磨

- **现状与位置**：`SubTraceApp.kt` 中 `WideNavigationRail` 写死 `railExpanded = false`；全站长列表缺少 M3 滚动指示条；`EmptyPage` 仅为普通大圆角方块。
- **目标设计与实现要点**：
  1. **可展开 `WideNavigationRail`**：接入 `rememberWideNavigationRailState()`，为轨道顶部增加折叠/展开切换按钮，向 `WideNavigationRailItem` 显式传入 `railExpanded = railState.currentValue == WideNavigationRailValue.Expanded`，展开状态下头部自然切换为带文字的扩展 FAB。
  2. **非交互滚动条**：为 `SubscriptionDirectory`、`ReportScreen`、`HistoryScreen` 的长列表接入 `Modifier.nonInteractiveScrollbar`（按规范对 `scrollIndicatorState` 判空后挂载）。
  3. **空状态有机形状**：`EmptyPage` 图标容器采用 `MaterialShapes.SoftBurst.toShape()` 或 `Clover4Leaf.toShape()` 等柔和有机形状，呼应概览卡的 `Cookie9Sided`。

---

## 3. M3E 1.5.0 API 与实现避坑速查

> 编码时严格按以下已验证签名编写（详见 `.agents/skills/m3e/references/m3e-api-signatures.md`）：

1. **取用动效方案**：使用 `MaterialTheme.motionScheme.*Spec()`；**禁止**使用已在 1.5.0-alpha27 移除的 `LocalMotionScheme`。
2. **`Button` 双重载**：带 `shapes: ButtonShapes` 的为 M3E 重载（按压形变）；`ButtonDefaults.shapes()` / `ButtonDefaults.shapesFor(height)` 搭配使用，高度常量只有 `ExtraSmallContainerHeight`、`MinHeight`、`MediumContainerHeight`、`LargeContainerHeight`、`ExtraLargeContainerHeight`（**无 `SmallContainerHeight`**）。
3. **FAB 尺寸命名**：M3E 推荐使用的紧凑扩展 FAB 是 `SmallExtendedFloatingActionButton`（56dp），不要再用基线 `ExtendedFloatingActionButton`。
4. **`WideNavigationRailItem` 必填参数**：`railExpanded` 无默认值，必须显式传 `state.currentValue == WideNavigationRailValue.Expanded`（`isExpanded` 为内部属性，外部不可访问）。
5. **`Modifier.nonInteractiveScrollbar` 判空**：`listState.scrollIndicatorState` 返回可空类型 `ScrollIndicatorState?`，而修饰符参数非空，调用前必须判空。
6. **`LoadingIndicator` 延迟读取**：确定进度重载签名为 `progress: () -> Float`（lambda），避免每帧重组；仅在编译器明确报需要 opt-in 时添加 `@OptIn(ExperimentalMaterial3ExpressiveApi::class)`。
7. **`ModalBottomSheet` 关闭顺序**：永远在协程中 `sheetState.hide()` 完成后再改变控制组合的布尔状态。

---

## 4. 既有测试与无障碍语义契约

仓库 `app/src/androidTest/java/icu/gxb/subtrace/ui/` 存在 7 个端到端 UI 验收测试。重构期间**必须保持以下语义节点、标签与交互行为可用**：

| 测试文件 | 必须保留的语义/文本/交互契约 |
| --- | --- |
| `SubscriptionFlowTest.kt` | • `contentDescription("新建订阅")`<br>• `testTag("subscription-directory")`<br>• `hasText("搜索订阅")`、`hasText("筛选与排序")`、`hasText("登记付费")`、`hasText("编辑")`、`hasText("修改历史")`、`hasText("筛选付费记录")`、`hasText("清除付费筛选")`、`hasText("保存")`<br>• `contentDescription("返回")`<br>• `DateField` 合并语义同时包含字段标签与日期文本（如 `hasText("服务开始日期") and hasText(dateText(...))`、`hasText("到期日") and hasText(dateText(...))`）<br>• **允许的同步测试更新**：若列表/卡片切换改为 `IconToggleButton`，须设 `contentDescription = if (cards) "切换为清单" else "切换为卡片"`，并**同步更新** `SubscriptionFlowTest.kt` 第 66–71 行为按 `contentDescription` 查找，不得削弱状态持久化断言 |
| `ReportFlowTest.kt` | • `hasText("报表")`、`contentDescription("上一月")` / `"下一月"`、`hasText("按年")`、`hasText("自定义")`<br>• `contentDescription("摊销成本和实付净额趋势")` 的 `Canvas` 必须保留 `ProgressBarRangeInfo`、`SemanticsActions.SetProgress`、`focusable()` 与左右方向键响应<br>• `contentDescription("导出实付流水 CSV")` 与 `"导出摊销明细 CSV"`<br>• `hasText("摊销成本")`、`hasText("实付净额")` |
| `WideLayoutTest.kt` & `AdaptiveShowcaseTest.kt` | • `testTag("subscription-directory")`、`hasText("选择订阅以查看详情")`<br>• `AmountFigure` 合并语义（`hasText("当日日均摊销") and hasText(...)`）与 `DetailLine`（`hasText("实付净额") and hasText(...)`）<br>• 导航项 `hasClickAction() and hasText("报表"/"订阅")` 支持 `assertIsSelected()`，且 `< 600dp` 位于底部、`>= 600dp` 位于左侧、`>= 840dp` 双栏并排 |
| `AppAssociationFlowTest.kt` | • `LinkedAppPicker` 改为 `ModalBottomSheet` 后须保留标题 `"选择应用"`、搜索框标签 `"搜索应用名或软件包名"`、空态文案 `"没有符合条件的应用"`、含 `app.packageName` 的可点击列表项，以及 `"关联应用"` / `"更换关联应用"` / `"解除关联"` / `"打开应用"` |
| `BundleFlowTest.kt` | • `contentDescription("新建联合会员")`、`"关联已有订阅"`、`"搜索名称或分类"`、`"没有匹配的订阅"`、`"新建子订阅"`、`"按天数"`、`"权益天数"`、`"修改历史"` |
| `SubscriptionIconFlowTest.kt` | • `"订阅图标"`、`"图形"`、`"品牌"`、`"自动"`、`contentDescription("强调色")`、`"搜索品牌"`、`"使用图标"` |

---

## 5. 编码 Agent 交付要求

1. **按阶段落地**：按 `P0 → P1 → P2` 推进，保持提交边界清晰；严禁修改与 UI/动效无关的领域算法与账本存储格式（`GLOSSARY.md` / `docs/adr/`）。
2. **每阶段自检**：每个阶段完成后运行本地单元测试与 Debug 构建：
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
   若当前环境连接了设备或模拟器，同时运行 UI 仪表化测试：
   ```bash
   ./gradlew connectedDebugAndroidTest
   ```
3. **补充新行为测试**：为新增或变更的核心 UI 状态补充测试（例如：动态取色偏好持久化、`LinkedAppAvatar` 多尺寸一致性、切 Tab / 切报表周期不重置为 `null` 的缓存行为）。
4. **交付说明**：最终回传需列出：修改文件清单、新增 `@OptIn` 清单、实际运行的验证命令与通过结果、已实机/模拟器目视验证的尺寸与未覆盖项。

---

## 6. 验收清单（Acceptance Checklist）

验收评审时将按以下 4 组共 30 项逐一核验（全部打勾方可通过）：

### A. 动效与过渡（10 项）
- [ ] **A1** 首次加载完成后，切换底部「订阅 / 联合会员 / 报表」Tab 与切换报表月份/年份时，页面不再出现 `LoadingLedger` 闪屏或内容高度塌陷。
- [ ] **A2** 全部 3 处 `ModalBottomSheet`（筛选面板、关联订阅选择器、图标选择器）及迁移后的应用选择器，无论手势还是点击按钮关闭均有完整的平滑下滑退场动画。
- [ ] **A3** 顶级 Tab 切换使用 `AnimatedContent` 轻淡入微缩放过渡，无生硬闪切或错误方向横滑。
- [ ] **A4** `NavDisplay` 进出页面、预测性返回手势与双栏右侧详情切换均由 `MaterialTheme.motionScheme` 驱动，过渡连贯自然。
- [ ] **A5** `ShortNavigationBar` 显隐与悬浮 FAB 显隐/文案切换各自独立且平滑，不造成列表内容单帧跳动；FAB 随列表滚动方向自然折叠/展开，从详情页返回列表页保持原顶栏折叠状态。
- [ ] **A6** `LedgerOverview` 展开/收起顺滑，无外层 `animateContentSize` 与网格 `animateItem` 叠加产生的回弹抖动。
- [ ] **A7** 全站所有折叠面板（联合会员成员表单、修改历史 Diff、付费筛选与区间核对、订阅表单条件块、外币折算块）均有 `AnimatedVisibility` 过渡且箭头统一旋转。
- [ ] **A8** 订阅、联合会员、报表、修改历史列表项增删/重排及清单与卡片视图切换均配置基于 `MotionScheme` 的柔和动画。
- [ ] **A9** 核心按钮按压呈现 M3E 圆角形变；保存加载态与图标选择高亮状态切换平滑；报表趋势图支持弹簧滑块、跟手拖滑检视、触觉反馈，柱高与分类进度条有数值插值动画。
- [ ] **A10** 系统开启「移除动画 / 减弱动态效果」时，无卡死、闪烁或半截状态残留，所有终态信息完整可读。

### B. M3E 视觉与组件合规（10 项）
- [ ] **B1** 全项目代码中不再出现 M3E 已淘汰的 `SegmentedButton` / `SingleChoiceSegmentedButtonRow` 与基线 `ExtendedFloatingActionButton`。
- [ ] **B2** `LinkedAppPicker` 已从 `AlertDialog` 迁移为与全站一致的 `ModalBottomSheet`（无「取消」放进 `confirmButton` 的反模式）。
- [ ] **B3** 全站局部/按钮加载指示统一使用 M3E `LoadingIndicator` / `ContainedLoadingIndicator`，无遗留旧版 `CircularProgressIndicator`。
- [ ] **B4** 全应用图标风格统一为 Rounded 系列；报表切期箭头不再与返回导航箭头混淆。
- [ ] **B5** 订阅列表顶部工具区已精简（单行快捷筛选 + 统一胶囊搜索栏内嵌筛选/视图切换），首屏可展示更多有效订阅项；全站搜索栏视觉统一。
- [ ] **B6** 订阅、付费、联合会员详情页操作层级清晰：主操作使用 `ButtonGroup` 或主/次分级按钮，低频与破坏性操作收敛至管理分组或溢出菜单，消灭散落裸 `TextButton`。
- [ ] **B7** `LedgerOverview` 英雄卡完成精细化：日期徽章尺寸受控、可点击摘要行具备明确交互提示、展开按钮与「未来 30 天到期」列表符合 M3E 规范。
- [ ] **B8** 表单头部已分组，`DateField` 与相邻输入框高度、圆角、轮廓一致；报表明细/流水与修改历史已全面升级为正确分组的 `SegmentedListItem`；订阅卡片与联合会员卡片样式统一。
- [ ] **B9** `LinkedAppAvatar` / `AppAvatar` 在 `28dp`、`40dp`、`64dp` 等尺寸下图标与首字比例完全正确。
- [ ] **B10** 主题接入 Expressive 品牌回退色板、8 档 `Shapes`、`*Emphasized` 排版层级、设置页「动态取色」开关，以及一级页面 `MediumFlexibleTopAppBar` 副标题与有机空状态形状。

### C. 自适应与无障碍（6 项）
- [ ] **C1** 窄屏（`< 600dp`）、中等屏（`600–839dp`）与宽屏双栏（`>= 840dp`）布局切换正常；大屏 `WideNavigationRail` 支持展开/折叠且状态正确。
- [ ] **C2** 浅色、深色、动态取色与品牌回退色四套色彩下对比度达标，无浅字配浅底或表面层级糊成一片的情况。
- [ ] **C3** 系统字体放大至 `1.3x–1.5x` 时，英雄卡金额与 `Cookie9Sided` 徽章、表单行、卡片与按钮均无截断、重叠或溢出。
- [ ] **C4** 所有可点击控件（含图标切换、筛选触发、提醒行、折叠头、菜单项）触控目标均 `>= 48dp`。
- [ ] **C5** `ReportTrend` 在无障碍焦点、键盘左右键、`ProgressBarRangeInfo` 与 `SetProgress` 下均正常工作，且与新拖滑手势不冲突。
- [ ] **C6** 长列表挂载 `nonInteractiveScrollbar` 前已完成 `scrollIndicatorState` 判空保护，滚动及空列表场景无崩溃。

### D. 构建与自动化测试（4 项）
- [ ] **D1** `./gradlew testDebugUnitTest` 全部通过，无跳过或放宽的断言。
- [ ] **D2** `./gradlew assembleDebug` 构建零错误通过。
- [ ] **D3** 第 4 节所列 7 个 UI 仪表化测试在真机/模拟器上全部通过（含按契约同步更新后的视图切换用例）。
- [ ] **D4** 新增改动具备对应自动化测试覆盖，且无无关业务逻辑或持久层回归。
