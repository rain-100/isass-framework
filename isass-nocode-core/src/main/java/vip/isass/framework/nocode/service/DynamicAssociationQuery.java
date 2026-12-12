// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.util.ClassUtils;
import vip.isass.framework.common.criteria.CriteriaEntityTypes;
import vip.isass.framework.common.criteria.CriteriaMetadata;
import vip.isass.framework.common.criteria.EmptyCriteria;
import vip.isass.framework.common.criteria.ICriteria;
import vip.isass.framework.common.criteria.IRelatedQueryCriteria;
import vip.isass.framework.common.criteria.JoinCondition;
import vip.isass.framework.common.criteria.RelatedCondition;
import vip.isass.framework.common.criteria.WhereCondition;
import vip.isass.framework.common.criteria.impl.type.Condition;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.criteria.type.IOrderByCriteria;
import vip.isass.framework.common.criteria.type.IPageCriteria;
import vip.isass.framework.common.criteria.type.IReturnFieldCriteria;
import vip.isass.framework.common.criteria.type.IWhereConditionCriteria;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.ITenantEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.exception.UnifiedException;
import vip.isass.framework.common.exception.code.StatusMessageEnum;
import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.entrypoint.annotation.EntrypointInfo;
import vip.isass.framework.nocode.security.NocodeAuthorizationContext;
import vip.isass.framework.nocode.security.NocodePermissionEvaluator;
import vip.isass.framework.security.data.DataReadContext;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** A request-scoped, read-only equality association. Never registered as entity metadata. */
final class DynamicAssociationQuery {
    private static final int MAX_RELATIONS = 8;
    private static final int ROOT_KEY_BATCH = 200;
    private static final int TARGET_PAGE_SIZE = 200;
    private static final int MAX_ROOTS = 1000;
    private static final int MAX_TARGETS = 5000;
    private static final int MAX_PER_ROOT = 200;
    private static final int MAX_FILTER_KEYS = 800;
    private static final Pattern PROPERTY = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");
    private static final Pattern RESOURCE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*/[A-Za-z][A-Za-z0-9_-]*");
    private static final Set<Class<?>> KEY_TYPES = Set.of(String.class, Long.class, Integer.class,
            Short.class, Byte.class, BigInteger.class, UUID.class);

    private final Map<Class<?>, List<Resource>> resourcesByType;
    private final Supplier<NocodePermissionEvaluator> evaluator;
    private final Function<Class<?>, List<EntityAssociation>> writeAssociations;

    DynamicAssociationQuery(Map<Class<?>, ILocalCrudService<?, ?, ?>> services,
                            Supplier<NocodePermissionEvaluator> evaluator,
                            Function<Class<?>, List<EntityAssociation>> writeAssociations) {
        Map<Class<?>, List<Resource>> indexed = new LinkedHashMap<>();
        services.forEach((entityType, service) -> {
            List<Resource> resources = Arrays.stream(ClassUtils.getAllInterfacesForClass(service.getClass()))
                    .filter(ICrudService.class::isAssignableFrom)
                    .map(contract -> contract.getDeclaredAnnotation(EntrypointInfo.class))
                    .filter(Objects::nonNull)
                    .map(info -> new Resource(info, entityType, service))
                    .distinct().toList();
            if (!resources.isEmpty()) indexed.put(entityType, resources);
        });
        this.resourcesByType = Map.copyOf(indexed);
        this.evaluator = evaluator;
        this.writeAssociations = Objects.requireNonNull(writeAssociations);
    }

    /** Raw SQL joins may only be issued by a caller that has provided their row/projection boundary. */
    static void requireScopedJoins(ICriteria<?, ?> criteria) {
        var visited = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<Object>();
        pending.add(criteria);
        while (!pending.isEmpty()) {
            Object node = pending.removeFirst();
            if (!visited.add(node)) continue;
            if (node instanceof JoinCondition) {
                throw new IllegalArgumentException("公共 NoCode 不支持未经目标查询生命周期约束的 JOIN，请使用 loadRelated");
            } else if (node instanceof WhereCondition where) {
                if (where.getTargetCriteria() != null) pending.add(where.getTargetCriteria());
                if (where.getChildren() != null) where.getChildren().stream().filter(Objects::nonNull).forEach(pending::add);
            } else if (node instanceof ICriteria<?, ?> query) {
                if (query instanceof IWhereConditionCriteria<?, ?> where) {
                    where.getWhereConditions().stream().filter(Objects::nonNull).forEach(pending::add);
                }
                if (query instanceof IRelatedQueryCriteria<?, ?> related) {
                    related.getJoinConditions().stream().filter(Objects::nonNull).forEach(pending::add);
                    related.getLoadRelated().stream().filter(Objects::nonNull).map(RelatedCondition::getCriteria)
                            .filter(Objects::nonNull).forEach(pending::add);
                }
                if (query instanceof FullTypeCriteria<?, ?> full && full.getFromCriteria() != null) pending.add(full.getFromCriteria());
            }
        }
    }

