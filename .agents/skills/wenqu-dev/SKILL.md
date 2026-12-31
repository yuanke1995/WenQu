---
name: wenqu-dev
description: 问渠（wenqu）开发流程技能。在本仓做任何开发（新功能、修 bug、重构、调样式）、生成任何文件（效果图、方案、截图、脚本）或问「某功能现状 / 接下来做什么」时先加载并照做：先盘影响面、再守边界、完工做受影响面回归，并附环境速查、提交纪律与文件落点。
---

# 问渠开发流程

主轴：**这个仓最贵的损失不是没做出新功能，是把好的改烂了。** 每次改动走三道闸：盘影响面 → 守边界 → 回归受影响面。

## 第一步：动手前——影响面盘点

改任何共享代码前，按序回答四问（说清即可，不必写文档）：

1. **被谁共用？** grep 调用方与引用方；改签名、语义、默认值时列出全部受影响路径——第三步要用这份清单。
2. **有没有第二真相源？** 改一处要同步全部：
   - 菜单图标白名单：PermissionsPage / AppLayout 两份 ICONS + RbacSeedRunner 种子，三处同步；
   - 设置项：`config-schema.json` 是设置页唯一 schema 源，运行时默认值以 ConfigDefaults/defaults() 为准；
   - AI 契约：提示词源 + 前端校验器 + 自测三处；
   - 新表落库：schema.sql +（全局表）GLOBAL_TABLES + 种子/迁移。
3. **存量兼容吗？** 默认不为历史数据写兜底分支。例外必须保留：仍生效的外部契约、安全默认（NULL=关闭/拒绝）、审计与数据完整性校验、业务 NULL 语义。删兼容分支前先查存量数据是否仍触发（计数/哈希复算），并写清触发条件。
4. **有没有人在做同一块？** 查 [design/roadmap.md](../../../design/roadmap.md) 的「活跃线」——并行会话多，撞车先查。
5. **改造先出稿**：界面大改先出效果图、功能改造先出方案，经用户确认再改代码；产出落 `design/`（见「文件落点」）。

涉及具体技术域前，先扫一遍 [design/hazards.md](../../../design/hazards.md) 对应节，命中的回归加进完工清单。

## 第二步：动手时——边界纪律

- **先证机制再动手**：先找到能解释全部症状的机制再改；解释不了的症状不许略过。
- **不做补丁式修复**：不加默认值、兼容分支、兜底或吞异常盖症状；改完要能回答「原问题为什么不会再发生」。
- **改动范围 = 拍板范围**：顺手发现的邻居 bug 记进账本「遗留债」，不混进当前提交。
- **不加第二真相源**：两处代码各说各话时，先收编成一处再改。

## 第三步：完工前——受影响面回归

1. 拿第一步的受影响路径清单**逐条真机走一遍**，不是只测新功能。
2. 集成边界（前后端契约、模型输出、文件解析）用真实数据验；单测全绿不代表真机不炸。
3. 验**提交态**（干净 HEAD / git worktree），不验混着并行 WIP 的工作区。
4. 验证反模式（假绿、并发会话干扰、错栈排查等）见 [design/hazards.md](../../../design/hazards.md)「假绿 / 假故障」节。
5. 跑 `git status --short`：根目录无新条目，`??` 只在 `design/` 内。

## 环境速查

| 项 | 值 |
|---|---|
| 后端调试 | 8090 = IDEA 调试进程，**永远勿杀**；独立自验栈用 8091 jar（仓库根启动） |
| 上下文 | `/ai`；API 前缀 `/ai/api/ai` |
| 前端 | `web/`，vite dev（5800，`/proxy` → 8090/ai）；后端不托管静态 |
| 编译 | 本机无全局 mvn，用 `/Applications/IntelliJ IDEA.app/Contents/plugins/maven-plugin/lib/maven3/bin/mvn`；`-pl` 须带 `-am` |
| MySQL | root 免密；开发库 `wenqu_ai`（`ai_doc_assistant` 是旧库） |
| 私有配置 | `config/application-local.yml`（gitignored，不 force add） |
| JWT | 密钥固定，可自签直登 |
| 线上 | 腾讯云 docker 栈 49.232.129.201，可自签 token 直测 |

临时栈纪律：起完必须核验代理指向；收尾清掉造的临时用户/数据连后端自动补建的 implicit 行。

## 提交纪律

