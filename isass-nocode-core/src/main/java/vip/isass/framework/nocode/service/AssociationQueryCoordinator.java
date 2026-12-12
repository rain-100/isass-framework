// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.service;

import vip.isass.framework.common.criteria.CriteriaEntityTypes;
import vip.isass.framework.common.criteria.ICriteria;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.nocode.security.NocodePermissionEvaluator;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Plans explicit, request-scoped read associations through their normal query lifecycle.
 */
public final class AssociationQueryCoordinator {

    private final DynamicAssociationQuery dynamic;

    public AssociationQueryCoordinator(Collection<ILocalCrudService<?, ?, ?>> localServices) {
        this(localServices, () -> { throw new IllegalStateException("动态关联缺少目标 NoCode 权限校验器"); });
    }

    public AssociationQueryCoordinator(Collection<ILocalCrudService<?, ?, ?>> localServices,
                                       Supplier<NocodePermissionEvaluator> permissionEvaluator) {
        this(localServices, permissionEvaluator, ignored -> List.of());
    }

    public AssociationQueryCoordinator(Collection<ILocalCrudService<?, ?, ?>> localServices,
                                       Supplier<NocodePermissionEvaluator> permissionEvaluator,
                                       Function<Class<?>, List<EntityAssociation>> writeAssociations) {
        Map<Class<?>, ILocalCrudService<?, ?, ?>> indexed = new LinkedHashMap<>();
        for (ILocalCrudService<?, ?, ?> service : localServices) {
            Class<?> entityType = CrudServiceTypeResolver.resolveEntityClass(service.getClass());
            CriteriaEntityTypes.register(CrudServiceTypeResolver.resolveCriteriaClass(service.getClass()));
            if (indexed.putIfAbsent(entityType, service) != null) {
                throw new IllegalStateException("实体存在多个 ILocalCrudService: " + entityType.getName());
            }
        }
        dynamic = new DynamicAssociationQuery(Map.copyOf(indexed), permissionEvaluator, writeAssociations);
    }

    DynamicAssociationQuery.Plan prepareDynamic(ILocalCrudService<?, ?, ?> service, ICriteria<?, ?> criteria) {
        return dynamic.prepare(service, criteria);
    }
}
