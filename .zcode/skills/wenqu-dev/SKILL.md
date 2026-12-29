---
name: wenqu-dev
description: 问渠三仓（wenqu / dynamic-form / dynamic-form-vue）开发规范——防回归三道闸、已知雷区清单、环境与验证栈速查、提交纪律、用户可见文案规范、AI 生成文件落点、路线图账本。凡在这三仓做任何开发（新功能、修 bug、重构、调样式）、生成任何文件（效果图、方案、截图、脚本）或问「某功能现状 / 接下来做什么」，动手前先走本技能：查影响面、查雷区、查账本、定落点，完工后回写。核心目标：做新功能不改烂已有功能，产物不散落。
---

# 问渠开发规范

一句话主轴：**这个仓最贵的损失不是没做出新功能，是把好的改烂了。** 每次改动过三道闸。

## 第一道闸：动手前——影响面盘点

改任何共享代码前，按序回答四问（说清即可，不必写文档）：

1. **被谁共用？** grep 调用方/引用方；改签名、语义、默认值时，列出所有受影响路径——这份清单第三道闸要用。
2. **有没有第二真相源？** 本仓多处存在「一份逻辑、多份同步物」，改一处必须同步全部：
   - 菜单图标白名单：PermissionsPage / AppLayout 两份 ICONS + RbacSeedRunner 种子，三处同步；
   - 设置项：`config-schema.json` 是设置页唯一 schema 源；运行时默认值以 ConfigDefaults/defaults() 为权威，三层口径别混；
   - AI 契约：提示词源 + 前端校验器 + 自测三处；
   - 新表落库：schema.sql +（全局表）GLOBAL_TABLES + 种子/迁移，缺一 runtime 才炸。
3. **存量兼容吗？** 默认**不再为历史数据写代码兜底**：老会话/存量库行缺新字段时按缺失处理；需要展示的派生字段由服务端读取时补齐（如产物 `preview`），或走一次性数据迁移。前端只消费服务端下发的权威字段，不在展示层自行回退猜类型。
   - **例外（必须保留）**：仍在生效的契约（未下线客户端/外部调用方）、安全默认（NULL=关闭/拒绝）、审计链与数据完整性校验、业务 NULL 语义（如 NULL=开/继承）。
   - **删除任何兼容分支前，先查线上/本地存量数据是否仍触发**（表计数/哈希复算），不能只凭注释判断；确需保留的，注释写清触发条件与数据依据，并回写账本。
4. **有没有人在做同一块？** 查 [references/roadmap.md](references/roadmap.md) 活跃线。并行会话很多，撞车先查——2026-10-06 一次审计里四节路线图已被并行会话做掉。
5. **改造先出稿，确认再做**：涉及界面（UI/UX）改造且改动较大时，先出效果图；功能改造先出方案。效果图/方案经用户确认后才开始改代码，未确认前不动实现。产出一律落 `design/`（见「AI 生成文件落点」），不散落在根目录或临时目录。

涉及具体技术域（建表/mapper、antdv 组件、设计器撤销、iframe、验证方法）时，先读 [references/hazards.md](references/hazards.md) 对应节——全部条目来自真实回归史，命中就把对应回归加进完工清单。

## 第二道闸：动手时——边界纪律

- **先证机制再动手**：本仓多次「三层根因」案例证明表层诊断常是错的。定位到现象后，先找到能解释全部症状的机制，再改；解释不了的症状不许略过。
- **不做补丁/兜底式修复**：解决问题不是加默认值、加兼容分支、加兜底分支或吞异常把症状盖住，而是找到根因并彻底解决。改完要能回答「原来的问题为什么不会再发生」；只能临时压制的，记进遗留债并继续追根因，不得把兜底当终态。
- **改动范围 = 拍板范围**：顺手发现邻居 bug 记下来（账本「遗留债」），不混进当前提交，不顺手修。
- **不加第二真相源**：发现两处代码各说各话，先收编成一处再改，而不是负责任地同步改两处。

## 第三道闸：完工前——受影响面回归

