# isass-core-common

公共契约与工具。提供实体特征、Criteria、分页、异常及 JSON 支持；主体、JWT 和授权 SPI 位于 isass-security-core，本模块不反向依赖安全模块。

- JSON 统一使用 JsonUtil；serialization 包的 HiddenDataFields 和 Jackson 2/3 适配器负责省略隐藏字段，查询内部补键不得暴露到响应。
- Jackson 2/3 统一禁止浮点数截断为整数；整数类型仍支持整数字符串，避免主键等值发生有损转换。
- 不维护全局关联目录。`EntityAssociation` 只表示业务生命周期使用的可信写入规则；`.writable()` 不授予数据权限。树 `parent`/`children` 仍遵循 `IParentIdEntity` 契约。
- 实体只持有一个非持久化 `RelatedData`，按别名存放关联对象，不记录来源。动态查询的已解析别名展平为 JSON；收到同形状写请求时，待认领 JSON 在同一位置解析为类型化值。是否参与写入由实际提交字段决定；Java 用 `submitRelated` 标记。`relatedOne`/`relatedMany` 可按目标类型或别名取值；省略、显式 null、空数组保持不同。
- `loadRelated` 必须显式指定 `property`、`targetResource`（同服务的 `context/resource`）、`localKey`、`targetKey`、`kind`（`ONE`/`MANY`）；Java 可用 `RelatedCondition.one/many` 的方法引用。内部 SQL JOIN 仅在明确提供 `resultProperty` 与 `resultKind` 时装配结果。
- NullValueMode 默认 IGNORE_NULL；WRITE_PRESENT_NULL 仅更新 presentProperties 明确提交的业务属性，显式 null 可清空，省略不变；WRITE_NULL 仍为全部可写业务字段置空语义。生成 setter 与 JSON 绑定维护属性存在性，本地自定义实体须显式标记。

[返回模块目录](../README.md)

- 树实体根节点的 parentId 统一为 NULL；markAsTopEntity() 清空 parentId，0 和字符串 "0" 均可作为普通节点 ID。
