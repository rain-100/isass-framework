// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import vip.isass.framework.common.criteria.JoinCondition;
import vip.isass.framework.common.criteria.RelatedCondition;
import vip.isass.framework.common.criteria.WhereCondition;
import vip.isass.framework.common.criteria.impl.type.Condition;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IIdEntity;
import vip.isass.framework.common.entity.ITenantEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.common.support.JsonUtil;
import vip.isass.framework.database.core.repository.IRepository;
import vip.isass.framework.entrypoint.annotation.EntrypointInfo;
import vip.isass.framework.nocode.lifecycle.CrudQueryLifecycleContext;
import vip.isass.framework.nocode.lifecycle.CrudQueryLifecycleListener;
import vip.isass.framework.nocode.security.NocodeAuthorizationContext;
import vip.isass.framework.nocode.security.NocodePermissionEvaluator;
import vip.isass.framework.security.data.DataReadContext;
import vip.isass.framework.security.data.DataReadPolicy;
import vip.isass.framework.security.data.TrustedReadContext;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DynamicAssociationQueryTest {

    private final IRepository<DynamicRecord, DynamicCriteria> repository = mock(IRepository.class);
    private final RecordService service = new RecordService(repository);
    private CrudQueryExecutorProvider executor;

    @AfterEach
    void resetExecutor() {
        if (executor != null) executor.destroy();
    }

    @Test
    void selfAssociationRunsAnIndependentProtectedTargetReadAndKeepsRootPaging() {
        List<String> order = new ArrayList<>();
        List<NocodeAuthorizationContext> authorization = new ArrayList<>();
        DynamicCriteria root = new DynamicCriteria().setReturnField("name").setPageNum(2L).setPageSize(30L);
        DynamicCriteria child = new DynamicCriteria().equals("name", "eligible").setReturnField("name");
        root.loadRelated(relation("matchingItems", Kind.MANY, "id", "parentId").setCriteria(child));
        WhereCondition rootScope = WhereCondition.eq("tenantId", 7L);
        WhereCondition childScope = WhereCondition.eq("visible", true);
        launch(authorization::add, new CrudQueryLifecycleListener() {
            @Override
            public void beforeQuery(CrudQueryLifecycleContext<?, ?, ?> context) {
                assertSame(service, context.service());
                boolean main = context.request().criteria() == root;
                order.add(main ? "before root" : "before child");
                assertTrue(TrustedReadContext.conditions(root).isEmpty());
                context.addReadRestriction(main ? rootScope : childScope);
            }

            @Override
            public void afterQuery(CrudQueryLifecycleContext<?, ?, ?> context) {
                order.add(context.request().criteria() == root ? "after root" : "after child");
                context.result().records().forEach(record -> HiddenDataFields.mark(record, "secret"));
            }
        });
        List<WhereCondition> original = child.getWhereConditions();
        DynamicRecord first = new DynamicRecord(10L, 7L, null, "first");
        DynamicRecord second = new DynamicRecord(20L, 7L, null, "second");
        DynamicRecord included = new DynamicRecord(11L, 7L, 10L, "eligible");
        DynamicRecord conflictingTenant = new DynamicRecord(12L, 99L, 10L, "cross tenant");
        when(repository.findPageByCriteria(any())).thenAnswer(invocation -> {
            DynamicCriteria criteria = invocation.getArgument(0);
            if (criteria == root) {
                assertTrue(criteria.getReturnFields().containsAll(List.of("name", "id", "tenantId")));
                assertEquals(List.of(rootScope), TrustedReadContext.conditions(criteria));
                return Page.of(List.of(first, second), 2, 30, 102);
            }
            assertSame(child, criteria);
            assertEquals(List.of(childScope), TrustedReadContext.conditions(criteria));
            assertEquals(List.of(), TrustedReadContext.conditions(root));
            assertTrue(criteria.getReturnFields().containsAll(List.of("name", "id", "parentId", "tenantId")));
            assertSame(original, criteria.getWhereConditions().getFirst().getChildren());
            WhereCondition constraint = criteria.getWhereConditions().getLast();
            assertEquals("parentId", constraint.getSourceProperty());
            assertEquals(Condition.Membership.IN, constraint.getCondition());
            assertEquals(List.of(10L, 20L), constraint.getValue());
            return Page.of(List.of(included, conflictingTenant), 1, 200, 0);
        });

        Page<DynamicRecord> result = service.page(root);

        assertEquals(2L, result.getPageNum());
        assertEquals(30L, result.getPageSize());
        assertEquals(102L, result.getTotal());
        assertEquals(4L, result.getPageCount());
        assertEquals(List.of(first, second), result.getRecords());
        assertEquals(List.of(included), first.relatedMany("matchingItems", DynamicRecord.class));
        assertEquals(List.of(), second.relatedMany("matchingItems", DynamicRecord.class));
        assertEquals(List.of("before root", "after root", "before child", "after child"), order);
        assertEquals(1, authorization.size());
        assertEquals("phase1", authorization.getFirst().service());
        assertEquals("records", authorization.getFirst().context());
        assertEquals("record", authorization.getFirst().resource());
        assertEquals("page", authorization.getFirst().operation());
        assertEquals(List.of("name"), root.getReturnFields());
        assertEquals(List.of("name"), child.getReturnFields());
        assertSame(original, child.getWhereConditions());
        var json = JsonUtil.readTree(JsonUtil.writeValue(first));
        assertFalse(json.has("id"));
        assertFalse(json.has("tenantId"));
        assertFalse(json.has("secret"));
        assertEquals("eligible", json.path("matchingItems").path(0).path("name").asString());
        assertFalse(json.path("matchingItems").path(0).has("parentId"));
        assertFalse(json.path("matchingItems").path(0).has("secret"));
        assertTrue(first.presentProperties().isEmpty());
    }

    @Test
    void missingTargetPermissionRejectsBeforeRootOrTargetRowsAreRead() {
        launch(context -> { throw new SecurityException("denied target page"); });
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("items", Kind.MANY, "id", "parentId"));
        assertThrows(SecurityException.class, () -> service.page(root));
        verifyNoInteractions(repository);
    }

    @Test
    void optInFilterRestrictsRootBeforePaginationAndUsesTheSameVisibleTargetSnapshot() {
        List<String> readOrder = new ArrayList<>();
        DynamicCriteria target = new DynamicCriteria().equals("name", "eligible").orderBy("name", "asc");
        DynamicCriteria root = new DynamicCriteria().setPageNum(2L).setPageSize(2L)
                .equals("name", "work").orEquals("name", "alternative");
        root.loadRelated(relation("items", Kind.MANY, "id", "parentId").setCriteria(target).setFilterRootFlag(true));
        List<WhereCondition> rootBusiness = root.getWhereConditions();
        DynamicRecord matchingRoot = new DynamicRecord(3L, 7L, null, "work");
        DynamicRecord matchingTarget = new DynamicRecord(17L, 7L, 3L, "eligible");
        DynamicRecord otherTenantTarget = new DynamicRecord(18L, 99L, 3L, "eligible");
        launch(NocodePermissionEvaluator.ALLOW_ALL);
        when(repository.findPageByCriteria(any())).thenAnswer(invocation -> {
            DynamicCriteria query = invocation.getArgument(0);
            if (query == target) {
                readOrder.add("target");
                assertEquals(1, target.getWhereConditions().size());
                assertEquals("eligible", target.getWhereConditions().getFirst().getChildren().getFirst().getValue());
                assertEquals("name asc,id asc", target.getOrderBy());
                return Page.of(List.of(matchingTarget, otherTenantTarget), 1, 200, 0);
            }
            readOrder.add("root");
            assertSame(root, query);
            assertSame(rootBusiness, root.getWhereConditions());
            assertEquals(2L, root.getPageNum());
            assertEquals(2L, root.getPageSize());
            List<WhereCondition> restrictions = TrustedReadContext.conditions(root);
            assertEquals(1, restrictions.size());
            WhereCondition allowed = restrictions.getFirst();
            assertEquals(Condition.Logical.OR, allowed.getCondition());
            assertEquals(List.of(7L, 99L), allowed.getChildren().stream().map(group -> group.getChildren().getFirst().getValue()).toList());
            for (WhereCondition group : allowed.getChildren()) {
                WhereCondition idIn = group.getChildren().getLast();
                assertEquals("id", idIn.getSourceProperty());
                assertEquals(Condition.Membership.IN, idIn.getCondition());
                assertEquals(List.of(3L), idIn.getValue());
            }
            return Page.of(List.of(matchingRoot), 2, 2, 3);
        });

        Page<DynamicRecord> page = service.page(root);
        assertEquals(List.of("target", "root"), readOrder);
        assertEquals(3L, page.getTotal());
        assertEquals(2L, page.getPageCount());
        assertEquals(List.of(matchingTarget), matchingRoot.relatedMany("items", DynamicRecord.class));
        assertSame(rootBusiness, root.getWhereConditions());
        assertEquals("name asc", target.getOrderBy());
        assertTrue(TrustedReadContext.conditions(root).isEmpty());
    }

    @Test
    void noVisibleFilterTargetCompilesAnEmptyRootSelectionInsteadOfIgnoringTheFilter() {
        DynamicCriteria target = new DynamicCriteria();
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("items", Kind.MANY, "id", "parentId")
                .setCriteria(target).setFilterRootFlag(true));
        launch(NocodePermissionEvaluator.ALLOW_ALL);
        when(repository.findPageByCriteria(any())).thenAnswer(invocation -> {
            if (invocation.getArgument(0) == target) return Page.empty(1, 200);
            List<WhereCondition> restrictions = TrustedReadContext.conditions(root);
            assertEquals(1, restrictions.size());
            assertEquals(Condition.Logical.AND, restrictions.getFirst().getCondition());
            assertEquals(List.of(Condition.NullCheck.IS_NULL, Condition.NullCheck.IS_NOT_NULL),
                    restrictions.getFirst().getChildren().stream().map(WhereCondition::getCondition).toList());
            return Page.empty(1, 20);
        });
        assertTrue(service.page(root).getRecords().isEmpty());
    }

    @Test
    void explicitRelationCanReuseTheWritableJsonAliasWithoutAnEntityMember() {
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("writeItems", Kind.MANY, "id", "parentId"));
        DynamicRecord parent = new DynamicRecord(15L, 7L, null, "parent");
        DynamicRecord child = new DynamicRecord(16L, 7L, 15L, "child");
        executor = new CrudQueryExecutorProvider(new CrudQueryExecutor(
                new AssociationQueryCoordinator(List.of(service), () -> NocodePermissionEvaluator.ALLOW_ALL,
                        ignored -> List.of(EntityAssociation.many("writeItems", DynamicRecord.class,
                                "id", "parentId").writable())), List.of()));
        when(repository.findPageByCriteria(any())).thenAnswer(invocation -> invocation.getArgument(0) == root
                ? Page.of(List.of(parent), 1, 20, 1) : Page.of(List.of(child), 1, 1000, 0));

        assertEquals(List.of(parent), service.page(root).getRecords());
        assertEquals(List.of(child), parent.relatedMany("writeItems", DynamicRecord.class));
        assertEquals("child", JsonUtil.readTree(JsonUtil.writeValue(parent)).path("writeItems").path(0).path("name").asString());
        assertTrue(parent.presentProperties().isEmpty());
    }

    @Test
    void rejectsWritableAliasWithDifferentExplicitReadShapeBeforeDatabaseAccess() {
        executor = new CrudQueryExecutorProvider(new CrudQueryExecutor(
                new AssociationQueryCoordinator(List.of(service), () -> NocodePermissionEvaluator.ALLOW_ALL,
                        ignored -> List.of(EntityAssociation.many("writeItems", DynamicRecord.class,
                                "id", "parentId").writable())), List.of()));
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("writeItems", Kind.MANY, "id", "id"));

        var error = assertThrows(IllegalArgumentException.class, () -> service.page(root));
        assertTrue(error.getMessage().contains("读取结构与同名可写关联不一致"));
        verifyNoInteractions(repository);
    }

    @Test
    void rootReadPolicyRejectsAHiddenMatchKeyBeforeAnyDataIsRead() {
        launch(NocodePermissionEvaluator.ALLOW_ALL, new CrudQueryLifecycleListener() {
            @Override
            public void beforeQuery(CrudQueryLifecycleContext<?, ?, ?> context) {
                context.attributes().put("scope", DataReadContext.open(new DataReadPolicy() {
                    @Override public List<WhereCondition> conditions(Class<?> type) { return List.of(); }
                    @Override public void requireQueryable(Class<?> type, String property) {
                        if ("secret".equals(property)) throw new SecurityException("cannot use secret");
                    }
                }));
            }

            @Override
            public void onFailure(CrudQueryLifecycleContext<?, ?, ?> context, Throwable error) {
                ((DataReadContext.Scope) context.attributes().get("scope")).close();
            }
        });
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("matches", Kind.ONE, "secret", "name"));
        assertThrows(SecurityException.class, () -> service.page(root));
        verifyNoInteractions(repository);
    }

    @Test
    void prefilterCannotUseATargetFieldDisallowedByTheTargetReadPolicy() {
        DynamicCriteria target = new DynamicCriteria();
        launch(NocodePermissionEvaluator.ALLOW_ALL, new CrudQueryLifecycleListener() {
            @Override
            public void beforeQuery(CrudQueryLifecycleContext<?, ?, ?> context) {
                assertSame(target, context.request().criteria());
                context.attributes().put("scope", DataReadContext.open(new DataReadPolicy() {
                    @Override public List<WhereCondition> conditions(Class<?> type) { return List.of(); }
                    @Override public void requireQueryable(Class<?> type, String property) {
                        if ("secret".equals(property)) throw new SecurityException("cannot use target secret");
                    }
                }));
            }

            @Override
            public void onFailure(CrudQueryLifecycleContext<?, ?, ?> context, Throwable error) {
                ((DataReadContext.Scope) context.attributes().get("scope")).close();
            }
        });
        DynamicCriteria root = new DynamicCriteria().loadRelated(relation("matches", Kind.MANY, "name", "secret")
                .setCriteria(target).setFilterRootFlag(true));

        assertThrows(SecurityException.class, () -> service.page(root));
        verifyNoInteractions(repository);
    }

    @Test
    void noContentCanBeShadowedAndDynamicTargetCriteriaCannotUseAnotherQueryResource() {
        launch(context -> { throw new AssertionError("invalid requests must not open permissions or query"); });
        DynamicCriteria collision = new DynamicCriteria().loadRelated(relation("name", Kind.MANY, "id", "parentId"));
        assertThrows(IllegalArgumentException.class, () -> service.page(collision));
        DynamicCriteria child = new DynamicCriteria().exists(new DynamicCriteria());
        DynamicCriteria nested = new DynamicCriteria().loadRelated(relation("items", Kind.MANY, "id", "parentId").setCriteria(child));
        assertThrows(IllegalArgumentException.class, () -> service.page(nested));
        verifyNoInteractions(repository);
    }

    @Test
    void rawDynamicJoinCannotEscapeTargetPolicyByNestingUnderExistence() {
        launch(context -> { throw new AssertionError("invalid JOIN must not query"); });
        DynamicCriteria nested = new DynamicCriteria().leftJoin(new JoinCondition()
                .setTargetCriteria(new DynamicCriteria()).setTargetResource("records/record")
                .setFilterOnlyFlag(true));
        DynamicCriteria root = new DynamicCriteria().exists(nested);
        assertThrows(IllegalArgumentException.class, () -> service.exists(root));
        verifyNoInteractions(repository);
    }

    @Test
    void rawJoinWithoutProjectionIsNotAnAlternatePublicAssociationProtocol() {
        launch(context -> { throw new AssertionError("invalid JOIN must not query"); });
        DynamicCriteria root = new DynamicCriteria()
                .leftJoin(DynamicRecord.class, DynamicRecord::getId, DynamicRecord::getId);
        assertThrows(IllegalArgumentException.class, () -> service.page(root));
        verifyNoInteractions(repository);
    }

    private void launch(NocodePermissionEvaluator permissions, CrudQueryLifecycleListener... listeners) {
        executor = new CrudQueryExecutorProvider(new CrudQueryExecutor(
                new AssociationQueryCoordinator(List.of(service), () -> permissions), List.of(listeners)));
    }

    private RelatedCondition relation(String alias, Kind kind, String local, String target) {
        return new RelatedCondition().setProperty(alias).setTargetResource("records/record")
                .setKind(kind).setLocalKey(local).setTargetKey(target);
    }

    @EntrypointInfo(serviceName = "phase1", contextName = "records", resourceName = "record")
    interface RecordEntrypoint extends ICrudService<DynamicRecord, DynamicCriteria, Long> { }

    record RecordService(IRepository<DynamicRecord, DynamicCriteria> repository)
            implements RecordEntrypoint, ILocalCrudService<DynamicRecord, DynamicCriteria, Long> {
        @Override public IRepository<DynamicRecord, DynamicCriteria> getRepository() { return repository; }
    }

    static final class DynamicCriteria extends FullTypeCriteria<DynamicRecord, DynamicCriteria> { }

    static final class DynamicRecord implements IIdEntity<Long, DynamicRecord>, ITenantEntity<Long, DynamicRecord> {
        private final transient RelatedData projection = new RelatedData();
        private Long id;
        private Long tenantId;
        private Long parentId;
        private String name;
        private String secret = "private";

        DynamicRecord() { }

        DynamicRecord(Long id, Long tenantId, Long parentId, String name) {
            this.id = id;
            this.tenantId = tenantId;
            this.parentId = parentId;
            this.name = name;
        }

        @Override public RelatedData relatedData() { return projection; }
        @Override public DynamicRecord randomEntity() { return this; }
        @Override public Long getId() { return id; }
        @Override public void setId(Long id) { this.id = id; }
        @Override public Long getTenantId() { return tenantId; }
        @Override public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
        public Long getParentId() { return parentId; }
        public String getName() { return name; }
        public String getSecret() { return secret; }
    }

}
