// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.service;

import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.criteria.IRelatedQueryCriteria;
import vip.isass.framework.common.criteria.ICriteria;
import vip.isass.framework.common.criteria.IUpdateCriteria;
import vip.isass.framework.common.criteria.JoinType;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.criteria.type.IOrderByCriteria;
import vip.isass.framework.common.criteria.type.IPageCriteria;
import vip.isass.framework.common.criteria.type.IReturnFieldCriteria;
import vip.isass.framework.nocode.entity.CrudQueryReq;
import vip.isass.framework.nocode.entity.CrudQueryResult;
import vip.isass.framework.nocode.entity.CrudQueryType;
import vip.isass.framework.nocode.entity.CursorPage;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.IParentIdEntity;
import vip.isass.framework.nocode.lifecycle.CrudQueryLifecycleContext;
import vip.isass.framework.nocode.lifecycle.CrudQueryLifecycleListener;
import vip.isass.framework.nocode.util.TreeEntityUtil;
import vip.isass.framework.security.data.TrustedReadContext;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Executes every standard NoCode query facade through one normalized lifecycle boundary.
 * Uses the supplied Criteria directly so lifecycle and execution changes remain visible to the caller.
 */
public final class CrudQueryExecutor {

    private static final ThreadLocal<Set<Object>> ACTIVE_SERVICES = ThreadLocal.withInitial(
            () -> Collections.newSetFromMap(new IdentityHashMap<>()));

    private final AssociationQueryCoordinator associations;
    private final List<CrudQueryLifecycleListener> listeners;

    public CrudQueryExecutor() {
        this(null, List.of());
    }

    public CrudQueryExecutor(AssociationQueryCoordinator associations,
                             List<CrudQueryLifecycleListener> listeners) {
        this.associations = associations;
        this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
    }

    public <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> CrudQueryResult<E, PK> query(
            ILocalCrudService<E, C, PK> service,
            CrudQueryReq<C, PK> request) {
        return query(service, request, null);
    }

