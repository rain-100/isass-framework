// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.common.entity;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.io.Serializable;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import vip.isass.framework.common.criteria.CriteriaMetadata;
import vip.isass.framework.common.entity.EntityAssociation.Kind;

/** One map per entity. Entries record the value's representation, never its read/write origin. */
public final class RelatedData implements Serializable {

    private static final long serialVersionUID = 1L;
    private static final RelatedData EMPTY = new RelatedData(false);
    private static final String STAGING_PREFIX = "$join:";
    private static final Pattern ALIAS = Pattern.compile("[a-z][a-zA-Z0-9]*");
    private static final Set<String> RESERVED = Set.of("class", "constructor", "prototype", "associations",
            "relatedData", "relatedJsonProperties", "relatedResultSlots");
    private static final ClassValue<Set<String>> BEAN_PROPERTIES = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(Class<?> type) {
            try {
                Set<String> properties = new HashSet<>();
                for (var descriptor : Introspector.getBeanInfo(type).getPropertyDescriptors()) {
                    properties.add(descriptor.getName());
                    addWireNames(properties, descriptor.getReadMethod());
                    addWireNames(properties, descriptor.getWriteMethod());
                }
                for (Class<?> declaring = type; declaring != Object.class; declaring = declaring.getSuperclass()) {
                    for (var field : declaring.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                            addWireNames(properties, field);
                        }
                    }
                }
                return Set.copyOf(properties);
            } catch (IntrospectionException exception) {
                throw new IllegalArgumentException("无法分析实体属性: " + type.getName(), exception);
            }
        }
    };

    private sealed interface Slot extends Serializable {
        Object data();
    }

    private record Value(Class<? extends IEntity<?>> type, Kind kind, Object data) implements Slot { }
    private record Unbound(Object data) implements Slot { }
    private record Staged(Object data) implements Slot { }

    private static void addWireNames(Set<String> properties, AnnotatedElement member) {
        if (member == null) return;
        JsonProperty property = member.getAnnotation(JsonProperty.class);
        if (property != null && !property.value().isEmpty()) {
            properties.add(property.value());
        }
        JsonAlias aliases = member.getAnnotation(JsonAlias.class);
        if (aliases != null) {
            Collections.addAll(properties, aliases.value());
        }
    }

    private final boolean mutable;
    private Map<String, Slot> slots = Map.of();

    public RelatedData() {
        this(true);
    }

    private RelatedData(boolean mutable) {
        this.mutable = mutable;
    }

    /** Used only by entities without a per-instance association carrier. */
    public static RelatedData empty() {
        return EMPTY;
    }

    public static void requireValidAlias(String alias) {
        if (alias == null || !ALIAS.matcher(alias).matches() || RESERVED.contains(alias)) {
            throw new IllegalArgumentException("关联结果别名必须是非保留的小驼峰属性名: " + alias);
        }
    }

    public static void requireAvailableAlias(Class<?> sourceType, String alias) {
        requireValidAlias(alias);
        if (isBeanProperty(sourceType, alias)) {
            throw new IllegalArgumentException("关联结果别名与实体属性冲突: " + sourceType.getSimpleName() + "." + alias);
        }
    }

    public static boolean isBeanProperty(Class<?> sourceType, String alias) {
        return BEAN_PROPERTIES.get(sourceType).contains(alias) || CriteriaMetadata.field(sourceType, alias) != null;
    }

    void validateForOutput(Class<?> sourceType, String alias) {
        requireAvailableAlias(sourceType, alias);
    }

    public void put(String alias, Class<? extends IEntity<?>> targetType, Kind kind, Object value) {
        requireCarrier();
        requireValidAlias(alias);
        Objects.requireNonNull(targetType, "targetType");
        Objects.requireNonNull(kind, "kind");
        if (slots.get(alias) instanceof Value previous
                && (previous.type != null && previous.type != targetType || previous.kind != null && previous.kind != kind)) {
            throw new IllegalArgumentException("关联结果别名已绑定其他类型或数量: " + alias);
        }
        putSlot(alias, new Value(targetType, kind, snapshot(alias, targetType, kind, value)));
    }

    /** Store Java values without supplying a redundant class for an empty collection or null. */
    public void put(String alias, Object value) {
        requireCarrier();
        requireValidAlias(alias);
        if (value instanceof Collection<?> items) {
            Class<? extends IEntity<?>> type = null;
            boolean mixed = false;
            for (Object item : items) {
                if (!(item instanceof IEntity<?> entity)) throw new IllegalArgumentException("关联集合只能包含实体: " + alias);
                var itemType = entityType(entity);
                if (type == null) type = itemType;
                else if (type != itemType) mixed = true;
            }
            putSlot(alias, new Value(mixed ? null : type, Kind.MANY, List.copyOf(items)));
        } else if (value instanceof IEntity<?> entity) {
            putSlot(alias, new Value(entityType(entity), Kind.ONE, entity));
        } else if (value == null) {
            putSlot(alias, new Value(null, null, null));
        } else {
            throw new IllegalArgumentException("关联值必须是实体、实体集合或 null: " + alias);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Class<? extends IEntity<?>> entityType(IEntity<?> entity) {
        return (Class) entity.getClass();
    }

    /** Raw JSON is replaced in place once a lifecycle resolves its target type. */
    public void capture(String alias, Object json) {
        requireCarrier();
        if (alias == null || alias.startsWith(STAGING_PREFIX)) throw new IllegalArgumentException("无效关联属性");
        putSlot(alias, new Unbound(json));
    }

    public boolean isUnbound(String alias) {
        return alias != null && slots.get(alias) instanceof Unbound;
    }

    public Map<String, Object> unbound() {
        Map<String, Object> result = new LinkedHashMap<>();
        slots.forEach((alias, slot) -> {
            if (slot instanceof Unbound raw) result.put(alias, raw.data());
        });
        return Collections.unmodifiableMap(result);
    }

    private Slot putSlot(String key, Slot slot) {
        if (slots.isEmpty()) slots = new LinkedHashMap<>();
        return slots.put(key, slot);
    }

    public boolean has(String alias) {
        if (alias == null) return false;
        return slots.get(alias) instanceof Value || isUnbound(alias);
    }

    public Set<String> aliases() {
        if (slots.isEmpty()) return Set.of();
        Set<String> aliases = new LinkedHashSet<>();
        slots.forEach((key, value) -> { if (!(value instanceof Staged)) aliases.add(key); });
        return Collections.unmodifiableSet(aliases);
    }

    /** A driver-only view over the same backing Map; never exposes staged row slots as wire aliases. */
    public Map<String, Object> joinResultSlots() {
        requireCarrier();
        return new AbstractMap<>() {
            @Override public Object get(Object key) {
                if (!(key instanceof String name)) return null;
                Slot slot = slots.get(STAGING_PREFIX + name);
                return slot == null ? null : slot.data();
            }

            @Override public Object put(String key, Object value) {
                Slot old = putSlot(STAGING_PREFIX + Objects.requireNonNull(key), new Staged(value));
                return old == null ? null : old.data();
            }

            @Override public Object remove(Object key) {
                if (!(key instanceof String name) || slots.isEmpty()) return null;
                Slot old = slots.remove(STAGING_PREFIX + name);
                return old == null ? null : old.data();
            }

            @Override public Set<Entry<String, Object>> entrySet() {
                Map<String, Object> staged = new LinkedHashMap<>();
                slots.forEach((key, slot) -> {
                    if (slot instanceof Staged value) staged.put(key.substring(STAGING_PREFIX.length()), value.data());
                });
                return Collections.unmodifiableMap(staged).entrySet();
            }
        };
    }

    private void requireCarrier() {
        if (!mutable) {
            throw new IllegalStateException("实体未提供关联存储");
        }
    }

    public Object value(String alias) {
        Slot value = alias == null ? null : slots.get(alias);
        return value == null || value instanceof Staged ? null : value.data();
    }

    public <T extends IEntity<?>> T one(Class<T> targetType) {
        return one(uniqueAlias(targetType, Kind.ONE), targetType);
    }

    public <T extends IEntity<?>> T one(String alias, Class<T> targetType) {
        Value value = lookup(alias, targetType, Kind.ONE);
        return value == null ? null : targetType.cast(value.data);
    }

    public <T extends IEntity<?>> List<T> many(Class<T> targetType) {
        return many(uniqueAlias(targetType, Kind.MANY), targetType);
    }

    public <T extends IEntity<?>> List<T> many(String alias, Class<T> targetType) {
        Value value = lookup(alias, targetType, Kind.MANY);
        if (value == null || value.data == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<T> result = value.type != null ? (List<T>) value.data
                : ((List<?>) value.data).stream().map(targetType::cast).toList();
        return result;
    }

    private String uniqueAlias(Class<?> targetType, Kind kind) {
        Objects.requireNonNull(targetType, "targetType");
        String alias = null;
        for (var entry : slots.entrySet()) {
            if (!(entry.getValue() instanceof Value value) || !targetType.equals(value.type) || value.kind != kind) {
                continue;
            }
            if (alias != null) {
                throw new IllegalArgumentException("多个关联结果匹配 " + targetType.getSimpleName() + "，请指定别名");
            }
            alias = entry.getKey();
        }
        return alias;
    }

    private Value lookup(String alias, Class<?> targetType, Kind kind) {
        Objects.requireNonNull(targetType, "targetType");
        if (alias == null) {
            return null;
        }
        Slot slot = slots.get(alias);
        if (slot instanceof Unbound) throw new IllegalStateException("关联尚未解析: " + alias);
        if (!(slot instanceof Value value)) return null;
        if (value.type != null && value.type != targetType || value.kind != null && value.kind != kind) {
            throw new IllegalArgumentException("关联结果类型或数量不匹配: " + alias);
        }
        return value;
    }

    static Object snapshot(String alias, Class<? extends IEntity<?>> type, Kind kind, Object value) {
        return kind == Kind.ONE ? single(alias, type, value) : collection(alias, type, value);
    }

    private static Object single(String alias, Class<? extends IEntity<?>> type, Object value) {
        if (value != null && !type.isInstance(value)) {
            throw new IllegalArgumentException("单体关联结果类型不匹配: " + alias);
        }
        return value;
    }

    private static List<?> collection(String alias, Class<? extends IEntity<?>> type, Object value) {
        if (!(value instanceof Collection<?> collection)) {
            throw new IllegalArgumentException("多项关联结果必须是集合: " + alias);
        }
        List<IEntity<?>> result = new ArrayList<>(collection.size());
        for (Object element : collection) {
            if (!type.isInstance(element)) {
                throw new IllegalArgumentException("多项关联结果成员类型不匹配: " + alias);
            }
            result.add(type.cast(element));
        }
        return List.copyOf(result);
    }
}
