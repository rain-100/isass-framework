// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.nocode.query;

import tools.jackson.databind.JsonNode;
import vip.isass.framework.common.criteria.CriteriaEntityTypes;
import vip.isass.framework.common.criteria.ICriteria;
import vip.isass.framework.common.criteria.IRelatedQueryCriteria;
import vip.isass.framework.common.criteria.JoinResultPropertyResolver;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.support.JsonUtil;
import vip.isass.framework.nocode.entity.CursorPage;

import java.util.ArrayList;
import java.util.List;

/** Decodes only the aliases and Java types supplied by the original request. */
final class RelatedResponse {
    private RelatedResponse() { }

    static void restore(IRelatedQueryCriteria<?, ?> criteria, Object result, JsonNode wire) {
        if (!(result instanceof Page<?> || result instanceof CursorPage<?, ?> || result instanceof List<?>)) return;
        List<Projection> projections = projections(criteria);
        if (projections.isEmpty()) return;

        List<?> records = switch (result) {
            case Page<?> page -> page.getRecords();
            case CursorPage<?, ?> cursor -> cursor.records();
            case List<?> rows -> rows;
            default -> throw new IllegalArgumentException("动态关联响应必须返回实体记录");
        };
        JsonNode rows = result instanceof List<?> ? wire : wire.path("records");
        if (!rows.isArray() || rows.size() != records.size()) {
            throw new IllegalArgumentException("动态关联的响应记录不一致");
        }
        for (int index = 0; index < records.size(); index++) {
            if (!(records.get(index) instanceof IEntity<?> record) || !rows.get(index).isObject()) {
                throw new IllegalArgumentException("动态关联的响应记录类型错误");
            }
            for (Projection projection : projections) {
                projection.restore(record, rows.get(index));
            }
        }
    }

    private static List<Projection> projections(IRelatedQueryCriteria<?, ?> criteria) {
        if (criteria.getLoadRelated().isEmpty() && criteria.getJoinConditions().isEmpty()) return List.of();
        Class<?> sourceType = CriteriaEntityTypes.entityClass(criteria);
        List<Projection> result = new ArrayList<>();
        for (var relation : criteria.getLoadRelated()) {
            String alias = relation.getProperty();
            relation.requireExplicitKeys();
            if (relation.getCriteria() == null) {
                throw new IllegalArgumentException("Java 动态关联查询必须提供目标类型: " + alias);
            }
            result.add(new Projection(alias, CriteriaEntityTypes.entityClass(relation.getCriteria()),
                    relation.getKind(), relation.getCriteria()));
        }
        for (var join : criteria.getJoinConditions()) {
            if (JoinResultPropertyResolver.isFilterOnly(join)) continue;
            var resolved = JoinResultPropertyResolver.resolveResult(sourceType, join);
            result.add(new Projection(resolved.property(), resolved.targetType(), resolved.kind(),
                    join.getTargetCriteria()));
        }
        return result;
    }

    private record Projection(String alias, Class<?> type, Kind kind, ICriteria<?, ?> targetCriteria) {
        @SuppressWarnings("unchecked")
        void restore(IEntity<?> record, JsonNode row) {
            RelatedData.requireAvailableAlias(record.getClass(), alias);
            if (!IEntity.class.isAssignableFrom(type) || kind == null) {
                throw new IllegalArgumentException("动态关联目标类型或数量无效: " + alias);
            }
            JsonNode value = row.get(alias);
            // A missing field may be deliberately hidden by the server; never reconstruct it.
            if (value == null) return;
            Object restored;
            if (kind == Kind.MANY) {
                if (!value.isArray()) throw new IllegalArgumentException("多条关联响应必须为数组: " + alias);
                List<Object> matches = new ArrayList<>(value.size());
                for (JsonNode child : value) {
                    matches.add(decode(child));
                }
                restored = matches;
            } else {
                if (!value.isNull() && !value.isObject()) {
                    throw new IllegalArgumentException("单条关联响应必须为对象或 null: " + alias);
                }
                restored = value.isNull() ? null : decode(value);
            }
            record.relatedData().put(alias, (Class<? extends IEntity<?>>) type, kind, restored);
        }

        private Object decode(JsonNode child) {
            if (!child.isObject()) throw new IllegalArgumentException("关联响应必须为对象: " + alias);
            Object result = JsonUtil.convertValue(child, type);
            if (result instanceof IEntity<?> entity && targetCriteria instanceof IRelatedQueryCriteria<?, ?> nested) {
                for (Projection projection : projections(nested)) projection.restore(entity, child);
            }
            return result;
        }
    }
}
