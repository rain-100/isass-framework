// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.criteria;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.Getter;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.node.ObjectNode;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.property.PropertyGetter;
import vip.isass.framework.common.property.PropertyNameResolver;
import vip.isass.framework.common.support.JsonUtil;

import java.util.Objects;
import java.util.regex.Pattern;

/** 查询后的批量关联装配条件；显式资源仅由当前服务的已注册入口解析。 */
@Getter
@JsonDeserialize(using = RelatedCondition.Deserializer.class)
public class RelatedCondition {
    private static final Pattern RESOURCE = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]*/[a-zA-Z][a-zA-Z0-9_-]*");
    private static final Pattern KEY = Pattern.compile("[a-z][a-zA-Z0-9]{0,63}");

    private String property;
    private String localKey;
    private String targetKey;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String targetResource;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Kind kind;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean filterRootFlag;
    @Getter(AccessLevel.NONE)
    private ICriteria<?, ?> criteria;
    @Getter(AccessLevel.NONE)
    private ObjectNode deferredCriteria;

    public RelatedCondition setProperty(String value) { property = value; return this; }
    public RelatedCondition setLocalKey(String value) { localKey = value; return this; }
    public RelatedCondition setTargetKey(String value) { targetKey = value; return this; }
    public RelatedCondition setTargetResource(String value) {
        targetResource = requireTargetResource(value);
        return this;
    }

    static String requireTargetResource(String value) {
        if (value != null && !RESOURCE.matcher(value).matches()) {
            throw new IllegalArgumentException("关联目标资源应为当前服务的 context/resource: " + value);
        }
        return value;
    }
    public RelatedCondition setKind(Kind value) { kind = value; return this; }
    public RelatedCondition setFilterRootFlag(Boolean value) { filterRootFlag = value; return this; }

    public void requireExplicitKeys() {
        RelatedData.requireValidAlias(property);
        if (targetResource == null || kind == null || localKey == null || targetKey == null) {
            throw new IllegalArgumentException("loadRelated 必须明确提供 targetResource、localKey、targetKey 和 kind: " + property);
        }
        if (!KEY.matcher(localKey).matches() || !KEY.matcher(targetKey).matches()) {
            throw new IllegalArgumentException("loadRelated 关联键必须是 Java 属性: " + property);
        }
    }

    public static <S extends IEntity<S>, T extends IEntity<T>, K> RelatedCondition one(
            String alias, String resource, ICriteria<T, ?> criteria, PropertyGetter<S, K> source, PropertyGetter<T, K> target) {
        return projection(alias, resource, criteria, source, target, Kind.ONE);
    }

    public static <S extends IEntity<S>, T extends IEntity<T>, K> RelatedCondition one(
            String alias, String resource, Class<T> targetType, PropertyGetter<S, K> source, PropertyGetter<T, K> target) {
        return one(alias, resource, EmptyCriteria.of(targetType), source, target);
    }

    public static <S extends IEntity<S>, T extends IEntity<T>, K> RelatedCondition many(
            String alias, String resource, ICriteria<T, ?> criteria, PropertyGetter<S, K> source, PropertyGetter<T, K> target) {
        return projection(alias, resource, criteria, source, target, Kind.MANY);
    }

    public static <S extends IEntity<S>, T extends IEntity<T>, K> RelatedCondition many(
            String alias, String resource, Class<T> targetType, PropertyGetter<S, K> source, PropertyGetter<T, K> target) {
        return many(alias, resource, EmptyCriteria.of(targetType), source, target);
    }

    private static <S extends IEntity<S>, T extends IEntity<T>, K> RelatedCondition projection(
            String alias, String resource, ICriteria<T, ?> criteria, PropertyGetter<S, K> source, PropertyGetter<T, K> target,
            Kind kind) {
        RelatedData.requireValidAlias(alias);
        return new RelatedCondition().setProperty(alias).setTargetResource(Objects.requireNonNull(resource, "resource"))
                .setKind(kind).setCriteria(Objects.requireNonNull(criteria, "criteria"))
                .setLocalKey(PropertyNameResolver.resolve(source)).setTargetKey(PropertyNameResolver.resolve(target));
    }

    public RelatedCondition setCriteria(ICriteria<?, ?> value) {
        criteria = value;
        deferredCriteria = null;
        return this;
    }

    @JsonIgnore
    public ICriteria<?, ?> getCriteria() { return criteria; }

    @JsonProperty("criteria")
    public Object criteriaForWire() {
        return deferredCriteria == null ? criteria : deferredCriteria.deepCopy();
    }

    /** Call after resolving the actual target service/type. Request JSON cannot choose an arbitrary Java type. */
    public ICriteria<?, ?> getCriteriaFor(Class<?> targetType) {
        Objects.requireNonNull(targetType, "targetType");
        if (deferredCriteria != null) {
            String type = CriteriaEntityTypes.entityType(targetType);
            if (deferredCriteria.hasNonNull("entityType") && !type.equals(deferredCriteria.path("entityType").asString())) {
                throw new IllegalArgumentException("loadRelated 目标 Criteria 类型不一致: " + property);
            }
            Class<?> criteriaType = CriteriaEntityTypes.newCriteria(targetType).getClass();
            setCriteria((ICriteria<?, ?>) JsonUtil.convertValue(deferredCriteria, criteriaType));
        }
        if (criteria != null && CriteriaEntityTypes.entityClass(criteria) != targetType) {
            throw new IllegalArgumentException("loadRelated 目标 Criteria 类型不一致: " + property);
        }
        return criteria;
    }

    public static final class Deserializer extends ValueDeserializer<RelatedCondition> {
        @Override
        public RelatedCondition deserialize(JsonParser parser, DeserializationContext context) {
            JsonNode node = context.readTree(parser);
            if (!node.isObject()) {
                throw new IllegalArgumentException("loadRelated 项必须是 JSON 对象");
            }
            RelatedCondition result = new RelatedCondition();
            for (var entry : node.properties()) {
                JsonNode value = entry.getValue();
                switch (entry.getKey()) {
                    case "property" -> result.setProperty(text("property", value));
                    case "localKey" -> result.setLocalKey(text("localKey", value));
                    case "targetKey" -> result.setTargetKey(text("targetKey", value));
                    case "targetResource" -> result.setTargetResource(text("targetResource", value));
                    case "kind" -> {
                        String kind = text("kind", value);
                        result.setKind(kind == null ? null : Kind.valueOf(kind));
                    }
                    case "filterRootFlag" -> {
                        if (!value.isNull() && !value.isBoolean()) {
                            throw new IllegalArgumentException("loadRelated.filterRootFlag 必须是布尔值");
                        }
                        result.setFilterRootFlag(value.isNull() ? null : value.asBoolean());
                    }
                    case "criteria" -> { /* Bind after deciding whether resource-based resolution is required. */ }
                    default -> throw new IllegalArgumentException("未知 loadRelated 字段: " + entry.getKey());
                }
            }
            if (node.hasNonNull("criteria")) {
                if (!(node.get("criteria") instanceof ObjectNode object)) {
                    throw new IllegalArgumentException("loadRelated.criteria 必须是 JSON 对象");
                }
                result.deferredCriteria = object;
            }
            result.requireExplicitKeys();
            return result;
        }

        private String text(String property, JsonNode value) {
            if (value.isNull()) return null;
            if (!value.isString()) throw new IllegalArgumentException("loadRelated." + property + " 必须是字符串");
            return value.asString();
        }
    }
}
