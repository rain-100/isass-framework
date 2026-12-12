// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.database.mybatisplus.orm;

import vip.isass.framework.common.criteria.JoinResultPropertyResolver.Result;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IEntity;

import java.util.Collection;
import java.util.List;

/** Transfers the typed results staged by MyBatis into the entity's non-persistent relation carrier. */
record JoinResultPlan(int branch, Result result, List<JoinResultPlan> children) {
    private static final String STAGING_PROPERTY = "relatedResultSlots.";

    String mappingProperty() {
        return STAGING_PROPERTY + slot();
    }

    Class<?> mappingType() {
        return List.class;
    }

    String slot() {
        return "branch" + branch;
    }

    private Object materialize(IEntity<?> owner) {
        String alias = result.property();
        Object stagedValue = owner.getRelatedResultSlots().remove(slot());
        // A MyBatis local-cache hit can reuse the already materialized objects.
        if (stagedValue == null && owner.hasRelated(alias)) return owner.relatedData().value(alias);
        if (stagedValue != null && !(stagedValue instanceof List<?>)) {
            throw new IllegalStateException("动态 JOIN 结果没有按集合装配: " + alias);
        }
        List<?> matches = stagedValue instanceof List<?> rows ? rows : List.of();
        if (result.kind() == Kind.ONE && matches.size() > 1) {
            throw new IllegalStateException("单体 JOIN 返回多个不同目标: " + alias);
        }
        Object value = result.kind() == Kind.MANY ? matches : matches.isEmpty() ? null : matches.getFirst();
        owner.relatedData().put(alias, result.targetType(), result.kind(), value);
        return value;
    }

    void assemble(IEntity<?> owner) {
        if (owner == null) return;
        Object value = materialize(owner);
        if (value instanceof Collection<?> values) {
            for (Object child : values) assembleChildren(child);
        } else if (value != null) {
            assembleChildren(value);
        }
    }

    private void assembleChildren(Object value) {
        if (!(value instanceof IEntity<?> child) || !result.targetType().isInstance(child)) {
            throw new IllegalStateException("JOIN 结果目标类型不符: " + result.property());
        }
        for (JoinResultPlan nested : children) nested.assemble(child);
    }
}
