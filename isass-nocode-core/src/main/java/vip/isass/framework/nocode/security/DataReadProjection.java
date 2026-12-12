// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.nocode.security;

import vip.isass.framework.common.criteria.IRelatedQueryCriteria;
import vip.isass.framework.common.criteria.JoinResultPropertyResolver;
import vip.isass.framework.common.criteria.type.IReturnFieldCriteria;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.IParentIdEntity;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.security.data.DataReadPolicy;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 按查询路径保存调用方投影，隐藏仅供授权判断补查的属性，不提前修改关联键或条件值。
 */
public final class DataReadProjection {
    private final Set<String> internalProperties;
    private final Map<String, DataReadProjection> children;

    private DataReadProjection(Set<String> internalProperties, Map<String, DataReadProjection> children) {
        this.internalProperties = Set.copyOf(internalProperties);
        this.children = Map.copyOf(children);
    }

    public static DataReadProjection capture(Class<?> entityType, Object criteria, DataReadPolicy policy) {
        return capture(entityType, criteria, policy, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static DataReadProjection capture(Class<?> entityType, Object criteria, DataReadPolicy policy,
                                               Set<Object> active) {
        if (criteria != null && !active.add(criteria)) {
            throw new IllegalArgumentException("查询投影包含循环 Criteria");
        }
        try {
            Set<String> internal = new HashSet<>();
            if (policy != null && criteria instanceof IReturnFieldCriteria<?, ?> fields
                    && fields.getReturnFields() != null && !fields.getReturnFields().isEmpty()) {
                internal.addAll(policy.requiredProperties(entityType));
                internal.removeAll(fields.getReturnFields());
            }
            Map<String, DataReadProjection> children = new LinkedHashMap<>();
            if (criteria instanceof IRelatedQueryCriteria<?, ?> related) {
                for (var join : related.getJoinConditions()) {
                    if (JoinResultPropertyResolver.isFilterOnly(join)) continue;
                    var association = JoinResultPropertyResolver.resolveResult(entityType, join);
                    children.put(association.property(), capture(association.targetType(),
                            join.getTargetCriteria(), policy, active));
                }
                // loadRelated runs through a separate authorized target query, including its own projection.
            }
            return new DataReadProjection(internal, children);
        } finally {
            if (criteria != null) {
                active.remove(criteria);
            }
        }
    }

    public void hideInternalProperties(Object result) {
        hide(result, new IdentityHashMap<>());
    }

    /** Protect query carriers and structural trees without visiting a row twice. */
    public static void protectEntities(Object result, Consumer<IEntity<?>> protect) {
        protectEntities(result, protect, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static void protectEntities(Object result, Consumer<IEntity<?>> protect, Set<Object> visited) {
        if (result == null || !visited.add(result)) return;
        if (result instanceof Collection<?> values) {
            values.forEach(value -> protectEntities(value, protect, visited));
        } else if (result instanceof IEntity<?> entity) {
            var loaded = entity.relatedData();
            loaded.aliases().forEach(alias -> protectEntities(loaded.value(alias), protect, visited));
            if (entity instanceof IParentIdEntity<?, ?> node) {
                protectEntities(node.getParent(), protect, visited);
                protectEntities(node.getChildren(), protect, visited);
            }
            protect.accept(entity);
        }
    }

    private void hide(Object value, Map<DataReadProjection, Set<Object>> paths) {
        Set<Object> visited = paths.computeIfAbsent(this,
                ignored -> Collections.newSetFromMap(new IdentityHashMap<>()));
        if (value == null || !visited.add(value)) {
            return;
        }
        if (value instanceof Collection<?> values) {
            values.forEach(child -> hide(child, paths));
        } else if (value instanceof IEntity<?> entity) {
            internalProperties.forEach(property -> HiddenDataFields.mark(entity, property));
            children.forEach((property, projection) -> projection.hide(entity.relatedData().value(property), paths));
            if (entity instanceof IParentIdEntity<?, ?> node) {
                hide(node.getParent(), paths);
                hide(node.getChildren(), paths);
            }
        }
    }

}
