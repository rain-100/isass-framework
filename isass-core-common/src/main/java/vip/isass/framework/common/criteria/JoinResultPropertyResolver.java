// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.criteria;

import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;

/**
 * 在执行投影准备阶段解析 JOIN 的实体关联属性，不依赖数据库或 ORM。
 */
public final class JoinResultPropertyResolver {
    private JoinResultPropertyResolver() {
    }

    /** Runtime projection metadata; a JOIN may have a complex ON tree. */
    public record Result(String property, Class<? extends IEntity<?>> targetType, Kind kind) { }

    public static boolean isFilterOnly(JoinCondition condition) {
        return Boolean.TRUE.equals(condition.getFilterOnlyFlag())
                || condition.getResultProperty() == null && condition.getResultKind() == null;
    }

    @SuppressWarnings("unchecked")
    public static Result resolveResult(Class<?> sourceType, JoinCondition condition) {
        if (isFilterOnly(condition)) {
            throw new IllegalArgumentException("仅用于筛选的 JOIN 不装配关联结果");
        }
        if (condition.getTargetCriteria() == null) {
            throw new IllegalArgumentException("JOIN 缺少 targetCriteria");
        }
        if (condition.getResultKind() == null) {
            throw new IllegalArgumentException("JOIN 投影必须明确提供 resultProperty 和 resultKind");
        }
        RelatedData.requireAvailableAlias(sourceType, condition.getResultProperty());
        Class<?> target = CriteriaEntityTypes.entityClass(condition.getTargetCriteria());
        return new Result(condition.getResultProperty(), (Class<? extends IEntity<?>>) target,
                condition.getResultKind());
    }
}
