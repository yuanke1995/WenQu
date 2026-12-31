# 测试约束

编码前先设计测试用例；轻量任务可在清单中简写。

## 必选覆盖

- API 接口测试：HTTP、RPC、Controller、Route。
- 契约测试：Java interface、TypeScript interface、Go interface、Python Protocol/ABC、Service contract。
- 单元测试：核心函数、领域逻辑、工具函数。
- 集成测试：数据库、缓存、消息、外部服务。
- 边界测试：空值、非法值、重复提交、并发、权限不足。
- 异常测试：超时、下游失败、事务回滚、幂等失败。
- 回归测试：bug 修复必须覆盖复现路径。
- 安全测试：鉴权、越权、输入校验、敏感信息。

## 执行

- 优先运行相关测试，再按风险扩展到 lint、typecheck、build、集成测试。
- 无法运行时说明原因和替代验证。
- 失败时判断是否由本次改动引入。