    Plan prepare(ILocalCrudService<?, ?, ?> source, ICriteria<?, ?> rootCriteria) {
        if (!(rootCriteria instanceof IRelatedQueryCriteria<?, ?> related)) return Plan.EMPTY;
        List<RelatedCondition> requests = related.getLoadRelated();
        if (requests.isEmpty()) return Plan.EMPTY;
        if (requests.size() > MAX_RELATIONS) throw new IllegalArgumentException("动态关联最多支持 8 项");
        for (RelatedCondition request : requests) {
            if (request == null) throw new IllegalArgumentException("loadRelated 项不能为空");
            request.requireExplicitKeys();
        }
        Class<?> sourceType = CrudServiceTypeResolver.resolveEntityClass(source.getClass());
        List<Resource> roots = resourcesByType.getOrDefault(sourceType, List.of());
        if (roots.size() != 1) throw new IllegalArgumentException("动态关联要求唯一的本地 NoCode 主资源");
        String serviceName = roots.getFirst().info().serviceName();
        Set<String> aliases = new LinkedHashSet<>();
        related.getLoadRelated().forEach(condition -> {
            if (!aliases.add(condition.getProperty())) {
                throw new IllegalArgumentException("重复 loadRelated 属性: " + condition.getProperty());
            }
        });
        List<Relation> relations = new ArrayList<>();
        List<EntityAssociation> writable = writeAssociations.apply(sourceType);
        for (RelatedCondition request : requests) {
            RelatedData.requireAvailableAlias(sourceType, request.getProperty());
            Resource target = resolve(serviceName, request.getTargetResource());
            writable.stream().filter(value -> value.property().equals(request.getProperty())).findFirst()
                    .ifPresent(write -> requireCompatibleShape(request, target, write));
            Field localKey = requireKey(sourceType, request.getLocalKey());
            Field targetKey = requireKey(target.entityType(), request.getTargetKey());
            if (ClassUtils.resolvePrimitiveIfNecessary(localKey.getType())
                    != ClassUtils.resolvePrimitiveIfNecessary(targetKey.getType())) {
                throw new IllegalArgumentException("动态关联两侧键类型必须一致");
            }
            CrudIdSupport.requireIdEntityType(target.entityType(), "动态关联目标去重与分页");
            ICriteria<?, ?> criteria = request.getCriteriaFor(target.entityType());
            if (criteria == null || criteria instanceof EmptyCriteria<?>) criteria = target.service().newCriteria();
            if (criteria == rootCriteria) throw new IllegalArgumentException("动态关联不能共用主查询 Criteria");
            validateTarget(criteria);
            EntrypointInfo targetInfo = target.info();
            // Authorize independently of root rows; an empty root page is never an authorization shortcut.
            evaluator.get().check(new NocodeAuthorizationContext(targetInfo.serviceName(), targetInfo.contextName(),
                    targetInfo.resourceName(), "page", List.of(criteria)));
            boolean sameTenant = ITenantEntity.class.isAssignableFrom(sourceType)
                    && ITenantEntity.class.isAssignableFrom(target.entityType());
            relations.add(new Relation(request.getProperty(), request.getKind(), localKey, targetKey, target, criteria,
                    sameTenant, Boolean.TRUE.equals(request.getFilterRootFlag())));
        }
        return new Plan(relations);
    }

    private static void requireCompatibleShape(RelatedCondition read, Resource target, EntityAssociation write) {
        if (target.entityType() != write.targetType() || read.getKind() != write.kind()
                || !read.getLocalKey().equals(write.localField()) || !read.getTargetKey().equals(write.targetField())) {
            throw new IllegalArgumentException("读取结构与同名可写关联不一致，请更换结果别名: " + read.getProperty());
        }
    }

    private Resource resolve(String serviceName, String address) {
        if (address == null || address.length() > 128 || !RESOURCE.matcher(address).matches()) {
            throw new IllegalArgumentException("动态关联 targetResource 使用 context/resource");
        }
        List<Resource> matches = resourcesByType.values().stream().flatMap(Collection::stream)
                .filter(target -> serviceName.equals(target.info().serviceName()))
                .filter(target -> address.equals(target.info().contextName() + "/" + target.info().resourceName()))
                .toList();
        if (matches.size() != 1) throw new IllegalArgumentException("动态关联目标不是唯一的本地 NoCode 资源");
        return matches.getFirst();
    }