1. 拿出第一道闸盘点的受影响路径清单，**逐条真机走一遍**——不是只测新功能。
2. 集成边界（前后端契约、模型输出、文件解析）必须用真实数据验；单测全绿不代表真机不炸。
3. 验证验的是**提交态**（git worktree / 干净 HEAD），不是混着并行 WIP 的工作区。
4. iab 真机验收的坑（过期合成帧、rAF 饿死、teleport 定位器失灵）见 hazards.md「假绿」节。
5. 自检文件落点：`git status --short` 里根目录无新条目，`??` 只出现在 `design/`（见「AI 生成文件落点」）。

## 环境速查

| 项 | 值 |
|---|---|
| 后端调试 | 8090 = IDEA 调试进程，**永远勿杀**；自验独立栈用 8091 jar（从仓库根启动） |
| 上下文 | `/ai`；API 前缀 `/ai/api/ai` |
| 前端 | `web/`，vite dev（端口 5800，`/proxy` → 8090/ai）；后端不托管静态 |
| 编译 | 本机无全局 mvn，用 `/Applications/IntelliJ IDEA.app/Contents/plugins/maven-plugin/lib/maven3/bin/mvn`；`-pl` 须带 `-am` |
| MySQL | root 免密；开发库 wenqu_ai（ai_doc_assistant 是旧库） |
| 私有配置 | `config/application-local.yml`（gitignored，不 force add） |
| JWT | 密钥固定，可自签直登 |
| 兄弟仓 | dynamic-form：8000 前端 → 8080 后端、MySQL dtbd 库、登录 `/dtbd/login?user=admin`、API 头 X-Token；dynamic-form-vue 配套 |
| 线上 | 腾讯云 docker 栈 49.232.129.201，可自签 token 直测 |

临时栈纪律：起完必须核验代理指向；收尾把造的临时用户/数据连后端自动补建的 implicit 行一起清掉。

## 提交纪律

- 用户要求时才提交；直接 master；中文 conventional commit（`类型(范围): 描述`，细则见 CONTRIBUTING.md）。
- **并行会话共用暂存区**：`git add` 会把别人未提交的 hunk 卷进来（真实发生过）。只提自己的 hunk 用 `git hash-object -w <file>` + `git update-index --cacheinfo`；整文件属于自己才整文件 add。
- 提交后 **`git show --stat` 核对文件清单**——发现卷入，`git reset HEAD~1 -- <path>` + `--amend` 剥离。
- 不入库：`src/test/java/**/manual/`、`dumps/`、可再生产物（`.trae/documents/`、`.trae-html-share-packages/`、`.playwright-mcp/`、`.screenshots/`、`preview/`、`.mockup/`）、`.zcode/`（skills 例外，随仓走）。`design/` 相反，随仓入库。

## 用户可见文案规范

文案详细程度、表单信息披露方式、触控热区与视觉风格**不预设全局禁令**，随各期改版方案与效果图拍板（可用 `ui-ux-pro-max` 的通用 UX/无障碍准则作候选与查漏）。以下仅保留与具体改版无关的稳定口径：

- **用户可见文案禁用开发术语**，一律换日常说法：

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
- **落点要一起改**：前端 `hint/desc/sub/tip/note/foot` 与 `title/tooltip/placeholder`、toast/弹窗；`config-schema.json` 的 `title/note/tips/editable`（设置页问号说明）；后端 `BizException` 等会弹给用户的报错。
- **平台侧服务不写「本地/自建/localhost」**：统一「平台内置XX服务」；「本地」仅限开发注释与部署方文档。
- **提交前自检**：搜 `fail-loud|provisioner|embedding|topK|GraphRAG|DSL|cron|webhook|LLM`（前端 + `config-schema.json` + `BizException`），确认用户可见文案不含开发术语。

## 工具说明（模型可见文案）

加工具、改工具说明前先读 [references/tool-copy.md](references/tool-copy.md)。三条最常踩的：

