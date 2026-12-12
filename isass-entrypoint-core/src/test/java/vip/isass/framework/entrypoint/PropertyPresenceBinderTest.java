// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.entrypoint;

import org.junit.jupiter.api.Test;
import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.support.JsonUtil;
import vip.isass.framework.common.support.presence.PropertyPresenceAware;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PropertyPresenceBinderTest {

    private static final EntityAssociation VARIANTS = EntityAssociation.many("variants", Entry.class, "id", "rootId").writable();
    private static final EntityAssociation COVER = EntityAssociation.one("cover", Entry.class, "id", "coverId").writable();

    @Test
    void bindsNestedObjectsAndCollectionsWithoutTreatingMissingFieldsAsPresent() {
        Payload child = new Payload();
        Payload root = new Payload();
        root.setChildren(List.of(child));

        PropertyPresenceBinder.bind(root, Map.of(
                "name", nullValue(),
                "children", List.of(Map.of("description", "value"))));

        assertTrue(root.isPropertyPresent("name"));
        assertTrue(root.isPropertyPresent("children"));
        assertFalse(root.isPropertyPresent("description"));
        assertTrue(child.isPropertyPresent("description"));
        assertFalse(child.isPropertyPresent("name"));

        @SuppressWarnings("unchecked")
        Map<String, Object> projected = (Map<String, Object>) PropertyPresenceBinder.project(root, Map.of(
                "name", nullValue(),
                "description", "must-be-removed",
                "children", List.of(Map.of("name", "must-be-removed", "description", "value"))));
        assertTrue(projected.containsKey("name"));
        assertFalse(projected.containsKey("description"));
        @SuppressWarnings("unchecked")
        Map<String, Object> projectedChild = (Map<String, Object>) ((List<?>) projected.get("children")).getFirst();
        assertTrue(projectedChild.containsKey("description"));
        assertFalse(projectedChild.containsKey("name"));
    }

    @Test
    void traversesRecordComponentsWhenBindingAndProjectingNestedEntities() {
        Payload payload = new Payload();
        Envelope envelope = new Envelope(List.of(new Item(payload)));

        PropertyPresenceBinder.bind(envelope, Map.of(
                "items", List.of(Map.of("entity", Map.of("name", "value")))));

        assertTrue(payload.isPropertyPresent("name"));
        assertFalse(payload.isPropertyPresent("description"));

        @SuppressWarnings("unchecked")
        Map<String, Object> projected = (Map<String, Object>) PropertyPresenceBinder.project(envelope, Map.of(
                "items", List.of(Map.of("entity", Map.of(
                        "name", "value",
                        "description", "must-be-removed")))));
        @SuppressWarnings("unchecked")
        Map<String, Object> item = (Map<String, Object>) ((List<?>) projected.get("items")).getFirst();
        @SuppressWarnings("unchecked")
        Map<String, Object> entity = (Map<String, Object>) item.get("entity");
        assertTrue(entity.containsKey("name"));
        assertFalse(entity.containsKey("description"));
    }

    @Test
    void matchesMapEntriesByTheirSerializedKey() {
        Payload payload = new Payload();
        Map<Long, Payload> values = new TreeMap<>();
        values.put(123L, payload);

        PropertyPresenceBinder.bind(values, Map.of(
                "123", Map.of("name", "value")));

        assertTrue(payload.isPropertyPresent("name"));
        assertFalse(payload.isPropertyPresent("description"));

        @SuppressWarnings("unchecked")
        Map<String, Object> projected = (Map<String, Object>) PropertyPresenceBinder.project(values, Map.of(
                "123", Map.of("name", "value", "description", "must-be-removed")));
        @SuppressWarnings("unchecked")
        Map<String, Object> projectedPayload = (Map<String, Object>) projected.get("123");
        assertTrue(projectedPayload.containsKey("name"));
        assertFalse(projectedPayload.containsKey("description"));
    }

    @Test
    void forwardsExplicitFieldsWithoutDependingOnValueOrigin() {
        var submitted = JsonUtil.readValue("""
                {"variants":[{"name":"default"}],"cover":null,"unregistered":[{"name":"ignored"}],"metadata":{"items":["plain JSON"]}}
                """, Object.class);
        var root = JsonUtil.convertValue(submitted, Entry.class);
        PropertyPresenceBinder.bind(root, submitted);
        assertEquals(Map.of("items", List.of("plain JSON")), root.getMetadata());
        assertFalse(root.relatedData().unbound().containsKey("metadata"));
        assertTrue(root.relatedData().unbound().containsKey("variants"));
        assertTrue(root.relatedData().unbound().containsKey("cover"));
        assertTrue(root.relatedData().isUnbound("cover"));
        PropertyPresenceBinder.claimAssociation(root, VARIANTS);
        PropertyPresenceBinder.claimAssociation(root, COVER);
        assertEquals(List.of("unregistered"), List.copyOf(root.relatedData().unbound().keySet()));
        var variant = root.relatedData().many("variants", Entry.class).getFirst();
        assertEquals("default", variant.getName());
        assertTrue(variant.isPropertyPresent("name"));
        assertTrue(root.relatedData().has("cover"));
        assertNull(root.relatedData().value("cover"));
        assertTrue(root.relatedData().isUnbound("unregistered"));
        assertTrue(root.hasRelated("variants"));
        assertFalse(root.relatedData().isUnbound("variants"));
        root.relatedData().put("searchedOnly", Entry.class, EntityAssociation.Kind.MANY, List.of(variant));

        Object projected = PropertyPresenceBinder.project(root, JsonUtil.convertValue(root, Object.class));
        var encoded = JsonUtil.valueToTree(projected);
        assertEquals("default", encoded.path("variants").path(0).path("name").asString());
        assertTrue(encoded.has("cover"));
        assertTrue(encoded.path("cover").isNull());
        assertTrue(encoded.has("metadata"));
        assertFalse(encoded.has("searchedOnly"));
        assertTrue(encoded.has("unregistered")); // A remote owning service must reject it rather than silently dropping it.
    }

    @Test
    void keepsOmittedNullAndEmptyAndRejectsWrongWireShape() {
        var root = new Entry();
        PropertyPresenceBinder.bind(root, Map.of("variants", List.of()));
        PropertyPresenceBinder.claimAssociation(root, COVER);
        PropertyPresenceBinder.claimAssociation(root, VARIANTS);
        assertFalse(root.relatedData().has("cover"));
        assertTrue(root.relatedData().has("variants"));
        assertEquals(List.of(), root.relatedData().value("variants"));
        var wrong = new Entry();
        PropertyPresenceBinder.bind(wrong, Map.of("variants", Map.of("name", "wrong shape")));
        assertThrows(IllegalArgumentException.class, () -> PropertyPresenceBinder.claimAssociation(wrong, VARIANTS));
    }

    @Test
    void rejectsWritingNamedReadOnlyRelationEvenAsExplicitNull() {
        var node = new LinkedHashMap<String, Object>();
        node.put("readOnlyCover", null);
        var entry = new Entry();
        PropertyPresenceBinder.bind(entry, node);
        var readOnly = EntityAssociation.one("readOnlyCover", Entry.class, "id", "coverId");
        assertThrows(IllegalArgumentException.class, () -> PropertyPresenceBinder.claimAssociation(entry, readOnly));
        assertTrue(entry.relatedData().isUnbound("readOnlyCover"));
    }

    public static final class Entry implements IEntity<Entry> {
        private final transient RelatedData values = new RelatedData();
        private String name;
        private Map<String, Object> metadata;
        public String getName() { return name; }
        public void setName(String value) { name = value; }
        public Map<String, Object> getMetadata() { return metadata; }
        public void setMetadata(Map<String, Object> value) { metadata = value; }
        @Override public RelatedData relatedData() { return values; }
        @Override public Entry randomEntity() { return this; }
    }

    private Object nullValue() {
        return new Object();
    }

    static final class Payload implements PropertyPresenceAware {
        private String name;
        private String description;
        private List<Payload> children;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public List<Payload> getChildren() { return children; }
        public void setChildren(List<Payload> children) { this.children = children; }
    }

    private record Envelope(List<Item> items) {
    }

    private record Item(Payload entity) {
    }
}
