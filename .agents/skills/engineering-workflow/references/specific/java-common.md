# Java 通用约束

- 分层清晰：Controller、Service、Repository/Mapper、Domain、DTO、VO、Entity。
- Controller 不写业务逻辑。
- Service 承载事务和业务编排。
- Interface 表达契约，Impl 承载实现。
- DTO、VO、Entity 不混用。
- 参数校验前置。
- 统一异常处理。
- 统一返回结构。
- 统一日志规范；禁止输出敏感信息。
- 事务边界放在 Service 层。
- 数据库修改必须说明迁移、兼容、回滚。
- 单测覆盖 Service/Domain。
- API 测试覆盖 Controller。
- Interface/Service 契约要有测试或明确验证。
