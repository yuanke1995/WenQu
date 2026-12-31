# Git 约束

## 开工

- 先运行 `git status --short`。
- 识别用户已有改动；不要覆盖、回滚、格式化无关文件。
- 若目标文件已有用户改动，先读 diff，再决定如何叠加修改。

## 改动

- 一个任务一个闭环。
- 不混入无关清理、格式化、重命名。
- 不使用破坏性命令，除非用户明确要求。
- 提交前必须查看 diff。

## 提交

- 只有用户要求、项目流程要求、或任务明确以 commit 为交付物时才提交。
- 分块暂存，避免带入用户无关改动。
- 使用 Conventional Commits：

```text
<type>(<scope>): <subject>
```

- 允许类型：`feat`、`fix`、`docs`、`style`、`refactor`、`perf`、`test`、`chore`、`revert`、`build`、`ci`。
- 提交后在交付说明或任务清单中回填 commit hash/message。
