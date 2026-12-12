// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.nocode.query;

import org.junit.jupiter.api.Test;
import vip.isass.framework.common.criteria.RelatedCondition;
import vip.isass.framework.common.criteria.impl.type.FullTypeCriteria;
import vip.isass.framework.common.entity.IEntity;
import vip.isass.framework.common.entity.RelatedData;
import vip.isass.framework.common.page.Page;
import vip.isass.framework.common.support.JsonUtil;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RelatedResponseTest {
    @Test
    void restoresOnlyTypedRequestedResponseAliasesWithoutMarkingThemAsWriteInput() {
        Criteria query = new Criteria()
                .loadRelated(RelatedCondition.many("activeChildren", "example/item", Row.class, Row::getId, Row::getId))
                .loadRelated(RelatedCondition.one("missingChild", "example/item", Row.class, Row::getId, Row::getId));
        Row root = new Row();
        RelatedResponse.restore(query, Page.of(List.of(root), 1, 20, 30), JsonUtil.readTree("""
                {"records":[{"id":"1","activeChildren":[{"id":"9007199254740993"}],
                  "missingChild":null,"unrequested":[{"id":"15"}]}]}
                """));
        assertThat(root.relatedMany("activeChildren", Row.class)).extracting(Row::getId)
                .containsExactly(9007199254740993L);
        assertThat(root.hasRelated("missingChild")).isTrue();
        assertThat(root.relatedOne("missingChild", Row.class)).isNull();
        assertThat(root.hasRelated("unrequested")).isFalse();
        assertThat(root.presentProperties()).isEmpty();
    }

    @Test
    void absentProjectionStaysAbsentAndWrongValueShapeFailsClosed() {
        Criteria query = new Criteria()
                .loadRelated(RelatedCondition.many("childrenRows", "example/item", Row.class, Row::getId, Row::getId));
        Row root = new Row();
        var page = Page.of(List.of(root), 1, 20, 1);
        RelatedResponse.restore(query, page, JsonUtil.readTree("{\"records\":[{}]}"));
        assertThat(root.hasRelated("childrenRows")).isFalse();
        assertThatThrownBy(() -> RelatedResponse.restore(query, page,
                JsonUtil.readTree("{\"records\":[{\"childrenRows\":{\"id\":1}}]}")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("必须为数组");
    }

    public static final class Row implements IEntity<Row> {
        private final transient RelatedData projections = new RelatedData();
        private Long id;
        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        @Override public RelatedData relatedData() { return projections; }
        @Override public Row randomEntity() { return this; }
    }

    static final class Criteria extends FullTypeCriteria<Row, Criteria> { }
}