    private static Field requireKey(Class<?> type, String property) {
        if (property == null || !PROPERTY.matcher(property).matches()) {
            throw new IllegalArgumentException("动态关联键必须是 Java 标量属性");
        }
        Field field = CriteriaMetadata.field(type, property);
        if (field == null || Modifier.isTransient(field.getModifiers()) || ignored(field)
                || !KEY_TYPES.contains(ClassUtils.resolvePrimitiveIfNecessary(field.getType()))) {
            throw new IllegalArgumentException("动态关联键必须是可读的实体标量属性: " + property);
        }
        return field;
    }

    private static boolean ignored(Field field) {
        JsonIgnore ignore = field.getAnnotation(JsonIgnore.class);
        JsonProperty property = field.getAnnotation(JsonProperty.class);
        return ignore != null && ignore.value()
                || property != null && property.access() == JsonProperty.Access.WRITE_ONLY
                || "password".equals(field.getName());
    }

    private static void validateTarget(ICriteria<?, ?> criteria) {
        if (!(criteria instanceof IPageCriteria<?, ?> page)
                || !Objects.equals(page.getPageNum(), IPageCriteria.DEFAULT_PAGE_NUM)
                || !Objects.equals(page.getPageSize(), IPageCriteria.DEFAULT_PAGE_SIZE)
                || !Objects.equals(page.getSearchCountFlag(), IPageCriteria.DEFAULT_SEARCH_COUNT_FLAG)) {
            throw new IllegalArgumentException("动态关联目标不支持单独分页");
        }
        if (criteria instanceof IRelatedQueryCriteria<?, ?> related
                && (!related.getJoinConditions().isEmpty() || !related.getLoadRelated().isEmpty())
                || criteria instanceof FullTypeCriteria<?, ?> full && full.getFromCriteria() != null) {
            throw new IllegalArgumentException("动态关联目标只允许普通筛选、排序及字段投影");
        }
        if (!(criteria instanceof IWhereConditionCriteria<?, ?> where)) throw new IllegalArgumentException("动态关联目标不支持筛选");
        int[] remaining = {128};
        for (WhereCondition condition : where.getWhereConditions()) validateFilter(condition, remaining, 0);
    }

    private static void validateFilter(WhereCondition condition, int[] remaining, int depth) {
        if (condition == null || depth > 12 || --remaining[0] < 0 || condition.getTargetCriteria() != null
                || condition.getTargetProperty() != null) {
            throw new IllegalArgumentException("动态关联目标仅支持有限深度的标量筛选");
        }
        if (condition.getChildren() != null) {
            for (WhereCondition child : condition.getChildren()) validateFilter(child, remaining, depth + 1);
        }
    }

    record Plan(List<Relation> relations) {
        static final Plan EMPTY = new Plan(List.of());

        boolean empty() { return relations.isEmpty(); }

        Fields project(ICriteria<?, ?> criteria, Class<?> type) {
            Set<String> needed = new LinkedHashSet<>();
            for (Relation relation : relations) {
                String field = relation.localKey().getName();
                requireQueryable(type, field);
                needed.add(field);
                if (relation.sameTenant()) needed.add("tenantId");
            }
            return Fields.add(criteria, needed);
        }

        Prefilter prefilter(TargetPage targetPage) {
            Map<String, Map<Key, List<IEntity<?>>>> matches = new LinkedHashMap<>();
            List<WhereCondition> restrictions = new ArrayList<>();
            for (Relation relation : relations) {
                if (!relation.filterRoot()) continue;
                Map<Key, List<IEntity<?>>> visible = relation.load(null, targetPage);
                restrictions.add(relation.rootRestriction(visible.keySet()));
                matches.put(relation.alias(), visible);
            }
            return new Prefilter(matches, restrictions);
        }

        void populate(List<? extends IEntity<?>> roots, Prefilter prefilter, TargetPage targetPage) {
            if (roots.isEmpty()) return;
            if (roots.size() > MAX_ROOTS) throw new IllegalArgumentException("动态关联每页最多支持 1000 条主记录");
            for (Relation relation : relations) relation.populate(roots, prefilter.matches().get(relation.alias()), targetPage);
        }
    }

