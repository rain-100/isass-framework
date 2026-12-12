# isass-entrypoint-core

服务入口契约。定义 IEntrypoint、入口注解、参数来源及访问策略。

- 仅 @EntrypointOperation 标注的方法形成外部入口；有业务主体的自定义用例优先扩展对应实体服务。
- `PropertyPresenceBinder` 在统一的 `RelatedData` 中暂存 JSON，由业务生命周期认领并就地解析。远程写请求只转发明确提交的关联（含 null 和空数组）；不按值的来源判断，也不从 JSON 推断目标表。
- `FileStream` 单次消费，支持 `writeTo` / `openInputStream`；持有远端资源的返回值须消费或显式关闭，消费及取消会释放源资源，关闭后不能再次消费。

[返回模块目录](../README.md)
