// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.Test;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.common.support.JsonUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelatedDataTest {

    @Test
    void resolvesTypedResultsAndRejectsWrongShapesAndAmbiguousAliases() {
        Owner entity = new Owner();
        Item child = new Item();

        assertNull(entity.relatedOne(Item.class));
        assertTrue(entity.relatedMany(Item.class).isEmpty());
        assertFalse(entity.hasRelated("item"));

        entity.relatedData().put("item", Item.class, Kind.ONE, null);
        assertNull(entity.relatedOne(Item.class));
        assertTrue(entity.hasRelated("item"));
        entity.relatedData().put("item", Item.class, Kind.ONE, child);
        assertSame(child, entity.relatedOne(Item.class));

        var children = new ArrayList<>(List.of(child));
        entity.relatedData().put("items", Item.class, Kind.MANY, children);
        children.clear();
        assertEquals(List.of(child), entity.relatedMany(Item.class));
        assertThrows(UnsupportedOperationException.class, () -> entity.relatedMany(Item.class).clear());

        entity.relatedData().put("otherItem", Item.class, Kind.ONE, null);
        assertThrows(IllegalArgumentException.class, () -> entity.relatedOne(Item.class));
        assertSame(child, entity.relatedOne("item", Item.class));
        assertEquals(List.of(child), entity.relatedMany("items", Item.class));
        assertThrows(IllegalArgumentException.class, () -> entity.relatedOne("items", Item.class));
        assertThrows(IllegalArgumentException.class, () -> entity.relatedOne("item", Owner.class));
        assertThrows(IllegalArgumentException.class, () -> entity.relatedData().put("items", Item.class, Kind.ONE, child));
        assertThrows(IllegalArgumentException.class, () -> entity.relatedData().put("bad", Item.class, Kind.MANY, List.of(entity)));
        assertThrows(IllegalStateException.class, () -> child.relatedData().put("owner", Owner.class, Kind.ONE, entity));
    }

    @Test
    void projectsOnlyVisibleRuntimeAliasesAndCannotDeserializeThemIntoStorage() throws Exception {
        Owner entity = new Owner();
        Item child = new Item();
        child.setName("private");
        HiddenDataFields.mark(child, "name");
        entity.relatedData().put("item", Item.class, Kind.ONE, child);
        entity.relatedData().put("emptyItem", Item.class, Kind.ONE, null);
        entity.relatedData().put("emptyItems", Item.class, Kind.MANY, List.of());
        entity.relatedData().put("hiddenItem", Item.class, Kind.ONE, child);
        HiddenDataFields.mark(entity, "hiddenItem");
        entity.getRelatedResultSlots().put("draftOnly", List.of(child));

        var tree = JsonUtil.DEFAULT_INSTANCE.valueToTree(entity);
        assertTrue(tree.path("item").isObject());
        assertFalse(tree.path("item").has("name"));
        assertTrue(tree.has("emptyItem"));
        assertTrue(tree.path("emptyItem").isNull());
        assertTrue(tree.path("emptyItems").isArray());
        assertFalse(tree.has("hiddenItem"));
        assertFalse(tree.has("unrequested"));
        assertFalse(tree.has("relatedValues"));
        assertFalse(tree.has("relatedResultSlots"));
        assertFalse(tree.has("draftOnly"));
        var nonNullBeans = JsonUtil.NOT_NULL_INSTANCE.valueToTree(entity);
        assertFalse(nonNullBeans.has("name"));
        assertTrue(nonNullBeans.path("emptyItem").isNull());

        var legacy = JsonUtil.LEGACY_MAPPER.readTree(JsonUtil.LEGACY_MAPPER.writeValueAsString(entity));
        assertTrue(legacy.path("item").isObject());
        assertFalse(legacy.path("item").has("name"));
        assertTrue(legacy.path("emptyItems").isArray());
        assertTrue(legacy.path("emptyItem").isNull());
        assertFalse(legacy.has("hiddenItem"));

        Owner decoded = JsonUtil.readValue("""
                {"name":"ok","item":{"name":"injected"},"relatedValues":{},"relatedInputs":{},"relatedResultSlots":{"forged":7}}
                """, Owner.class);
        assertEquals("ok", decoded.getName());
        assertFalse(decoded.hasRelated("item"));
        assertFalse(decoded.hasRelated("relatedValues"));
        assertTrue(decoded.getRelatedResultSlots().isEmpty());
        assertTrue(decoded.relatedData().aliases().isEmpty());
    }

    @Test
    void checksRealPropertiesAndWireAliasesWithoutRequiringRegistration() {
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireAvailableAlias(Owner.class, "name"));
        RelatedData.requireAvailableAlias(Owner.class, "selectedItem");
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireAvailableAlias(Owner.class, "declaredBean"));
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireAvailableAlias(Owner.class, "wireField"));
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireValidAlias("__proto__"));
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireValidAlias("constructor"));
        assertThrows(IllegalArgumentException.class, () -> RelatedData.requireValidAlias("item.name"));
    }

    @Test
    void projectsAnUnregisteredAliasUsingExplicitTypeAndCardinality() {
        Owner entity = new Owner();
        Item child = new Item();
        child.setName("child");
        entity.relatedData().put("selectedItem", Item.class, Kind.ONE, child);
        assertSame(child, entity.relatedOne("selectedItem", Item.class));
        assertEquals("child", JsonUtil.DEFAULT_INSTANCE.valueToTree(entity).path("selectedItem").path("name").asString());
        assertThrows(IllegalArgumentException.class, () -> entity.relatedData().put("selectedItem", Item.class, Kind.ONE, entity));
        assertThrows(IllegalArgumentException.class, () -> entity.relatedData().put("selectedItem", Item.class, Kind.MANY, List.of(child)));
    }

    @Test
    void resolvesRawValuesInPlaceAndKeepsExplicitNullAndEmpty() {
        Owner owner = new Owner();
        Item child = new Item();
        var submitted = owner.relatedData();
        assertFalse(submitted.has("declaredItem"));
        submitted.capture("declaredItems", List.of(Map.of("name", "pending")));
        submitted.capture("rawOnly", Map.of("name", "hidden until decoded"));
        assertTrue(submitted.has("declaredItems"));
        assertTrue(submitted.isUnbound("declaredItems"));
        assertEquals(List.of(Map.of("name", "pending")), submitted.value("declaredItems"));
        submitted.put("declaredItem", null);
        assertTrue(submitted.has("declaredItem"));
        assertNull(submitted.value("declaredItem"));
        assertTrue(submitted.aliases().contains("declaredItem"));

        var repeated = new ArrayList<>(List.of(child));
        submitted.put("declaredItems", Item.class, Kind.MANY, repeated);
        repeated.clear();
        assertFalse(submitted.isUnbound("declaredItems"));
        assertEquals(List.of(child), submitted.value("declaredItems"));
        assertThrows(IllegalArgumentException.class, () -> submitted.put("invalidList", List.of("not an entity")));
        assertThrows(IllegalArgumentException.class, () -> submitted.put("invalidObject", Map.of()));
        assertThrows(IllegalStateException.class, () -> child.relatedData().put("declaredItem", child));

        var tree = JsonUtil.DEFAULT_INSTANCE.valueToTree(owner);
        assertTrue(tree.path("declaredItem").isNull());
        assertTrue(tree.path("declaredItems").isArray());
        assertFalse(tree.has("relatedData"));
        assertFalse(tree.has("rawOnly"));
        assertTrue(owner.hasRelated("declaredItems"));
    }

    static class Owner implements IEntity<Owner> {
        private final transient RelatedData related = new RelatedData();
        private String name;

        public String getName() { return name; }
        public void setName(String value) { name = value; }
        private Item declaredBean;

        @JsonProperty("wireField") public String getOtherName() { return name; }
        public Item getDeclaredBean() { return declaredBean; }
        @Override public RelatedData relatedData() { return related; }
        @Override public Owner randomEntity() { return this; }
    }

    static class Item implements IEntity<Item> {
        private String name;

        public String getName() { return name; }
        public void setName(String value) { name = value; }
        @Override public Item randomEntity() { return this; }
    }
}