    record Prefilter(Map<String, Map<Key, List<IEntity<?>>>> matches, List<WhereCondition> restrictions) { }

    @FunctionalInterface
    interface TargetPage {
        Page<?> read(ILocalCrudService<?, ?, ?> service, ICriteria<?, ?> criteria, String targetKey);
    }

    static void requireQueryable(Class<?> type, String field) {
        if (DataReadContext.current() != null) DataReadContext.current().requireQueryable(type, field);
    }

    private static Object read(Field field, IEntity<?> entity) {
        if (HiddenDataFields.contains(entity, field.getName())) {
            throw new UnifiedException(StatusMessageEnum.ACCESS_DENIED_403, "动态关联键不可读");
        }
        try {
            return field.get(entity);
        } catch (IllegalAccessException error) {
            throw new IllegalStateException("无法读取动态关联键", error);
        }
    }

    record Fields(Collection<String> fields, Set<String> added) {
        static final Fields EMPTY = new Fields(List.of(), Set.of());

        static Fields add(ICriteria<?, ?> criteria, Set<String> needed) {
            if (!(criteria instanceof IReturnFieldCriteria<?, ?> projection) || projection.getReturnFields().isEmpty()) {
                return EMPTY;
            }
            Collection<String> fields = projection.getReturnFields();
            if (fields.stream().anyMatch(field -> !PROPERTY.matcher(field).matches())) {
                throw new IllegalArgumentException("动态关联查询仅支持 Java 属性投影");
            }
            Set<String> added = new LinkedHashSet<>(needed);
            added.removeAll(fields);
            projection.addReturnFields(added);
            return new Fields(fields, added);
        }

        void hide(IEntity<?> entity) { added.forEach(field -> HiddenDataFields.mark(entity, field)); }

        void restore() { if (!added.isEmpty()) fields.removeAll(added); }
    }

    private record Resource(EntrypointInfo info, Class<?> entityType, ILocalCrudService<?, ?, ?> service) { }

    private record Key(Object value, Object tenantId) { }

