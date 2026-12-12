// SPDX-License-Identifier: LGPL-3.0-only

package vip.isass.framework.common.entity;

import cn.hutool.core.util.RandomUtil;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import vip.isass.framework.common.serialization.HiddenDataFields;
import vip.isass.framework.common.support.LocalDateTimeUtil;
import vip.isass.framework.common.support.SystemClock;
import vip.isass.framework.common.support.presence.PropertyPresenceAware;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * @author Rain
 */
public interface IEntity<E extends IEntity<E>> extends Serializable, PropertyPresenceAware {

    long serialVersionUID = 1L;

    /**
     * 数据库表名。非空时直接使用，为空时由框架按规则拼接。
     * 例如不规则命名：{@code override tableName() { return "t_app_icon"; }}
     */
    default String tableName() {
        return "";
    }

    /** One non-persistent association Map, shared by the query and write contracts. */
    @JsonIgnore
    default RelatedData relatedData() {
        return RelatedData.empty();
    }

    /** Explicit Java-side association input for a declared nested write; never reads a query result. */
    default void submitRelated(String alias, Object value) {
        relatedData().put(alias, value);
        markPresentProperty(alias);
    }

    /** Internal ORM bean target for typed join rows; not a wire property. */
    @JsonIgnore
    default Map<String, Object> getRelatedResultSlots() {
        RelatedData related = relatedData();
        return related == RelatedData.empty() ? Map.of() : related.joinResultSlots();
    }

    default boolean hasRelated(String alias) {
        return relatedData().has(alias);
    }

    default <T extends IEntity<?>> T relatedOne(Class<T> targetType) {
        return relatedData().one(targetType);
    }

    default <T extends IEntity<?>> T relatedOne(String alias, Class<T> targetType) {
        return relatedData().one(alias, targetType);
    }

    default <T extends IEntity<?>> List<T> relatedMany(Class<T> targetType) {
        return relatedData().many(targetType);
    }

    default <T extends IEntity<?>> List<T> relatedMany(String alias, Class<T> targetType) {
        return relatedData().many(alias, targetType);
    }

    /** Flatten only assembled, visible aliases; there is intentionally no matching JSON setter. */
    @JsonAnyGetter
    @JsonInclude(content = JsonInclude.Include.ALWAYS)
    default Map<String, Object> relatedJsonProperties() {
        RelatedData related = relatedData();
        if (related.aliases().isEmpty()) {
            return Map.of();
        }
        Map<String, Object> visible = new LinkedHashMap<>();
        for (String alias : related.aliases()) {
            if (related.isUnbound(alias) || isPropertyPresent(alias) && RelatedData.isBeanProperty(getClass(), alias)) continue;
            related.validateForOutput(getClass(), alias);
            if (!HiddenDataFields.contains(this, alias)) {
                visible.put(alias, related.value(alias));
            }
        }
        return visible;
    }

    default String randomString() {
        return RandomUtil.randomString(6);
    }

    default Byte randomByte() {
        return (byte) RandomUtil.randomInt(Byte.MAX_VALUE);
    }

    default Boolean randomBoolean() {
        return RandomUtil.randomBoolean();
    }

    default Integer randomInteger() {
        return RandomUtil.randomInt();
    }

    default Long randomLong() {
        return RandomUtil.randomLong();
    }

    default Float randomFloat() {
        return ThreadLocalRandom.current().nextFloat();
    }

    default Double randomDouble() {
        return RandomUtil.randomDouble();
    }

    default BigDecimal randomBigDecimal() {
        return RandomUtil.randomBigDecimal(BigDecimal.TEN);
    }

    default LocalDateTime randomLocalDateTime() {
        return LocalDateTimeUtil.now();
    }

    default LocalDate randomLocalDate() {
        return LocalDateTimeUtil.nowLocalDate();
    }

    default LocalTime randomLocalTime() {
        return LocalDateTimeUtil.nowLocalTime();
    }

    default Long randomLongTimestamp() {
        return SystemClock.now() - randomInteger();
    }

    /**
     * 生成随机的entity
     * 所有字段都随机赋值
     */
    E randomEntity();

}