- 用户要求时才提交；直接 master；中文 conventional commit（`类型(范围): 描述`，细则见 CONTRIBUTING.md）。
- 并行会话共用暂存区：只提自己的 hunk 用 `git hash-object -w <file>` + `git update-index --cacheinfo`；整文件属于自己才整文件 add。
- 提交后 `git show --stat` 核对文件清单；卷入别人的改动就 `git reset HEAD~1 -- <path>` + `--amend` 剥离。
- 不入库：`src/test/java/**/manual/`、`dumps/`、可再生产物（`.trae/`、`.playwright-mcp/`、`.screenshots/`、`preview/`、`.mockup/`）、`.zcode/`。`design/` 随仓入库。

## 用户可见文案

详细程度、披露方式与视觉风格随各期改版方案拍板；以下为与改版无关的稳定口径：

- **用户可见文案禁用开发术语**，换日常说法：

  | 术语 | 用户侧说法 |
  |---|---|
  | fail-loud / fail-closed | 直接报错 / 默认拒绝，不静默跳过 |
  | trace | 执行记录、节点记录 |
  | topK | 召回条数 |
  | embedding | 向量化 |
  | provisioner | 沙盒服务 |
  | cron | 定时规则 |
  | DSL | 工作流定义、画布快照 |
  | RAG / GraphRAG | 检索设置 / 知识图谱 |
  | webhook | 外部回调 |
  | schema | 配置字段 |
  | LLM / system prompt | 模型 / 系统提示词 |
  | tok | tokens |

  代码注释、README、对外对接文档（ApiDocsPage）不受此限；接口路径等字段值原样保留。
- **落点一起改**：前端 `hint/desc/sub/tip/note/foot`、`title/tooltip/placeholder`、toast/弹窗；`config-schema.json` 的 `title/note/tips/editable`；后端 `BizException` 等用户可见报错。
- **平台侧服务不写「本地/自建/localhost」**，统一「平台内置XX服务」；「本地」仅限开发注释与部署文档。
- **提交前自检**：搜 `fail-loud|provisioner|embedding|topK|GraphRAG|DSL|cron|webhook|LLM`（前端 + `config-schema.json` + `BizException`），确认用户可见文案干净。

## 工具说明（模型可见文案）

加/改工具说明前读 [design/tool-copy.md](../../../design/tool-copy.md)。三条要点：

- 说明是模型唯一通道（问渠无 per-tool 提示词段），边界（只读/副作用/不适用）必须写进 `@Tool` 说明本身；
- 一条事实只说一次：参数规则进 `@ToolParam`，跨工具「该用谁」进 `ToolDiscipline`；
- 说明整段下发不压缩，超 400 字或含元指令会被 `ToolCopyDisciplineTest` 拦。

## 文件落点（强制）

生成任何文件前先定落点；不在表内先登记再建：

| 生成物 | 落点 | 入库 |
|---|---|---|
| 效果图 HTML 原型 | `design/mockups/<线名>/<线名>.html` | 是 |
| 效果图截图 / 资产 | `design/mockups/<线名>/assets/` | 是 |
| 方案 / 实施计划 / 评审清单 | `design/plans/<线名>.md` | 是 |
| 路线图账本 / 雷区清单 / 工具文案口径 | `design/roadmap.md`、`design/hazards.md`、`design/tool-copy.md` | 是 |
| 一次性验证脚本、抓包、日志、临时导出 | 系统临时目录（`mktemp -d`），用完即删 | 否 |
| 长期可复用脚本 | `scripts/`（按既有子目录） | 是 |
| 测试夹具 / 回放样本 | `fixtures/` | 是 |
| 运行时数据、日志、构建产物、私有配置 | 工具默认位置（`data/`、`data.ms/`、`logs/`、`target/`、`user-data/`、`config/application-local.yml`） | 否 |

硬规则：根目录不新增条目（新目录先登记）；`design/` 只放成品，调试截图不进；一次性产物用完即删；同一功能共用路线图线名作中文文件名。

## 路线图账本

[design/roadmap.md](../../../design/roadmap.md) 是开发路线的单一事实源：

- 开工前查「活跃线」（撞车检查 + 上下文）；
- 完工回写：补 commit hash + 日期；「待拍板」落定一项转正一项；
- 新立项：方案 `design/plans/<线名>.md`、效果图 `design/mockups/<线名>/`，账本加一行指向它们；
- 状态变化随手回写，不攒批。

## 与 CONTRIBUTING / 会话记忆的关系

CONTRIBUTING.md 是对外贡献者口径；本技能是内部开发纪律，冲突时内部纪律优先但不破坏对外口径。会话记忆补充时效性细节；冲突时以核实过的为准，并顺手更正本技能与 `design/` 文档。
