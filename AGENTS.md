## 提交与发版

- 新提交采用 [Conventional Commits 1.0.0](https://www.conventionalcommits.org/en/v1.0.0/) 的 `type(scope): description` 格式。`scope` 可省略。新增功能用 `feat`，修复缺陷用 `fix`，破坏兼容性的变更用 `!` 或 `BREAKING CHANGE:` 标记。标题用简洁的英文祈使句。
- 面向用户的功能、修复和兼容性变更随改动记入 [changelog.md](changelog.md) 的「未发布」小节。
- 修改隐私协议、服务条款及其他带有最后更新日期的文档时，必须将文档的最后更新日期同步修改为实际修改当天的日期，并检查所有语言版本的日期一致。
- 发布时禁止将 APK 和 AAB 构建产物上传至 GitHub，包括 GitHub Release 附件及 GitHub Actions 构建产物。发布包仅保存在本地 `.work/releases/` 目录。
- **已交付版本禁止覆盖。** 首次向用户提供 AAB 文件、路径或链接即视为交付，无论是否已在商店发布。保留原包及其交付路径，禁止替换文件、复用版本号或版本代码、移动或重建对应的 Git 标签。后续修复必须使用新版本号并递增版本代码。
- 仅在准备发布具体版本时修改 `gradle.properties` 中的 `subtrace.versionName` 和 `subtrace.versionCode`。发版按以下顺序执行。

  1. 按改动及其影响范围完成相关回归测试，覆盖受影响的调用方。涉及账本或持久化设置时，重新打开账本并测试备份导出、导入和恢复，核对数据、界面及「修改历史」。复用代码、依赖和相关环境均未变化的有效测试结果。
  2. 按 [README 的版本规则](README.md#版本与兼容性规则) 确定版本号，将待发布条目移入 `## <版本号> - YYYY-MM-DD` 小节并提交，保留顶部的「未发布」小节。
  3. 更新 `subtrace.versionName`，递增 `subtrace.versionCode`，用 `chore(release): bump version to <版本号>` 单独提交。这条提交只包含这两个版本字段的改动。
  4. 推送版本提交，从该提交构建并校验签名 AAB。候选包按提交 SHA 单独保存在 `.work/releases/` 的子目录中。用该 AAB 生成安装包，在 Android 模拟器上分别验证全新安装和从上一个已发布版本覆盖升级，核对升级前后的数据，逐项验证本次改动并记录结果。
  5. **回归测试、模拟器验证和 GitHub Actions 全部通过后，才可发布版本或交付 AAB。** 按版本提交的完整 SHA 核对所有工作流及任务的最终结果。检查缺失、排队中、运行中、失败、取消或跳过时，暂停发布和交付。修复后复验受影响的路径。版本提交变化时，重新核对新提交的发布包和全部检查结果。
  6. 在通过验证的版本提交上创建并推送带注释的 Git 标签 `v<版本号>`，确认远程标签指向该提交。若标签触发额外检查，等待全部通过后再发布。交付前核对 AAB 的版本号、版本代码和 SHA-256 与通过验证的候选包一致，交付时附上检查结果和模拟器验证记录。

## Agent skills

### Android 界面

- [material-3](.agents/skills/material-3/SKILL.md) 说明 Material 3 配色、排版、组件与无障碍要求。[上游版本](https://github.com/hamen/material-3-skill/tree/14385f2bf3804d8779f8b4db2604211f1e70b4c1/skills/material-3)
- [m3e](.agents/skills/m3e/SKILL.md) 提供 Material 3 Expressive 的 Compose 组件用法与交互规范。[上游版本](https://github.com/mfskys/M3E-Skills/tree/547d66a16a7392af2cdc39fd87dab2cc6ef35101)
- [material-design-3](.agents/skills/material-design-3/SKILL.md) 用于审查 Material 组件状态、视觉层级和屏幕布局。[上游版本](https://github.com/gdlbo/material-skill/tree/2e5acea3cc53b786a2d925f401ab3ec310feb95b)
- [adaptive](.agents/skills/adaptive/SKILL.md) 说明如何适配窗口尺寸、折叠屏、键盘和多栏导航。[上游版本](https://github.com/android/skills/tree/7f7b21730a605d112ca9f79b6e40105ce7b670ee/jetpack-compose/adaptive)

克隆仓库后运行 `git submodule update --init`，即可取得项目指定版本的 `material-design-3`。

### Issue tracker

需求和缺陷记录在 GitHub Issues。操作约定见 `docs/agents/issue-tracker.md`。

### Triage labels

GitHub Issues 使用五个默认分类标签。各标签含义见 `docs/agents/triage-labels.md`。

### Domain docs

整个应用共用一份术语表和一个架构决策目录。读写约定见 `docs/agents/domain.md`。
