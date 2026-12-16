# isass-nocode-generator

模型与持久化代码生成。生成 Entity、Criteria、Repository、Mapper 和 CRUD Service 骨架。

- EntityModelDefinition/EntityFieldDefinition 定义领域、枚举、类型与租户开关。限界上下文取自表名，领域和子域只读取 Java 模型声明，不再解析表备注中的领域标记。
- 生成实体不为普通关联生成字段、getter、setter 或 builder 参数；每个实例只生成一个非持久化 `relatedData` 关联容器，读写由操作和实际提交字段决定，不按来源分存。树结构保留独立父子契约。
- 生成器不输出关联目录、`associations()` 或目标实体导入。`loadRelated` 查询显式传资源与键，写入规则由所属业务的 NoCode 生命周期认领；新增两者都不需要重生成源实体。旧生成入口的 `setRelations` 不再影响产物，新项目不传此参数。
- DDL 只保留物理结构和说明；修改生成器/模板后重新生成 Entity 与 Criteria，不手改生成产物。已有 Service 的手写扩展不覆盖。
- Java 类型覆盖中的外部类型支持完整包名（如 `List<com.example.SnapshotNode>`）；生成时无同名冲突则导入并使用简单类名。`List<Map<String, Object>>` 等集合嵌套映射会同时导入 `List` 和 `Map`。
- `EntityFieldDefinition.secret("apiKey")` 声明密钥字段，生成 JSON 只写及 Lombok toString 排除注解；不改变数据库存储，不代替业务查询限制。内部复制不可通过 JSON 往返保留此类字段。
- 无主键表生成 IEntity 和普通 Criteria，不虚构 id 或 IIdCriteria；CRUD Service 的 PK 使用 Serializable 占位，仅执行不依赖 ID 的操作。
- 生成和测试均不使用 H2；已移除 H2 模型生成测试及依赖。
- Jackson 3 沿用 `com.fasterxml.jackson.annotation` 基础注解（jackson-annotations 2.x），不改为 tools 包；databind 的 JsonSerialize 等使用 `tools.jackson.databind.annotation`。内置枚举通过 JsonValue 输出整数编码，通过 JsonCreator 的 DELEGATING 模式按单个编码反序列化，不使用枚举序号。

[返回模块目录](../README.md)

- 审计用户 ID 类型独立从 create_user_id/modify_user_id 推断，不跟随实体主键；两列类型不一致时生成失败。
