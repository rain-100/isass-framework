// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.common.entity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Trusted NoCode lifecycle write rule; only {@link #writable()} accepts nested writes.
 * Query result aliases do not obtain write authority from this type.
 */
public record EntityAssociation(
        String property,
        Kind kind,
        Class<? extends IEntity<?>> targetType,
        String localField,
        String targetField,
        boolean cascadeDelete,
        Map<String, String> fixedValues,
        boolean nestedWrite
) {

    public EntityAssociation {
        fixedValues = fixedValues == null ? Map.of() : Map.copyOf(fixedValues);
    }

    public EntityAssociation(String property, Kind kind, Class<? extends IEntity<?>> targetType,
                             String localField, String targetField, boolean cascadeDelete) {
        this(property, kind, targetType, localField, targetField, cascadeDelete, Map.of(), false);
    }

    public EntityAssociation writable() {
        return new EntityAssociation(property, kind, targetType, localField, targetField,
                cascadeDelete, fixedValues, true);
    }

    public EntityAssociation where(String field, String value) {
        Map<String, String> conditions = new LinkedHashMap<>(fixedValues);
        conditions.put(field, value);
        return new EntityAssociation(property, kind, targetType, localField, targetField,
                cascadeDelete, conditions, nestedWrite);
    }

    public enum Kind {
        ONE,
        MANY
    }

    public static EntityAssociation one(
            String property,
            Class<? extends IEntity<?>> targetType,
            String localField,
            String targetField
    ) {
        return one(property, targetType, localField, targetField, false);
    }

    public static EntityAssociation one(String property, Class<? extends IEntity<?>> targetType,
                                        String localField, String targetField, boolean cascadeDelete) {
        return new EntityAssociation(property, Kind.ONE, targetType, localField, targetField, cascadeDelete);
    }

    public static EntityAssociation many(
            String property,
            Class<? extends IEntity<?>> targetType,
            String localField,
            String targetField
    ) {
        return many(property, targetType, localField, targetField, false);
    }

    public static EntityAssociation many(String property, Class<? extends IEntity<?>> targetType,
                                         String localField, String targetField, boolean cascadeDelete) {
        return new EntityAssociation(property, Kind.MANY, targetType, localField, targetField, cascadeDelete);
    }
}
