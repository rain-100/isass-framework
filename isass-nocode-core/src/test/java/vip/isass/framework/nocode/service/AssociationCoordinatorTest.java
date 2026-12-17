// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.service;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.criteria.ICriteria;
import vip.isass.framework.common.criteria.EmptyCriteria;
import vip.isass.framework.common.criteria.WhereCondition;
import vip.isass.framework.common.criteria.impl.type.Condition;
import java.util.Objects;
import vip.isass.framework.common.criteria.UpdateMode;
import vip.isass.framework.common.criteria.NullValueMode;
import vip.isass.framework.common.criteria.field.IIdCriteria;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.IIdEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.exception.AbsentException;
import vip.isass.framework.common.support.JsonUtil;
import vip.isass.framework.database.core.repository.IRepository;
import vip.isass.framework.entrypoint.PropertyPresenceBinder;
import vip.isass.framework.nocode.entity.SuperCudReq;
import vip.isass.framework.nocode.lifecycle.CrudWriteLifecycleContext;
import vip.isass.framework.nocode.lifecycle.CrudWriteLifecycleListener;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssociationCoordinatorTest {
    private AssociationWriteCoordinator writer(Collection<ILocalCrudService<?, ?, ?>> services) {
        return writer(services, (service, request) -> { });
    }

    private AssociationWriteCoordinator writer(Collection<ILocalCrudService<?, ?, ?>> services,
            BiConsumer<ILocalCrudService<?, ?, ?>, SuperCudReq<?, ?, ?>> authorization) {
        return new AssociationWriteCoordinator(services, authorization, () -> List.of(new Associations()));
    }

    @Test
    void originalNestedJsonIsClaimedAndSavedUsingTheRealParentId() {
        ParentRepository parents = new ParentRepository();
        ChildRepository children = new ChildRepository();
        var rootService = new ParentService(parents);
        var executor = new CrudWriteExecutor(writer(List.of(rootService, new ChildService(children))));
        Parent root = parseParent("{\"editableChildren\":[{\"name\":\"default\"}]}");
        assertTrue(root.relatedData().isUnbound("editableChildren"));

        executor.superCud(rootService, SuperCudReq.add(root));

        assertEquals(1, parents.rows.size());
        assertEquals(root.getId(), children.rows.values().iterator().next().getParentId());
        assertEquals("default", children.rows.values().iterator().next().getName());
        assertThrows(IllegalArgumentException.class, () -> executor.superCud(rootService,
                SuperCudReq.add(parseParent("{\"onlyReadFromQuery\":[{\"name\":\"not writable\"}]}"))));
        assertEquals(1, children.rows.size());
    }

    @Test
    void failedChildLifecycleRollsBackTheOriginalRequestAfterRootInsert() {
        ParentRepository parents = new ParentRepository();
        ChildRepository children = new ChildRepository();
        var rootService = new ParentService(parents);
        CrudWriteLifecycleListener denyChildAfterRootInsert = new CrudWriteLifecycleListener() {
            @Override public boolean supports(CrudWriteLifecycleContext<?, ?, ?> context) {
                return context.entityClass() == Child.class;
            }
            @Override public void beforeExecute(CrudWriteLifecycleContext<?, ?, ?> context) {
                assertEquals(1, parents.rows.size());
                throw new IllegalStateException("late child business denial");
            }
        };
        var transaction = new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object object, TransactionDefinition definition) { }
            @Override protected void doCommit(DefaultTransactionStatus status) { throw new AssertionError("must not commit"); }
            @Override protected void doRollback(DefaultTransactionStatus status) { parents.rows.clear(); }
        };
        var executor = new CrudWriteExecutor(writer(List.of(rootService, new ChildService(children))), transaction,
                List.of(denyChildAfterRootInsert));
        var provider = new CrudWriteExecutorProvider(executor);
        try {
            assertThrows(IllegalStateException.class, () -> new TransactionTemplate(transaction).execute(status ->
                    executor.superCud(rootService, SuperCudReq.add(parseParent("{\"editableChildren\":[{\"name\":\"default\"}]}")))));
        } finally {
            provider.destroy();
        }
        assertTrue(parents.rows.isEmpty());
        assertTrue(children.rows.isEmpty());
    }

    private Parent parseParent(String json) {
        Parent root = JsonUtil.readValue(json, Parent.class);
        PropertyPresenceBinder.bind(root, JsonUtil.readValue(json, Object.class));
        return root;
    }

    @Test
    void foreignKeyCreateDoesNotRevisitNewChildAsAnExistingEntity() {
        var details = new DetailRepository();
        var children = new ChildService(new ChildRepository());
        var executor = new CrudWriteExecutor(writer(List.of(children, new DetailService(details))));
        var child = new Child(null, 2L, "child");
        child.setDetail(new Detail(null, "new"));
        child.markPresentProperty("detail");
        executor.superCud(children, SuperCudReq.add(child));
        assertEquals(1, details.rows.size());
        assertEquals(child.getDetail().getId(), child.getDetailId());
        assertEquals(0, details.idLookups);
    }

    @Test
    void directAssociationKeepsExplicitNullModeInsteadOfDroppingOrWideningIt() {
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "old"));
        var coordinator = writer(List.of(new ChildService(children)));
        Parent parent = new Parent(1L);
        Child clear = new Child(10L, 1L, null);
        clear.markPresentProperty("name");
        parent.setChildren(List.of(clear));

        coordinator.afterSave(parent, new ParentCriteria()
                .setNullValueMode(NullValueMode.WRITE_PRESENT_NULL), false);

        assertEquals(NullValueMode.WRITE_PRESENT_NULL, children.lastUpdateCriteria.resolveNullValueMode());
        assertEquals(1, children.rows.size());
    }

    @Test
    void savesAndReplacesSubmittedDirectAssociations() {
        ParentRepository parents = new ParentRepository();
        ChildRepository children = new ChildRepository();
        ParentService parentService = new ParentService(parents);
        ChildService childService = new ChildService(children);
        AssociationWriteCoordinator coordinator = writer(
                List.of(parentService, childService));
        Parent parent = new Parent(1L);
        Child retained = new Child(10L, 1L, "updated");
        Child removed = new Child(11L, 1L, "removed");
        children.rows.put(10L, new Child(10L, 1L, "old"));
        children.rows.put(11L, removed);
        Child added = new Child(null, null, "new");
        parent.setChildren(List.of(retained, added));

        coordinator.afterSave(parent, new ParentCriteria().setUpdateMode(UpdateMode.REPLACE), false);

        assertEquals(1L, added.getParentId());
        assertEquals("updated", children.rows.get(10L).getName());
        assertEquals(List.of(10L, 12L), new ArrayList<>(children.rows.keySet()));
    }

    @Test
    void replaceWithOmittedOrNullAssociationLeavesExistingChildrenAndIgnoresUnsubmittedAlias() {
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "existing"));
        var coordinator = writer(List.of(new ChildService(children)));
        var options = new ParentCriteria().setUpdateMode(UpdateMode.REPLACE);
        Parent parent = new Parent(1L);
        Child preview = new Child(null, null, "query result");
        // The alias is a real writable association, but populating the shared map does not submit it.
        parent.relatedData().put("editableChildren", Child.class, EntityAssociation.Kind.MANY, List.of(preview));

        assertFalse(coordinator.onlySubmittedAssociation(parent));
        coordinator.validateSaveCapabilities(parent, false);
        coordinator.authorizeGraph(parent, options, false, null);
        coordinator.afterSave(parent, options, false);
        parent.submitRelated("editableChildren", null);
        coordinator.afterSave(parent, options, false);
        assertEquals(List.of(10L), new ArrayList<>(children.rows.keySet()));
        assertNull(preview.getParentId());

        Child submitted = new Child(null, null, "explicitly submitted");
        parent.submitRelated("editableChildren", List.of(submitted));
        coordinator.afterSave(parent, options, false);
        assertEquals(1L, submitted.getParentId());
        assertEquals(List.of(submitted.getId()), new ArrayList<>(children.rows.keySet()));
    }

    @Test
    void emptyArrayLeavesChildrenByDefaultAndOnlyClearsOwnedChildrenWithExplicitReplace() {
        var parents = new ParentRepository();
        var children = new ChildRepository();
        parents.rows.put(1L, new Parent(1L));
        children.rows.put(10L, new Child(10L, 1L, "owned"));
        children.rows.put(20L, new Child(20L, 2L, "unrelated"));
        var rootService = new ParentService(parents);
        var executor = new CrudWriteExecutor(writer(List.of(rootService, new ChildService(children))));

        executor.superCud(rootService, SuperCudReq.update(parseParent("{\"id\":1,\"editableChildren\":[]}")));
        assertEquals(List.of(10L, 20L), new ArrayList<>(children.rows.keySet()));
        assertEquals(0, children.queryCount);

        var replace = JsonUtil.readValue("{\"id\":1,\"updateMode\":\"REPLACE\"}", ParentCriteria.class);
        var explicitNull = parseParent("{\"id\":1,\"editableChildren\":null}");
        executor.superCud(rootService, SuperCudReq.updateByCriteria(List.of(explicitNull), replace));
        assertEquals(List.of(10L, 20L), new ArrayList<>(children.rows.keySet()));
        assertTrue(explicitNull.relatedData().has("editableChildren"));
        assertNull(explicitNull.relatedData().value("editableChildren"));
        assertEquals(0, children.queryCount);

        executor.superCud(rootService, SuperCudReq.updateByCriteria(
                List.of(parseParent("{\"id\":1,\"editableChildren\":[]}")), replace));
        assertEquals(List.of(20L), new ArrayList<>(children.rows.keySet()));
    }

    @Test
    void deniedEmptyReplaceRollsBackAndDoesNotTouchExistingChildren() {
        var parents = new ParentRepository();
        var children = new ChildRepository();
        parents.rows.put(1L, new Parent(1L));
        children.rows.put(10L, new Child(10L, 1L, "owned"));
        var rootService = new ParentService(parents);
        var childService = new ChildService(children);
        var coordinator = writer(List.of(rootService, childService), (service, request) -> {
            assertSame(childService, service);
            assertEquals(List.of(10L), request.deleteIds());
            throw new SecurityException("target delete denied");
        });
        var rolledBack = new AtomicBoolean();
        var transaction = new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object object, TransactionDefinition definition) { }
            @Override protected void doCommit(DefaultTransactionStatus status) { throw new AssertionError("must not commit"); }
            @Override protected void doRollback(DefaultTransactionStatus status) { rolledBack.set(true); }
        };

        assertThrows(SecurityException.class, () -> new TransactionTemplate(transaction).execute(status ->
                new CrudWriteExecutor(coordinator).superCud(rootService, SuperCudReq.updateByCriteria(
                        List.of(parseParent("{\"id\":1,\"editableChildren\":[]}")),
                        new ParentCriteria().setId(1L).setUpdateMode(UpdateMode.REPLACE)))));
        assertTrue(rolledBack.get());
        assertEquals(List.of(10L), new ArrayList<>(children.rows.keySet()));
    }

    @Test
    void rejectsSubmissionOfReadOnlyNamedAssociationBeforeAnyNestedOrRootWrite() {
        ParentRepository parents = new ParentRepository();
        ParentService rootService = new ParentService(parents);
        ChildRepository children = new ChildRepository();
        var coordinator = writer(List.of(rootService, new ChildService(children)));
        var root = new Parent(1L);
        var submitted = List.of(new Child(null, null, "must not be saved"));

        var typed = new Parent(1L);
        typed.submitRelated("inspectionChildren", submitted);
        assertThrows(IllegalArgumentException.class, () ->
                new CrudWriteExecutor(coordinator).superCud(rootService, SuperCudReq.update(typed)));
        root.setInspectionChildren(submitted);
        var error = assertThrows(IllegalArgumentException.class,
                () -> new CrudWriteExecutor(coordinator).superCud(rootService, SuperCudReq.update(root)));

        assertTrue(error.getMessage().contains("inspectionChildren"));
        assertTrue(parents.rows.isEmpty());
        assertTrue(children.rows.isEmpty());
    }

    @Test
    void associationWritesAreAllowedByTargetOperationAuthorization() {
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "old"));
        ChildService childService = new ChildService(children);
        List<String> operations = new ArrayList<>();
        AssociationWriteCoordinator coordinator = writer(
                List.of(childService), (service, request) -> {
                    assertSame(childService, service);
                    if (!request.addEntities().isEmpty()) {
                        operations.add("create");
                    }
                    if (!request.updateEntities().isEmpty()) {
                        operations.add("update");
                    }
                });
        Parent parent = new Parent(1L);
        parent.setChildren(List.of(new Child(null, null, "new"), new Child(10L, null, "updated")));

        coordinator.validateSaveCapabilities(parent, false);
        coordinator.authorizeGraph(parent, null, false, null);
        coordinator.afterSave(parent, null, false);

        assertTrue(operations.containsAll(List.of("create", "update")));
        assertEquals(2, children.rows.size());
        assertEquals("updated", children.rows.get(10L).getName());
    }

    @Test
    void deniedTargetCreateOrUpdatePreventsAllSubmittedGraphWrites() {
        for (boolean denyCreate : List.of(true, false)) {
            ParentRepository parents = new ParentRepository();
            ChildRepository children = new ChildRepository();
            children.rows.put(10L, new Child(10L, 1L, "old"));
            ParentService parentService = new ParentService(parents);
            AssociationWriteCoordinator coordinator = writer(
                    List.of(parentService, new ChildService(children)), (service, request) -> {
                        if (denyCreate && !request.addEntities().isEmpty()
                                || !denyCreate && !request.updateEntities().isEmpty()) {
                            throw new SecurityException("target operation denied");
                        }
                    });
            Parent parent = new Parent(1L);
            parent.setChildren(List.of(new Child(null, null, "new"), new Child(10L, null, "updated")));

            assertThrows(SecurityException.class, () -> new CrudWriteExecutor(coordinator)
                    .superCud(parentService, SuperCudReq.update(parent)));

            assertTrue(parents.rows.isEmpty());
            assertEquals(List.of(10L), new ArrayList<>(children.rows.keySet()));
            assertEquals("old", children.rows.get(10L).getName());
        }
    }

    @Test
    void replaceAndCascadeDeletionRequireTargetDeleteAuthorization() {
        ParentRepository parents = new ParentRepository();
        parents.rows.put(1L, new Parent(1L));
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "retained"));
        children.rows.put(11L, new Child(11L, 1L, "removed"));
        ParentService parentService = new ParentService(parents);
        AssociationWriteCoordinator coordinator = writer(
                List.of(parentService, new ChildService(children)), (service, request) -> {
                    if (!request.deleteIds().isEmpty()) {
                        throw new SecurityException("target delete denied");
                    }
                });
        Parent parent = new Parent(1L);
        parent.setChildren(List.of(new Child(10L, 1L, "updated")));

        assertThrows(SecurityException.class, () -> new CrudWriteExecutor(coordinator)
                .superCud(parentService, SuperCudReq.updateByCriteria(List.of(parent),
                        new ParentCriteria().setId(1L).setUpdateMode(UpdateMode.REPLACE))));
        assertEquals("retained", children.rows.get(10L).getName());
        assertThrows(SecurityException.class, () -> coordinator.beforeDelete(parentService, List.of(1L)));
        assertEquals(List.of(10L, 11L), new ArrayList<>(children.rows.keySet()));
    }

    @Test
    void idOnlyReferenceDoesNotRequireTargetMutationPermission() {
        DetailRepository details = new DetailRepository();
        Detail stored = new Detail(100L, "unchanged");
        stored.setParentId(1L);
        details.rows.put(100L, stored);
        AssociationWriteCoordinator coordinator = writer(
                List.of(new DetailService(details)), (service, request) -> {
                    throw new SecurityException("no target mutation permission");
                });
        Detail reference = new Detail();
        reference.setId(100L);
        Parent parent = new Parent(1L);
        parent.setProfile(reference);

        coordinator.validateSaveCapabilities(parent, false);
        coordinator.authorizeGraph(parent, null, false, null);
        coordinator.afterSave(parent, null, false);

        assertSame(stored, details.rows.get(100L));
    }

    @Test
    void updatesExistingOneToOneAssociationByRelationKeyWhenIdIsOmitted() {
        ParentRepository parents = new ParentRepository();
        DetailRepository details = new DetailRepository();
        Detail existing = new Detail(100L, "old");
        existing.setParentId(1L);
        details.rows.put(existing.getId(), existing);
        AssociationWriteCoordinator coordinator = writer(
                List.of(new ParentService(parents), new DetailService(details)));
        Parent parent = new Parent(1L);
        Detail submitted = new Detail(null, "updated");
        parent.setProfile(submitted);

        coordinator.afterSave(parent, null, false);

        assertEquals(100L, submitted.getId());
        assertNull(submitted.getParentId()); // Existing owner's foreign key is validated, not re-submitted.
        assertEquals(1L, details.rows.get(100L).getParentId());
        assertEquals("updated", details.rows.get(100L).getName());
    }

    @Test
    void criteriaIdControlsIdlessRootAssociationUpdate() {
        ParentRepository parents = new ParentRepository();
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "old"));
        ParentService parentService = new ParentService(parents);
        AssociationWriteCoordinator coordinator = writer(
                List.of(parentService, new ChildService(children)));
        Parent submitted = new Parent(null);
        submitted.setChildren(List.of(new Child(10L, null, "new")));

        var result = new CrudWriteExecutor(coordinator).superCud(parentService,
                SuperCudReq.updateByCriteria(
                        List.of(submitted), new ParentCriteria().setId(1L)));

        assertEquals(1, result.updatedCount());
        assertEquals(1L, children.rows.get(10L).getParentId());
        assertEquals("new", children.rows.get(10L).getName());
        assertThrows(IllegalArgumentException.class, () -> new CrudWriteExecutor(coordinator).superCud(parentService,
                SuperCudReq.updateByCriteria(
                        List.of(submitted), new ParentCriteria().equals("profile", null))));
    }

    @Test
    void missingRootDoesNotWriteSubmittedAssociation() {
        ParentRepository parents = new ParentRepository();
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "old"));
        ParentService parentService = new ParentService(parents);
        AssociationWriteCoordinator coordinator = writer(
                List.of(parentService, new ChildService(children)));
        Parent submitted = new Parent(null);
        submitted.setChildren(List.of(new Child(10L, null, "new")));

        assertThrows(AbsentException.class, () -> new CrudWriteExecutor(coordinator).superCud(parentService,
                SuperCudReq.updateByCriteria(List.of(submitted), new ParentCriteria().setId(2L))));

        assertEquals("old", children.rows.get(10L).getName());
        assertEquals(1L, children.rows.get(10L).getParentId());
    }

    @Test
    void cascadeDeleteBatchesOnlyDeclaredChildren() {
        ParentRepository parents = new ParentRepository();
        parents.rows.put(1L, new Parent(1L));
        ChildRepository children = new ChildRepository();
        children.rows.put(10L, new Child(10L, 1L, "a"));
        children.rows.put(11L, new Child(11L, 1L, "b"));
        children.rows.put(20L, new Child(20L, 2L, "unrelated"));
        DetailRepository details = new DetailRepository();
        Detail profile = new Detail(100L, "retained");
        profile.setParentId(1L);
        details.rows.put(100L, profile);
        ParentService parentService = new ParentService(parents);
        AssociationWriteCoordinator coordinator = writer(
                List.of(parentService, new ChildService(children), new DetailService(details)));

        coordinator.beforeDelete(parentService, List.of(1L));

        assertEquals(List.of(20L), new ArrayList<>(children.rows.keySet()));
        assertEquals(List.of(100L), new ArrayList<>(details.rows.keySet()));
    }

    static final class Parent implements IIdEntity<Long, Parent> {
        private final transient RelatedData relatedData = new RelatedData();
        private Long id;
        private Collection<Child> children;
        private Collection<Child> inspectionChildren;
        private Detail profile;

        Parent() { }
        Parent(Long id) { this.id = id; }
        @Override public Long getId() { return id; }
        @Override public void setId(Long id) { this.id = id; }
        @Override public RelatedData relatedData() { return relatedData; }
        public Collection<Child> getChildren() { return children; }
        public void setChildren(Collection<Child> children) {
            this.children = children;
            markPresentProperty("children");
        }
        public Detail getProfile() { return profile; }
        public void setProfile(Detail profile) {
            this.profile = profile;
            markPresentProperty("profile");
        }
        public Collection<Child> getInspectionChildren() {
            return inspectionChildren;
        }
        public void setInspectionChildren(Collection<Child> inspectionChildren) {
            this.inspectionChildren = inspectionChildren;
            markPresentProperty("inspectionChildren");
        }
    }

    static final class Child implements IIdEntity<Long, Child> {
        private Long id;
        private Long parentId;
        private String name;
        private Long detailId;
        private Detail detail;

        Child() { }
        Child(Long id, Long parentId, String name) {
            this.id = id;
            this.parentId = parentId;
            this.name = name;
            markPresentProperty("name");
        }
        @Override public Long getId() { return id; }
        @Override public void setId(Long id) { this.id = id; }
        public Long getParentId() { return parentId; }
        public void setParentId(Long parentId) { this.parentId = parentId; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Long getDetailId() { return detailId; }
        public void setDetailId(Long detailId) { this.detailId = detailId; }
        public Detail getDetail() { return detail; }
        public void setDetail(Detail detail) { this.detail = detail; }
    }

    private static final class Associations implements CrudWriteLifecycleListener {
        @Override
        public List<EntityAssociation> writeAssociations(Class<?> sourceType) {
            if (sourceType == Parent.class) return List.of(
                    EntityAssociation.many("children", Child.class, "id", "parentId", true).writable(),
                    EntityAssociation.many("editableChildren", Child.class, "id", "parentId").writable(),
                    EntityAssociation.one("profile", Detail.class, "id", "parentId").writable(),
                    EntityAssociation.many("inspectionChildren", Child.class, "id", "parentId"));
            if (sourceType == Child.class) return List.of(
                    EntityAssociation.one("detail", Detail.class, "detailId", "id").writable());
            return List.of();
        }
    }

    static final class Detail implements IIdEntity<Long, Detail> {
        private Long id;
        private Long parentId;
        private String name;

        Detail() { }
        Detail(Long id, String name) {
            this.id = id;
            this.name = name;
            markPresentProperty("name");
        }
        @Override public Long getId() { return id; }
        @Override public void setId(Long id) { this.id = id; }
        public Long getParentId() { return parentId; }
        public void setParentId(Long parentId) { this.parentId = parentId; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    static final class ParentCriteria extends FullTypeCriteria<Parent, ParentCriteria>
            implements IIdCriteria<Long, Parent, ParentCriteria> {
    }

    static final class ChildCriteria extends FullTypeCriteria<Child, ChildCriteria>
            implements IIdCriteria<Long, Child, ChildCriteria> {
    }

    static final class DetailCriteria extends FullTypeCriteria<Detail, DetailCriteria>
            implements IIdCriteria<Long, Detail, DetailCriteria> {
    }

    record ParentService(ParentRepository repository)
            implements ILocalCrudService<Parent, ParentCriteria, Long> {
        @Override public IRepository<Parent, ParentCriteria> getRepository() { return repository; }
    }

    record ChildService(ChildRepository repository)
            implements ILocalCrudService<Child, ChildCriteria, Long> {
        @Override public IRepository<Child, ChildCriteria> getRepository() { return repository; }
    }

    record DetailService(DetailRepository repository)
            implements ILocalCrudService<Detail, DetailCriteria, Long> {
        @Override public IRepository<Detail, DetailCriteria> getRepository() { return repository; }
    }

    static final class ParentRepository implements IRepository<Parent, ParentCriteria> {
        private final Map<Long, Parent> rows = new LinkedHashMap<>();
        @Override public boolean add(Parent entity) {
            if (entity.getId() == null) entity.setId(1L);
            rows.put(entity.getId(), entity);
            return true;
        }
        @Override public Parent getEntityByIdForUpdate(Serializable id) {
            return Objects.equals(id, 1L) ? new Parent(1L) : null;
        }
        @Override public boolean isPresentByCriteria(ICriteria<Parent, ParentCriteria> criteria) {
            return Objects.equals(((ParentCriteria) criteria).getId(), 1L);
        }
        @Override public List<Parent> findByCriteria(ICriteria<Parent, ParentCriteria> criteria) {
            @SuppressWarnings("unchecked")
            Collection<Long> ids = ((ParentCriteria) criteria).getIn("id", Collection.class);
            return rows.values().stream().filter(parent -> ids == null || ids.contains(parent.getId())).toList();
        }
    }

    static final class ChildRepository implements IRepository<Child, ChildCriteria> {
        private final Map<Long, Child> rows = new LinkedHashMap<>();
        private int queryCount;
        private ChildCriteria lastUpdateCriteria;

        @Override public boolean add(Child entity) {
            if (entity.getId() == null) entity.setId(rows.keySet().stream().mapToLong(Long::longValue)
                    .max().orElse(0L) + 1L);
            rows.put(entity.getId(), entity);
            return true;
        }

        @Override public boolean updateById(Child entity) {
            Child stored = rows.get(entity.getId());
            if (stored == null) return false;
            stored.setName(entity.getName());
            if (entity.getParentId() != null) stored.setParentId(entity.getParentId());
            if (entity.getDetailId() != null) stored.setDetailId(entity.getDetailId());
            return true;
        }

        @Override public int updateCountByCriteria(Child entity, ICriteria<Child, ChildCriteria> criteria) {
            lastUpdateCriteria = (ChildCriteria) criteria;
            return updateById(entity) ? 1 : 0;
        }

        @Override public Child getEntityById(Serializable id) {
            return rows.get(id);
        }

        @Override public Page<Child> findPageByCriteria(ICriteria<Child, ChildCriteria> criteria) {
            List<Child> rows = findByCriteria(criteria);
            return Page.of(rows, 1, 1000, rows.size());
        }

        @Override public List<Child> findByCriteria(
                ICriteria<Child, ChildCriteria> criteria) {
            queryCount++;
            ChildCriteria filter = (ChildCriteria) criteria;
            Long parentId = filter.getEquals("parentId", Long.class);
            @SuppressWarnings("unchecked")
            Collection<Long> retained = filter.getNotIn("id", Collection.class);
            @SuppressWarnings("unchecked")
            Collection<Long> parentIds = filter.getIn("parentId", Collection.class);
            @SuppressWarnings("unchecked")
            Collection<Long> ids = filter.getIn("id", Collection.class);
            return rows.values().stream()
                    .filter(child -> parentId == null || Objects.equals(child.getParentId(), parentId))
                    .filter(child -> parentIds == null || parentIds.contains(child.getParentId()))
                    .filter(child -> ids == null || ids.contains(child.getId()))
                    .filter(child -> retained == null || !retained.contains(child.getId()))
                    .toList();
        }

        @Override public int deleteCountByIds(Collection<? extends Serializable> ids) {
            int count = 0;
            for (Serializable id : ids) if (rows.remove(id) != null) count++;
            return count;
        }

        @Override public int deleteCountByCriteria(
                ICriteria<Child, ChildCriteria> rawCriteria) {
            ChildCriteria criteria = (ChildCriteria) rawCriteria;
            Long parentId = criteria.getEquals("parentId", Long.class);
            @SuppressWarnings("unchecked")
            Collection<Long> retained = criteria.getNotIn("id", Collection.class);
            List<Long> deleting = rows.values().stream()
                    .filter(child -> Objects.equals(child.getParentId(), parentId))
                    .map(Child::getId)
                    .filter(id -> retained == null || !retained.contains(id))
                    .toList();
            deleting.forEach(rows::remove);
            return deleting.size();
        }
    }

    static final class DetailRepository implements IRepository<Detail, DetailCriteria> {
        private final Map<Long, Detail> rows = new LinkedHashMap<>();
        private int idLookups;
        private int queryCount;

        @Override public boolean add(Detail entity) {
            if (entity.getId() == null) {
                entity.setId(rows.keySet().stream().mapToLong(Long::longValue)
                        .max().orElse(0L) + 1L);
            }
            rows.put(entity.getId(), entity);
            return true;
        }

        @Override public boolean updateById(Detail entity) {
            Detail stored = rows.get(entity.getId());
            if (stored == null) return false;
            stored.setName(entity.getName());
            if (entity.getParentId() != null) stored.setParentId(entity.getParentId());
            return true;
        }

        @Override public int updateCountByCriteria(Detail entity, ICriteria<Detail, DetailCriteria> criteria) {
            return updateById(entity) ? 1 : 0;
        }

        @Override public Detail getEntityById(Serializable id) {
            idLookups++;
            return rows.get(id);
        }

        @Override public Page<Detail> findPageByCriteria(ICriteria<Detail, DetailCriteria> criteria) {
            List<Detail> rows = findByCriteria(criteria);
            return Page.of(rows, 1, 1000, rows.size());
        }

        @Override public List<Detail> findByCriteria(
                ICriteria<Detail, DetailCriteria> criteria) {
            queryCount++;
            Long parentId = ((DetailCriteria) criteria).getEquals("parentId", Long.class);
            return rows.values().stream()
                    .filter(detail -> parentId == null
                            || Objects.equals(detail.getParentId(), parentId))
                    .toList();
        }
    }
}
