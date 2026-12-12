// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.nocode.security;

import org.junit.jupiter.api.Test;
import vip.isass.framework.common.criteria.JoinCondition;
import vip.isass.framework.common.criteria.RelatedCondition;
import vip.isass.framework.common.criteria.WhereCondition;
import vip.isass.framework.common.criteria.impl.type.Condition;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.entity.IIdEntity;
import vip.isass.framework.common.entity.IParentIdEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.security.data.DataReadPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataReadProjectionTest {
    private final DataReadPolicy policy = new DataReadPolicy() {
        @Override
        public List<WhereCondition> conditions(Class<?> entityType) {
            return List.of();
        }

        @Override
        public Set<String> requiredProperties(Class<?> entityType) {
            return Set.of("ownerId");
        }
    };

    @Test
    void internalJoinHidesOnlyItsSupplementalTargetProperties() {
        NodeCriteria target = new NodeCriteria().addReturnFields("label");
        NodeCriteria query = new NodeCriteria().addReturnFields("ownerId", "label")
                .leftJoin(new JoinCondition().setTargetCriteria(target).setResultProperty("joinedChild")
                        .setResultKind(Kind.ONE).setSourceProperty("ownerId")
                        .setCondition(Condition.Compare.EQUAL).setTargetProperty("ownerId"));
        Node owner = new Node();
        Node joined = new Node();
        owner.relatedData().put("joinedChild", Node.class, Kind.ONE, joined);

        DataReadProjection.capture(Node.class, query, policy).hideInternalProperties(List.of(owner));

        assertFalse(HiddenDataFields.contains(owner, "ownerId"));
        assertTrue(HiddenDataFields.contains(joined, "ownerId"));
        assertFalse(HiddenDataFields.contains(joined, "label"));
    }

    @Test
    void explicitLoadUsesItsOwnProjectionNotTheParentProjection() {
        NodeCriteria target = new NodeCriteria().addReturnFields("label");
        NodeCriteria query = new NodeCriteria().addReturnFields("ownerId", "label")
                .loadRelated(RelatedCondition.one("loadedChild", "fixture/node", target,
                        Node::getId, Node::getParentId));
        Node owner = new Node();
        Node loaded = new Node();
        owner.relatedData().put("loadedChild", Node.class, Kind.ONE, loaded);

        DataReadProjection.capture(Node.class, query, policy).hideInternalProperties(owner);
        assertFalse(HiddenDataFields.contains(owner, "ownerId"));
        assertFalse(HiddenDataFields.contains(loaded, "ownerId"));

        DataReadProjection.capture(Node.class, target, policy).hideInternalProperties(loaded);
        assertTrue(HiddenDataFields.contains(loaded, "ownerId"));
    }

    @Test
    void treeProjectionWalksStructuralCyclesAndProtectionVisitsEveryRowOnce() {
        Node parent = new Node();
        Node child = new Node();
        Node extra = new Node();
        parent.children = List.of(child);
        child.parent = parent;
        child.relatedData().put("another", Node.class, Kind.ONE, extra);

        DataReadProjection.capture(Node.class, new NodeCriteria(), policy).hideInternalProperties(parent);
        assertFalse(HiddenDataFields.contains(parent, "ownerId"));
        DataReadProjection.capture(Node.class, new NodeCriteria().addReturnFields("label"), policy)
                .hideInternalProperties(parent);
        assertTrue(HiddenDataFields.contains(parent, "ownerId"));
        assertTrue(HiddenDataFields.contains(child, "ownerId"));
        assertFalse(HiddenDataFields.contains(extra, "ownerId"));

        List<Node> protectedRows = new ArrayList<>();
        DataReadProjection.protectEntities(List.of(parent, child, extra), value -> protectedRows.add((Node) value));
        assertEquals(List.of(extra, child, parent), protectedRows);
    }

    static final class Node implements IIdEntity<Long, Node>, IParentIdEntity<Long, Node> {
        private final transient RelatedData projection = new RelatedData();
        private Long id;
        private Long parentId;
        private Node parent;
        private List<Node> children;

        @Override public RelatedData relatedData() { return projection; }
        @Override public Node randomEntity() { return this; }
        @Override public Long getId() { return id; }
        @Override public void setId(Long id) { this.id = id; }
        @Override public Long getParentId() { return parentId; }
        @Override public void setParentId(Long parentId) { this.parentId = parentId; }
        @Override public Node getParent() { return parent; }
        @Override public void setParent(Node parent) { this.parent = parent; }
        @Override public List<Node> getChildren() { return children; }
        @Override public void setChildren(List<Node> children) { this.children = children; }
    }

    static final class NodeCriteria extends FullTypeCriteria<Node, NodeCriteria> { }
}