- **说明是模型唯一通道**：问渠没有 DSH 那种 per-tool 提示词小节，边界（只读/副作用/不适用）必须写进 `@Tool` 说明本身。
- **一条事实只说一次**：参数规则进 `@ToolParam`；跨工具「该用谁」进 `ToolDiscipline`（SSH/桌面、知识/联网/历史、批量/单件、拍板/进度、现写/已落盘五对），不写进任何一把工具的说明。
- **说明整段下发，不压缩到首句**：压掉边界会让只读工具被当成能力探针；说明长就在源头写短，`ToolCopyDisciplineTest` 拦住 400 字以上与元指令。

## AI 生成文件落点（强制）

**生成任何文件前先定落点，再动手**：落点不在下表就先在本节登记，不许随手建目录或丢在根目录。

| 生成物 | 落点 | 入库 |
|---|---|---|
| 效果图 HTML 原型 | `design/mockups/<线名>/<线名>.html` | 是 |
| 效果图截图 / 资产 | `design/mockups/<线名>/assets/` | 是 |
| 方案 / 实施计划 / 评审清单 / 效果图说明 | `design/plans/<线名>.md` | 是 |
| 一次性验证脚本、抓包、日志、临时导出 | 系统临时目录（`mktemp -d`），结束即删 | 否 |
| 长期可复用脚本 | `scripts/`（按既有子目录分类） | 是 |
| 测试夹具 / 回放样本 | `fixtures/` | 是 |
| 运行时数据、日志、构建产物、私有配置 | 工具默认位置（`data/`、`data.ms/`、`logs/`、`target/`、`user-data/`、`config/application-local.yml`），不手动创建 | 否 |

硬规则：

1. **根目录不新增条目**：根下只允许已登记的代码/配置/部署目录（`src/`、`web/`、`config/`、`deploy/`、`scripts/`、`fixtures/`、`design/`、`sdk/` 等）和标准运行时目录；新目录一律先登记再建。`sdk/` 放对外语言 SDK（`sdk/js/`、`sdk/python/`，各自独立包管理，不混进 web/ 与 src/）。
2. **成品与中间物分开**：`design/` 只放成品稿；调试截图、中间渲染、临时导出不进 `design/`。
3. **一次性产物用完即删**，不留下「等以后清理」的垃圾。
4. **生成后自检**：跑 `git status --short`，根目录不得出现新条目，`??` 只允许出现在 `design/` 内；命中就按上表挪走或删除。
5. **命名对齐线名**：同一功能的方案、效果图、账本条目共用路线图「活跃线」的线名（中文文件名），一眼能对上。

- 单文件原型可直接 `design/mockups/<线名>.html`；带 assets 的用子目录。
- 新立项：方案与效果图分别落上面两处，账本「活跃线」指向这两个路径。
- 迁移旧稿时同步修正引用路径（账本、代码注释里的 `docs/...`、`.zcode/plans/...`）。
- 根目录冒出陌生目录：先查归属；可再生就删并加进 `.gitignore` 的「工具生成的临时产物」块，有留档价值就并入 `design/`，并同步更新本节。

## 路线图账本

[references/roadmap.md](references/roadmap.md) 是开发路线的单一事实源（它存在的原因：路线图曾两度随 gitignored 目录散失、排期状态不明）：

- **开工前**查「活跃线」：撞车检查 + 上下文（这条线为什么做、做到哪、有没有待拍板阻塞）。
- **完工时**回写：条目补 commit hash + 日期；「待拍板」区落定一项转正一项。
- **新立项**：方案放 `design/plans/<线名>.md`、效果图放 `design/mockups/<线名>/`（见上节），账本「活跃线」加一行指向它们。
- 状态变化随手回写，不攒批。

## 与 CONTRIBUTING / 会话记忆的关系

- CONTRIBUTING.md 是对外贡献者口径（PR 规范、快速开始）；本技能是内部开发纪律，冲突时内部纪律优先，但对外口径别破坏。
- 会话记忆里有更细的坑账与案例细节；本技能收编稳定约定，记忆补充时效性细节。两者冲突时以核实过的为准，并顺手更正本技能——账本和雷区清单都是活文档。
