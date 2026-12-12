// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.nocode.lifecycle;

import vip.isass.framework.common.entity.EntityAssociation;
import vip.isass.framework.common.entity.IEntity;

import java.util.List;

/** Receives lifecycle callbacks around the canonical NoCode {@code superCud} execution. */
public interface CrudWriteLifecycleListener {

    default boolean supports(CrudWriteLifecycleContext<?, ?, ?> context) {
        return true;
    }

    /** Pure, trusted rules from the owning write lifecycle, before request binding and authorization. */
    default List<EntityAssociation> writeAssociations(Class<?> sourceType) {
        return List.of();
    }

    /** Recheck a cascade root under its row lock, before any selected child is deleted. */
    default void validateLockedDelete(IEntity<?> entity) {
    }

    /** Runs inside the write transaction before repository changes. */
    default void beforeExecute(CrudWriteLifecycleContext<?, ?, ?> context) {
    }

    /** Runs inside the write transaction after repository changes and before commit. */
    default void afterExecute(CrudWriteLifecycleContext<?, ?, ?> context) {
    }

    /** Runs only after the surrounding transaction has committed successfully. */
    default void afterCommit(CrudWriteLifecycleContext<?, ?, ?> context) {
    }

    /** Runs after rollback; {@code error} may be {@code null} for rollback-only transactions. */
    default void afterRollback(CrudWriteLifecycleContext<?, ?, ?> context, Throwable error) {
    }
}
