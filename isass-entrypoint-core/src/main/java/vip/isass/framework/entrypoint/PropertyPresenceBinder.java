// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.entrypoint;

import vip.isass.framework.common.criteria.CriteriaMetadata;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.support.JsonUtil;
import vip.isass.framework.common.support.presence.PropertyPresenceAware;

import java.beans.Introspector;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Applies protocol-decoder field presence to converted request objects. */
public final class PropertyPresenceBinder {

    private PropertyPresenceBinder() {
    }

    public static void bind(Object value, Object decodedTree) {
        if (value == null || decodedTree == null) return;
        if (value instanceof Collection<?> values && decodedTree instanceof List<?> nodes) {
            int index = 0;
            for (Object item : values) {
                if (index >= nodes.size()) break;
                bind(item, nodes.get(index++));
            }
            return;
        }
        if (value.getClass().isArray() && decodedTree instanceof List<?> nodes) {
            for (int index = 0; index < Math.min(Array.getLength(value), nodes.size()); index++) {
                bind(Array.get(value, index), nodes.get(index));
            }
            return;
        }
        if (value instanceof Map<?, ?> values && decodedTree instanceof Map<?, ?> nodes) {
            Map<String, Object> valuesBySerializedKey = indexBySerializedKey(values);
            nodes.forEach((key, node) -> bind(valuesBySerializedKey.get(String.valueOf(key)), node));
            return;
        }
        if (!(decodedTree instanceof Map<?, ?> nodes)) return;
        if (value instanceof PropertyPresenceAware aware) {
            nodes.keySet().stream().map(String::valueOf).forEach(aware::markPresentProperty);
        }
        for (var entry : nodes.entrySet()) {
            String property = String.valueOf(entry.getKey());
            Object child = value instanceof IEntity<?> entity
                    ? bindEntityProperty(entity, property, entry.getValue())
                    : readProperty(value, property);
            bind(child, entry.getValue());
        }
    }

    /** Removes fields known to be absent before a request crosses a transport boundary. */
    public static Object project(Object value, Object encodedTree) {
        if (value == null || encodedTree == null) return encodedTree;
        if (value instanceof Collection<?> values && encodedTree instanceof List<?> nodes) {
            List<Object> projected = new ArrayList<>(nodes.size());
            int index = 0;
            for (Object item : values) {
                if (index >= nodes.size()) break;
                projected.add(project(item, nodes.get(index++)));
            }
            return projected;
        }
        if (value.getClass().isArray() && encodedTree instanceof List<?> nodes) {
            List<Object> projected = new ArrayList<>(nodes.size());
            for (int index = 0; index < Math.min(Array.getLength(value), nodes.size()); index++) {
                projected.add(project(Array.get(value, index), nodes.get(index)));
            }
            return projected;
        }
        if (value instanceof Map<?, ?> values && encodedTree instanceof Map<?, ?> nodes) {
            Map<String, Object> valuesBySerializedKey = indexBySerializedKey(values);
            Map<Object, Object> projected = new LinkedHashMap<>();
            nodes.forEach((key, node) -> projected.put(
                    key, project(valuesBySerializedKey.get(String.valueOf(key)), node)));
            return projected;
        }
        if (!(encodedTree instanceof Map<?, ?> nodes)) return encodedTree;
        java.util.Set<String> presence = value instanceof PropertyPresenceAware aware
                && !aware.presentProperties().isEmpty() ? aware.presentProperties() : null;
        Map<Object, Object> projected = new LinkedHashMap<>();
        nodes.forEach((key, node) -> {
            String property = String.valueOf(key);
            if (value instanceof IEntity<?> entity && entity.relatedData().has(property)) return;
            if (presence != null && !presence.contains(property)) return;
            Object propertyValue = readProperty(value, property);
            projected.put(key, project(propertyValue, node));
        });
        if (value instanceof IEntity<?> entity) {
            for (String alias : entity.relatedData().aliases()) {
                if (!entity.isPropertyPresent(alias)) continue;
                Object submitted = entity.relatedData().value(alias);
                projected.put(alias, entity.relatedData().isUnbound(alias) ? submitted
                        : project(submitted, JsonUtil.convertValue(submitted, Object.class)));
            }
        }
        return projected;
    }

    private static Object bindEntityProperty(IEntity<?> entity, String property, Object node) {
        if (CriteriaMetadata.field(entity.getClass(), property) != null || descriptors(entity).containsKey(property)) {
            return readProperty(entity, property);
        }
        if (entity.relatedData() != RelatedData.empty()) entity.relatedData().capture(property, node);
        return null;
    }

    /** Resolve one captured field using a trusted server-side lifecycle or a typed business command. */
    public static void claimAssociation(IEntity<?> source, EntityAssociation rule) {
        var related = source.relatedData();
        String alias = rule.property();
        if (!related.isUnbound(alias)) return;
        if (!rule.nestedWrite()) throw new IllegalArgumentException("关联不支持嵌套写入: " + alias);
        Object wire = related.value(alias);
        if (wire == null) related.put(alias, null);
        else if (rule.kind() == EntityAssociation.Kind.ONE) related.put(alias, rule.targetType(), rule.kind(), decode(rule, wire));
        else if (wire instanceof List<?> list) {
            if (list.size() > 500) throw new IllegalArgumentException("关联一次最多提交 500 项: " + alias);
            related.put(alias, rule.targetType(), rule.kind(), list.stream().map(node -> decode(rule, node)).toList());
        } else {
            throw new IllegalArgumentException("多条关联写入必须为数组: " + alias);
        }
    }

    private static IEntity<?> decode(EntityAssociation rule, Object wire) {
        if (!(wire instanceof Map<?, ?>)) throw new IllegalArgumentException("关联写入必须为对象: " + rule.property());
        IEntity<?> target = JsonUtil.convertValue(wire, rule.targetType());
        bind(target, wire);
        return target;
    }

    /** JSON/gRPC object-tree keys are strings even when the declared Java Map key type is Long or another scalar. */
    private static Map<String, Object> indexBySerializedKey(Map<?, ?> values) {
        Map<String, Object> indexed = new LinkedHashMap<>();
        values.forEach((key, value) -> indexed.put(String.valueOf(key), value));
        return indexed;
    }

    private static Object readProperty(Object value, String property) {
        var descriptor = descriptors(value).get(property);
        if (descriptor != null) return read(value, descriptor);
        if (!value.getClass().isRecord()) return null;
        for (var component : value.getClass().getRecordComponents()) {
            if (!component.getName().equals(property)) continue;
            try {
                var accessor = component.getAccessor();
                if (!accessor.canAccess(value)) accessor.setAccessible(true);
                return accessor.invoke(value);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("无法读取 record 属性: " + property, exception);
            }
        }
        return null;
    }

    private static Map<String, java.beans.PropertyDescriptor> descriptors(Object value) {
        try {
            return java.util.Arrays.stream(Introspector.getBeanInfo(value.getClass()).getPropertyDescriptors())
                    .collect(java.util.stream.Collectors.toMap(
                            java.beans.PropertyDescriptor::getName, descriptor -> descriptor));
        } catch (java.beans.IntrospectionException exception) {
            throw new IllegalStateException("无法分析属性: " + value.getClass().getName(), exception);
        }
    }

    private static Object read(Object value, java.beans.PropertyDescriptor descriptor) {
        if (descriptor.getReadMethod() == null) return null;
        try {
            var reader = descriptor.getReadMethod();
            if (!reader.canAccess(value)) reader.setAccessible(true);
            return reader.invoke(value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("无法读取属性: " + descriptor.getName(), exception);
        }
    }
}
