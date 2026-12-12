// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.criteria;

import java.util.List;

import org.junit.jupiter.api.Test;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.support.JsonUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestedRelatedCriteriaTest {

    @Test
    void defersExplicitResourceCriteriaAndPreservesWireBeforeResolution() {
        CriteriaEntityTypes.register(DynamicChildCriteria.class);
        var criteria = JsonUtil.readValue("""
                {"loadRelated":[{"property":"childs","targetResource":"work/dynamicChild",
                  "kind":"MANY","localKey":"id","targetKey":"parentId",
                  "criteria":{"returnFields":["id"]}}]}
                """, DynamicOwnerCriteria.class);
        var request = criteria.getLoadRelated().getFirst();
        assertEquals("work/dynamicChild", request.getTargetResource());
        assertEquals(Kind.MANY, request.getKind());
        assertEquals("id", request.getLocalKey());
        assertEquals("parentId", request.getTargetKey());
        assertNull(request.getCriteria());

        var wire = JsonUtil.DEFAULT_INSTANCE.valueToTree(criteria);
        assertEquals("id", wire.path("loadRelated").path(0).path("criteria").path("returnFields").path(0).asString());
        var copied = criteria.copy().getLoadRelated().getFirst();
        var target = assertInstanceOf(DynamicChildCriteria.class, copied.getCriteriaFor(DynamicChild.class));
        assertEquals(List.of("id"), List.copyOf(target.getReturnFields()));
        assertNull(request.getCriteria());
        assertThrows(IllegalArgumentException.class, () -> copied.getCriteriaFor(DynamicOwner.class));
    }

    @Test
    void rejectsInvalidResourceUnknownKeysAndContradictoryNestedType() {
        CriteriaEntityTypes.register(DynamicChildCriteria.class);
        var criteria = JsonUtil.readValue("""
                {"loadRelated":[{"property":"childs","targetResource":"work/dynamicChild",
                  "kind":"MANY","localKey":"id","targetKey":"ownerId",
                  "criteria":{"entityType":"dynamicOwner"}}]}
                """, DynamicOwnerCriteria.class);
        assertThrows(IllegalArgumentException.class, () -> criteria.getLoadRelated().getFirst().getCriteriaFor(DynamicChild.class));
        assertThrows(RuntimeException.class, () -> JsonUtil.readValue("""
                {"loadRelated":[{"property":"x","targetResource":"service/work/child"}]}
                """, DynamicOwnerCriteria.class));
        assertThrows(RuntimeException.class, () -> JsonUtil.readValue("""
                {"loadRelated":[{"property":"x","targetResource":"work/child","bogus":true}]}
                """, DynamicOwnerCriteria.class));
    }

    @Test
    void rejectsAliasOnlyQueriesAndParsesFilterOnlyJoinFlag() {
        CriteriaEntityTypes.register(DynamicChildCriteria.class);
        assertThrows(RuntimeException.class, () -> JsonUtil.readValue("""
                {"loadRelated":[{"property":"declaredChild","criteria":{"returnFields":["id"]}}]}
                """, DynamicOwnerCriteria.class));
        assertThrows(RuntimeException.class, () -> JsonUtil.readValue("""
                {"loadRelated":[{"property":"child","targetResource":"work/dynamicChild",
                  "localKey":"id","targetKey":"ownerId"}]}
                """, DynamicOwnerCriteria.class));
        var criteria = JsonUtil.readValue("""
                {"joinConditions":[{"joinType":"INNER","filterOnlyFlag":true,"targetCriteria":{"entityType":"dynamicChild"}}]}
                """, DynamicOwnerCriteria.class);
        var wire = JsonUtil.DEFAULT_INSTANCE.valueToTree(criteria);
        assertTrue(criteria.getJoinConditions().getFirst().getFilterOnlyFlag());
        assertTrue(wire.path("joinConditions").path(0).path("filterOnlyFlag").asBoolean());
        assertFalse(JsonUtil.DEFAULT_INSTANCE.valueToTree(new JoinCondition()).has("filterOnlyFlag"));
    }

    @Test
    void javaBuildersRetainTypedCriteriaAndResolveMethodReferences() {
        DynamicChildCriteria nested = new DynamicChildCriteria();
        nested.addReturnField("ownerId");
        var many = RelatedCondition.many("matchedChildren", "work/dynamicChild", nested,
                DynamicOwner::getId, DynamicChild::getOwnerId);
        assertEquals(Kind.MANY, many.getKind());
        assertEquals("id", many.getLocalKey());
        assertEquals("ownerId", many.getTargetKey());
        assertEquals(nested, many.getCriteria());

        var one = RelatedCondition.one("matchedChild", "work/dynamicChild", DynamicChild.class,
                DynamicOwner::getId, DynamicChild::getOwnerId);
        assertEquals(Kind.ONE, one.getKind());
        assertEquals(EmptyCriteria.of(DynamicChild.class), one.getCriteriaFor(DynamicChild.class));
    }

    @Test
    void resolvesExplicitJoinProjectionAndDoesNotInferAliasOrCardinality() {
        CriteriaEntityTypes.register(DynamicChildCriteria.class);
        var request = JsonUtil.readValue("""
                {"joinConditions":[{"joinType":"LEFT","resultProperty":"qualifiedChildren","resultKind":"MANY",
                  "targetResource":"work/dynamicChild","targetCriteria":{"entityType":"dynamicChild"}}]}
                """, DynamicOwnerCriteria.class);
        JoinCondition join = request.getJoinConditions().getFirst();
        var projection = JoinResultPropertyResolver.resolveResult(DynamicOwner.class, join);
        assertEquals(new JoinResultPropertyResolver.Result("qualifiedChildren", DynamicChild.class, Kind.MANY), projection);
        assertEquals("work/dynamicChild", join.getTargetResource());
        assertEquals("MANY", JsonUtil.DEFAULT_INSTANCE.valueToTree(join).path("resultKind").asString());

        assertThrows(IllegalArgumentException.class, () -> JoinResultPropertyResolver.resolveResult(DynamicOwner.class,
                CriteriaCopies.copy(join).setResultProperty("id")));
        assertThrows(IllegalArgumentException.class, () -> JoinResultPropertyResolver.resolveResult(DynamicOwner.class,
                CriteriaCopies.copy(join).setResultProperty(null)));
        assertThrows(IllegalArgumentException.class, () -> JoinResultPropertyResolver.resolveResult(DynamicOwner.class,
                CriteriaCopies.copy(join).setFilterOnlyFlag(true)));
        assertThrows(IllegalArgumentException.class, () -> JoinResultPropertyResolver.resolveResult(DynamicOwner.class,
                CriteriaCopies.copy(join).setResultKind(null)));
        assertEquals(projection, JoinResultPropertyResolver.resolveResult(DynamicOwner.class,
                CriteriaCopies.copy(join).setTargetResource(null)));
    }

    static class DynamicOwner implements IEntity<DynamicOwner> {
        private final Long id = 1L;
        public Long getId() { return id; }
        @Override public DynamicOwner randomEntity() { return this; }
    }

    static class DynamicChild implements IEntity<DynamicChild> {
        private final Long ownerId = 1L;
        public Long getOwnerId() { return ownerId; }
        @Override public DynamicChild randomEntity() { return this; }
    }

    static class DynamicOwnerCriteria extends FullTypeCriteria<DynamicOwner, DynamicOwnerCriteria> { }
    static class DynamicChildCriteria extends FullTypeCriteria<DynamicChild, DynamicChildCriteria> { }
}
