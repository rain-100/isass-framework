// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.criteria;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import vip.isass.framework.common.entity.EntityAssociation.Kind;

@Getter
public class JoinCondition extends BaseCondition<JoinCondition> {
    private JoinType joinType;
    private String resultProperty;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Kind resultKind;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String targetResource;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private Boolean filterOnlyFlag = false;

    public JoinCondition setJoinType(JoinType value) { joinType = value; return this; }
    public JoinCondition setResultProperty(String value) { resultProperty = value; return this; }
    public JoinCondition setResultKind(Kind value) { resultKind = value; return this; }
    public JoinCondition setTargetResource(String value) { targetResource = RelatedCondition.requireTargetResource(value); return this; }
    public JoinCondition setFilterOnlyFlag(Boolean value) { filterOnlyFlag = Boolean.TRUE.equals(value); return this; }
}