    private record Relation(String alias, EntityAssociation.Kind kind, Field localKey, Field targetKey,
                            Resource target, ICriteria<?, ?> criteria, boolean sameTenant, boolean filterRoot) {

        @SuppressWarnings("unchecked")
        void populate(List<? extends IEntity<?>> roots, Map<Key, List<IEntity<?>>> prefetched, TargetPage targetPage) {
            Set<Key> expected = new LinkedHashSet<>();
            Map<IEntity<?>, Key> rootKeys = new IdentityHashMap<>();
            for (IEntity<?> root : roots) {
                Key key = key(root, localKey);
                rootKeys.put(root, key);
                if (key != null) expected.add(key);
            }
            Map<Key, List<IEntity<?>>> matches = prefetched != null ? prefetched
                    : expected.isEmpty() ? Map.of() : load(expected, targetPage);
            Class<? extends IEntity<?>> type = (Class<? extends IEntity<?>>) target.entityType();
            for (IEntity<?> root : roots) {
                Key rootKey = rootKeys.get(root);
                List<IEntity<?>> values = rootKey == null ? List.of() : matches.getOrDefault(rootKey, List.of());
                if (kind == EntityAssociation.Kind.ONE && values.size() > 1) {
                    throw new IllegalArgumentException("动态单体关联命中多个目标: " + alias);
                }
                root.relatedData().put(alias, type, kind, kind == EntityAssociation.Kind.MANY
                        ? List.copyOf(values) : values.isEmpty() ? null : values.getFirst());
            }
        }

        private WhereCondition rootRestriction(Set<Key> keys) {
            String property = localKey.getName();
            if (keys.isEmpty()) {
                return WhereCondition.and(new WhereCondition(property, Condition.NullCheck.IS_NULL, null),
                        new WhereCondition(property, Condition.NullCheck.IS_NOT_NULL, null));
            }
            if (keys.size() > MAX_FILTER_KEYS) {
                throw new IllegalArgumentException("动态关联筛选主记录最多支持 800 个目标匹配键，请缩小目标筛选范围");
            }
            Map<Object, List<Object>> byTenant = new LinkedHashMap<>();
            keys.forEach(key -> byTenant.computeIfAbsent(key.tenantId(), ignored -> new ArrayList<>()).add(key.value()));
            List<WhereCondition> alternatives = new ArrayList<>();
            byTenant.forEach((tenantId, values) -> {
                for (int offset = 0; offset < values.size(); offset += ROOT_KEY_BATCH) {
                    WhereCondition matching = new WhereCondition(property, Condition.Membership.IN,
                            List.copyOf(values.subList(offset, Math.min(offset + ROOT_KEY_BATCH, values.size()))));
                    alternatives.add(sameTenant ? WhereCondition.and(WhereCondition.eq("tenantId", tenantId), matching) : matching);
                }
            });
            return alternatives.size() == 1 ? alternatives.getFirst()
                    : WhereCondition.or(alternatives.toArray(WhereCondition[]::new));
        }

        private Key key(IEntity<?> entity, Field field) {
            Object value = read(field, entity);
            Object tenant = sameTenant ? ((ITenantEntity<?, ?>) entity).getTenantId() : null;
            // With two tenant resources a missing tenant value cannot prove that rows are related.
            return value == null || sameTenant && tenant == null ? null : new Key(value, tenant);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private Map<Key, List<IEntity<?>>> load(Set<Key> expected, TargetPage targetPage) {
            Set<String> needed = new LinkedHashSet<>(List.of("id", targetKey.getName()));
            if (sameTenant) needed.add("tenantId");
            Fields supplemental = Fields.add(criteria, needed);
            IWhereConditionCriteria where = (IWhereConditionCriteria) criteria;
            IPageCriteria page = (IPageCriteria) criteria;
            IOrderByCriteria order = (IOrderByCriteria) criteria;
            List<WhereCondition> original = where.getWhereConditions();
            String originalOrder = order.getOrderBy();
            Long originalPage = page.getPageNum();
            Long originalSize = page.getPageSize();
            Boolean originalCount = page.getSearchCountFlag();
            Map<Key, List<IEntity<?>>> grouped = new LinkedHashMap<>();
            Set<Object> found = new LinkedHashSet<>();
            List<Object> keys = expected == null ? List.of() : expected.stream().map(Key::value).distinct().toList();
            int inspected = 0;
            try {
                // The backend still validates every requested where field and order expression.
                if (originalOrder == null || originalOrder.isBlank()) {
                    order.orderBy("id", "asc");
                } else if (Arrays.stream(originalOrder.split(","))
                        .noneMatch(part -> part.strip().split("\\s+", 2)[0].equals("id"))) {
                    // Stable tie-breaking keeps equal user sort values from drifting between child pages.
                    order.setOrderBy(originalOrder + ",id asc");
                }
                for (int offset = 0; offset < Math.max(keys.size(), 1); offset += ROOT_KEY_BATCH) {
                    List<WhereCondition> conditions = new ArrayList<>();
                    if (!original.isEmpty()) conditions.add(new WhereCondition().setChildren(original));
                    if (expected != null) {
                        conditions.add(new WhereCondition(targetKey.getName(), Condition.Membership.IN,
                                keys.subList(offset, Math.min(offset + ROOT_KEY_BATCH, keys.size()))));
                    }
                    page.setPageSize((long) TARGET_PAGE_SIZE);
                    page.setSearchCountFlag(false);
                    for (long number = 1; ; number++) {
                        where.setWhereConditions(new ArrayList<>(conditions));
                        page.setPageNum(number);
                        Page<?> result = targetPage.read(target.service(), criteria, targetKey.getName());
                        List<?> rows = result.getRecords();
                        inspected += rows.size();
                        if (inspected > MAX_TARGETS) throw new IllegalArgumentException("单个动态关联最多读取 5000 条目标记录");
                        for (Object row : rows) {
                            IEntity<?> entity = (IEntity<?>) row;
                            Key key = key(entity, targetKey);
                            Object id = CrudIdSupport.requireIdEntity(entity, "动态关联目标").getId();
                            if (id == null) throw new IllegalStateException("动态关联目标没有返回 ID");
                            if (key != null && (expected == null || expected.contains(key)) && found.add(id)) {
                                List<IEntity<?>> values = grouped.computeIfAbsent(key, ignored -> new ArrayList<>());
                                if (values.size() >= MAX_PER_ROOT) throw new IllegalArgumentException("一条记录的动态关联最多返回 200 项");
                                values.add(entity);
                            }
                        }
                        if (rows.isEmpty() || rows.size() < result.getPageSize()) break;
                        page.setPageSize(result.getPageSize());
                    }
                }
                grouped.values().forEach(values -> values.forEach(supplemental::hide));
                return grouped;
            } finally {
                supplemental.restore();
                where.setWhereConditions(original);
                order.setOrderBy(originalOrder);
                page.setPageNum(originalPage);
                page.setPageSize(originalSize);
                page.setSearchCountFlag(originalCount);
            }
        }
    }
}
