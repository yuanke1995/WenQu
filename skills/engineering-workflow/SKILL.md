---
name: engineering-workflow
description: 综合工程工作流。用于软件项目的想法整理、需求分析、联网调研、文档先行、详细设计、界面原型、测试用例设计、编码实现、bug 修复、代码检查、重构优化、Git 提交和交付；当用户提到重构、优化代码、整合重复代码、代码减法、package 调整、大类拆分或 Java 写法升级时必须读取重构工作流；区分轻量任务与较大业务需求，要求中文文档优先、渐进式加载规则、保护用户改动、验证后交付。
---

# 综合工程工作流

作为工程总控入口使用。先判定任务类型和轻重，再按需读取 `references/` 细则；不要一次加载全部规则。

## 先做判断

1. 读取项目本地规则：`README*`、`AGENTS.md`、`CLAUDE.md`、`.codex/`、`.cursor/rules/`、`docs/`、`design/`。
2. 查看 `git status`，识别用户已有改动。
3. 判定任务类型：需求、设计、原型、编码、bug、review、重构、文档整理、提交。
4. 判定任务规模：
   - 轻量任务：小 bug、小文档、小配置、小样式、小范围优化；不强制完整文档流程，在交付说明或 commit 中体现。
   - 重要任务：新项目、新模块、较大业务功能、核心流程、接口契约、数据结构、权限、安全、支付、部署；必须文档先行。

## 按需读取

### 强制读取规则

- 用户只要提到“重构、优化代码、整合代码、重复代码、代码减法、package 调整、大类拆分、技术栈统一、Java 版本写法升级”中的任一意图，必须先完整读取 `references/workflows/refactor.md`，不能只依赖本文件摘要直接分析或修改。
- 重构涉及代码修改时，还必须读取 `references/workflows/implementation.md`、`references/constraints/programming.md`、`references/constraints/testing.md` 和 `references/constraints/git.md`。

- 所有改文件任务：读 `references/constraints/git.md`。
- 编码实现：读 `references/workflows/implementation.md`、`references/constraints/programming.md`、`references/constraints/testing.md`。
- 需求、想法、整理需求、较大业务功能：读 `references/workflows/requirement.md`、`references/templates/requirement-template.md`。
- 详细设计、架构、方案：读 `references/workflows/design.md`、`references/templates/design-template.md`。
- 文档整理、新项目目录、docs/design 结构：读 `references/constraints/documents.md`、`references/constraints/project-structure.md`。
- bug 修复：读 `references/workflows/bug-fix.md`。
- 代码检查、review：读 `references/workflows/review.md`。
- 代码优化、重复代码、重构：按上面的强制读取规则执行。
- Java 项目：读 `references/specific/java-common.md`；公司 Java 项目再读 `references/specific/java-company.md`。
- 前端或静态交互原型：读 `references/specific/frontend-common.md`。
- 数据库、迁移、索引、事务：读 `references/specific/database-common.md`。

## 总流程

1. 轻量任务：理解上下文 -> 检查现有可复用能力 -> 列短清单 -> 修改 -> 验证 -> 交付说明；需要提交时用规范 commit。
2. 重要任务：需求分析 -> 用户确认 -> 详细设计 -> 用户确认 -> 询问是否需要界面原型 -> 测试用例设计 -> 用户确认 -> 编码 -> 验证 -> 交付。
3. 新项目：必须先建中文文档结构并完成需求/设计，不直接编码。
4. 已有项目重要改动：先分析影响面和变更方案，用户确认后再编码。

## 通用硬规则

- 项目本地规范优先；没有本地规范时使用本 Skill。
- 文档、目录、图表说明、需求和设计内容优先中文。
- 不回滚、覆盖、格式化无关文件。
- 不夹带无关重构。
- 所有编码任务在新增公共方法、类或组件前，必须先搜索项目中的同类实现、调用方、测试和配置，确认不能直接复用或扩展已有稳定语义。
- 复用判断顺序：直接复用已有能力 -> 扩展已有正式业务概念 -> 类内私有方法 -> 新建公共抽象；不得用新的转发层、包装类或工具类掩盖代码膨胀。
- 新抽象必须有清晰业务归属和真实复用价值；若生产代码净增加，必须说明新增部分为何属于需求本身，而不是重构附带功能。
- 不写重复代码块；发现重复时先列优化清单。
- 用户要求“代码优化/检查/重构”时，先给清单，等确认后再改。
- 验证失败必须说明命令、现象、判断和下一步。
- 最终回复包含：改动摘要、验证结果、未完成项或风险。