    private <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> CrudQueryResult<E, PK> query(
            ILocalCrudService<E, C, PK> service, CrudQueryReq<C, PK> request, String associationKey) {
        if (service == null) {
            throw new IllegalArgumentException("service 不能为空");
        }
        if (request == null) {
            throw new IllegalArgumentException("request 不能为空");
        }
        C criteria = request.criteria() == null ? service.newCriteria() : request.criteria();
        DynamicAssociationQuery.requireScopedJoins(criteria);
        if (request.queryType() == CrudQueryType.CURSOR_PAGE || request.queryType() == CrudQueryType.TREE) {
            CrudIdSupport.requireIdEntity(service, request.queryType().name());
        }
        CrudQueryReq<C, PK> normalized = new CrudQueryReq<>(
                request.queryType(), criteria, request.cursorId(), request.pageSize());

        if (associations == null && criteria instanceof IRelatedQueryCriteria<?, ?> related
                && !related.getLoadRelated().isEmpty()) {
            throw new IllegalStateException("loadRelated 缺少目标 NoCode 查询执行器");
        }
        DynamicAssociationQuery.Plan dynamic = associations == null ? DynamicAssociationQuery.Plan.EMPTY
                : associations.prepareDynamic(service, criteria);
        Set<Object> active = ACTIVE_SERVICES.get();
        if (!dynamic.empty() && (request.queryType() != CrudQueryType.PAGE && request.queryType() != CrudQueryType.CURSOR_PAGE
                || !active.isEmpty())) {
            if (active.isEmpty()) ACTIVE_SERVICES.remove();
            throw new IllegalArgumentException("动态关联仅支持顶层 page 或 cursorPage 查询");
        }
        DynamicAssociationQuery.Prefilter prefilter = null;
        if (!dynamic.empty()) {
            // A same-service target must finish its own full lifecycle before the source opens.
            ACTIVE_SERVICES.remove();
            prefilter = dynamic.prefilter(this::pageAssociationTarget);
            active = ACTIVE_SERVICES.get();
        }
        if (!active.add(service)) {
            if (associationKey != null) throw new IllegalStateException("动态关联目标不能复用已有生命周期");
            return execute(service, normalized);
        }
        DynamicAssociationQuery.Fields supplemental = DynamicAssociationQuery.Fields.EMPTY;
        CrudQueryResult<E, PK> result;
        try {
            CrudQueryLifecycleContext<E, C, PK> context = new CrudQueryLifecycleContext<>(service, normalized);
            List<CrudQueryLifecycleListener> supported = listeners.stream()
                    .filter(listener -> listener.supports(context)).toList();
            try {
                supported.forEach(listener -> listener.beforeQuery(context));
                if (associationKey != null) DynamicAssociationQuery.requireQueryable(context.entityClass(), associationKey);
                if (!dynamic.empty()) {
                    supplemental = dynamic.project(criteria, context.entityClass());
                    prefilter.restrictions().forEach(context::addReadRestriction);
                }
                try (var ignored = TrustedReadContext.open(criteria, context.readRestrictions())) {
                    context.setResult(execute(service, context.request()));
                    supported.forEach(listener -> listener.afterQuery(context));
                    result = context.result();
                }
            } catch (RuntimeException | Error error) {
                notifyFailure(supported, context, error);
                throw error;
            }
        } finally {
            supplemental.restore();
            active.remove(service);
            if (active.isEmpty()) ACTIVE_SERVICES.remove();
        }
        if (!dynamic.empty()) {
            // The master query has closed its lifecycle, including inherited row/field scopes.
            // Each target (even this same service) now starts an independent, normal query lifecycle.
            dynamic.populate(result.records(), prefilter, this::pageAssociationTarget);
            result.records().forEach(supplemental::hide);
        }
        return result;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Page<?> pageAssociationTarget(ILocalCrudService<?, ?, ?> service, ICriteria<?, ?> criteria, String key) {
        CrudQueryReq request = CrudQueryReq.page(criteria);
        return query((ILocalCrudService) service, request, key).page();
    }

    private <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> CrudQueryResult<E, PK> execute(
            ILocalCrudService<E, C, PK> service,
            CrudQueryReq<C, PK> request) {
        return switch (request.queryType()) {
            case PAGE -> CrudQueryResult.page(page(service, request.criteria()));
            case CURSOR_PAGE -> CrudQueryResult.cursorPage(
                    cursorPage(service, request.criteria(), request.cursorId(), request.pageSize()));
            case COUNT -> CrudQueryResult.count(
                    service.getRepository().countByCriteria(request.criteria()).longValue());
            case EXISTS -> CrudQueryResult.exists(
                    service.getRepository().isPresentByCriteria(request.criteria()));
            case TREE -> CrudQueryResult.tree(tree(service, request.criteria()));
        };
    }

    private <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> List<E> tree(
            ILocalCrudService<E, C, PK> service, C criteria) {
        if (!(service instanceof ILocalTreeQueryService<?, ?, ?>)) {
            throw new IllegalArgumentException("TREE 查询要求服务实现 ILocalTreeQueryService: "
                    + service.getClass().getName());
        }
        validateTreeAssociationPaths(criteria);
        criteria.orderByIfBlank("id", "asc");
        if (criteria instanceof IReturnFieldCriteria<?, ?> returnFields
                && !returnFields.getReturnFields().isEmpty()) {
            returnFields.addReturnField("id");
            returnFields.addReturnField("parentId");
        }
        List<E> records = service.getRepository().findByCriteria(criteria);
        return assembleTree(records);
    }

    private void validateTreeAssociationPaths(Object criteria) {
        if (!(criteria instanceof IRelatedQueryCriteria<?, ?> associations)) return;
        List<String> properties = new ArrayList<>();
        associations.getLoadRelated().forEach(condition -> properties.add(condition.getProperty()));
        associations.getJoinConditions().forEach(condition -> properties.add(condition.getResultProperty()));
        for (String property : properties) {
            if ("parent".equals(property) || "children".equals(property)) {
                throw new IllegalArgumentException("tree 查询由框架装配 parent/children，不能重复请求关联: " + property);
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private <PK extends Serializable, E extends IEntity<E>> List<E> assembleTree(List<E> records) {
        if (records == null || records.isEmpty()) return List.of();
        if (records.stream().anyMatch(record -> !(record instanceof IParentIdEntity))) {
            throw new IllegalStateException("TREE 查询实体必须实现 IParentIdEntity");
        }
        return TreeEntityUtil.toEntityTree(
                records,
                entity -> CrudIdSupport.requireIdEntity(entity, "TREE").getId(),
                entity -> ((IParentIdEntity) entity).getParentId(),
                (entity, parent) -> ((IParentIdEntity) entity).setParent((IParentIdEntity) parent),
                entity -> (List<E>) ((IParentIdEntity) entity).getChildren(),
                (entity, children) -> ((IParentIdEntity) entity).setChildren(children));
    }

    private <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> Page<E> page(
            ILocalCrudService<E, C, PK> service, C criteria) {
        return service.getRepository().findPageByCriteria(criteria);
    }

    private <PK extends Serializable, E extends IEntity<E>,
            C extends ICriteria<E, C> & IUpdateCriteria<C>
                    & IPageCriteria<E, C> & IOrderByCriteria<E, C>> CursorPage<E, PK> cursorPage(
            ILocalCrudService<E, C, PK> service, C criteria, PK cursorId, Long pageSize) {
        C query = criteria;
        if (mayProduceEmptyRoot(query)) {
            throw new IllegalArgumentException("RIGHT/FULL JOIN 可能产生空根行，不能使用主表 ID 游标");
        }
        if (query instanceof IReturnFieldCriteria<?, ?> selected && !selected.getReturnFields().isEmpty()) {
            selected.addReturnField("id");
        }
        String orderBy = query.getOrderBy();
        String normalized = orderBy == null || orderBy.isBlank()
                ? "id asc"
                : orderBy.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (!normalized.equals("id asc") && !normalized.equals("id desc")) {
            throw new IllegalArgumentException("游标分页只允许 orderBy=id asc 或 id desc");
        }
        long size = pageSize == null ? 20L : pageSize;
        if (size < 1 || size > 1000) {
            throw new IllegalArgumentException("cursorPage.pageSize 必须在 1 到 1000 之间");
        }
        if (cursorId != null) {
            CrudIdSupport.requireIdValue(cursorId, "cursorPage");
            if (normalized.endsWith("desc")) {
                CrudIdSupport.where(query).lessThan("id", cursorId);
            } else {
                CrudIdSupport.where(query).greaterThan("id", cursorId);
            }
        }
        query.setOrderBy(normalized).setPageNum(1L).setPageSize(size + 1L).setSearchCountFlag(false);
        List<E> fetched = page(service, query).getRecords();
        boolean hasMore = fetched.size() > size;
        List<E> records = hasMore ? new ArrayList<>(fetched.subList(0, (int) size)) : List.copyOf(fetched);
        @SuppressWarnings("unchecked")
        PK nextCursorId = records.isEmpty() ? cursorId
                : (PK) CrudIdSupport.requireId(records.getLast(), "cursorPage");
        return new CursorPage<>(records, nextCursorId, hasMore);
    }

    private static boolean mayProduceEmptyRoot(ICriteria<?, ?> criteria) {
        if (criteria instanceof IRelatedQueryCriteria<?, ?> related && related.getJoinConditions().stream()
                .anyMatch(join -> join.getJoinType() == JoinType.RIGHT || join.getJoinType() == JoinType.FULL)) {
            return true;
        }
        return criteria instanceof FullTypeCriteria<?, ?> full && full.getFromCriteria() != null
                && mayProduceEmptyRoot(full.getFromCriteria());
    }

    private void notifyFailure(List<CrudQueryLifecycleListener> supported,
                               CrudQueryLifecycleContext<?, ?, ?> context,
                               Throwable error) {
        for (CrudQueryLifecycleListener listener : supported) {
            try {
                listener.onFailure(context, error);
            } catch (RuntimeException | Error callbackError) {
                error.addSuppressed(callbackError);
            }
        }
    }
}
