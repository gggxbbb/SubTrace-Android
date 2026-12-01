# GitHub Issues

需求、缺陷和规格记录在 `gggxbbb/SubTrace-Android`。从仓库内运行 `gh`，首次创建议题前用 `gh repo view --json nameWithOwner` 核对目标。

使用 `gh issue list` 查找议题，用 `gh issue view <编号> --comments` 阅读正文和讨论。发布规格或任务时使用 `gh issue create --title "标题" --body-file <文件>`。使用 `gh issue edit` 更新标签。关闭议题前先用 `gh issue comment` 记录原因，再用 `gh issue close` 关闭。

用 GitHub 子议题记录任务拆分，用 GitHub 议题依赖记录阻塞关系。所有前置议题关闭后即可开始处理。使用 `wayfinder` 时，给主议题添加 `wayfinder:map` 标签，从尚未分配且前置议题均已关闭的子议题中按顺序领取任务。

PRs as a request surface: no.
