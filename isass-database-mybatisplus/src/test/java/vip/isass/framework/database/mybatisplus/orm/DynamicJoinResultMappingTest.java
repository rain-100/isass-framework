// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.database.mybatisplus.orm;

import com.github.yulichang.interceptor.MPJInterceptor;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.resultset.DefaultResultSetHandler;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ResultMap;
import org.apache.ibatis.mapping.ResultMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import vip.isass.framework.common.criteria.JoinCondition;
import vip.isass.framework.common.criteria.impl.type.Condition;
import vip.isass.framework.common.entity.EntityAssociation.Kind;
import vip.isass.framework.database.mybatisplus.orm.MybatisPlusExistsTest.Probe;
import vip.isass.framework.database.mybatisplus.orm.MybatisPlusExistsTest.ProbeCriteria;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Plain JDBC rows exercise MyBatis's typed nested result mappings without a database. */
class DynamicJoinResultMappingTest {
    @BeforeAll
    static void initializeMetadata() {
        MybatisPlusExistsTest.initializeMetadata();
    }

    @Test
    void nestedMappingCanStoreExplicitOneAndManyWithoutPerAliasFields() throws SQLException {
        JoinCondition many = new JoinCondition().setTargetCriteria(new ProbeCriteria().setReturnField("id"))
                .setSourceProperty("label").setCondition(Condition.Compare.EQUAL).setTargetProperty("label")
                .setResultProperty("linkedLabels").setResultKind(Kind.MANY);
        MpjWrapper<?> wrapper = wrapper(new ProbeCriteria().leftJoin(many).leftJoin(join("one", Kind.ONE)));
        Configuration cfg = new Configuration();
        StaticSqlSource sql = new StaticSqlSource(cfg, "SELECT 1");
        MappedStatement base = new MappedStatement.Builder(cfg, "nestedProjectionFixture", sql, SqlCommandType.SELECT).build();
        MappedStatement mapped = new MPJInterceptor().getMappedStatement(base, Probe.class, wrapper, Map.of());
        ResultMap rootMap = mapped.getResultMaps().getFirst();
        List<String> columns = List.of(rootMap.getIdResultMappings().getFirst().getColumn(),
                childIdColumn(cfg, rootMap, "branch0"), childIdColumn(cfg, rootMap, "branch1"));
        assertEquals(3, columns.stream().distinct().count());
        DefaultResultSetHandler handler = new DefaultResultSetHandler(mock(Executor.class), mapped, null,
                null, mapped.getBoundSql(null), RowBounds.DEFAULT);
        try (CachedRowSet rows = RowSetProvider.newFactory().createCachedRowSet()) {
            RowSetMetaDataImpl metadata = new RowSetMetaDataImpl();
            metadata.setColumnCount(3);
            for (int i = 1; i <= 3; i++) {
                String name = columns.get(i - 1);
                metadata.setColumnName(i, name);
                metadata.setColumnLabel(i, name);
                metadata.setColumnType(i, Types.BIGINT);
            }
            rows.setMetaData(metadata);
            row(rows, 2L, null, null);
            row(rows, 1L, 20L, 30L);
            row(rows, 1L, 10L, 30L);
            rows.beforeFirst();
            Statement statement = mock(Statement.class);
            ResultSet jdbc = mock(ResultSet.class, delegatesTo(rows));
            doReturn(false).when(jdbc).isClosed();
            when(statement.getResultSet()).thenReturn(jdbc);
            when(statement.getUpdateCount()).thenReturn(-1);
            List<Probe> result = handler.<Object>handleResultSets(statement).stream().map(Probe.class::cast).toList();
            wrapper.materializeJoinResults(result);
            assertEquals(2, result.size());
            Probe first = result.getFirst();
            assertEquals(1L, first.getId());
            assertEquals(30L, first.relatedOne("one", Probe.class).getId());
            assertEquals(List.of(10L, 20L), first.relatedMany("linkedLabels", Probe.class).stream().map(Probe::getId).toList());
            assertEquals(Map.of(), first.getRelatedResultSlots());
            Probe second = result.getLast();
            assertEquals(2L, second.getId());
            assertEquals(List.of(), second.relatedMany("linkedLabels", Probe.class));
            assertNull(second.relatedOne("one", Probe.class));
            assertEquals(Map.of(), second.getRelatedResultSlots());
        }
    }

    @Test
    void aDynamicOneRejectsMoreThanOneDistinctJoinResult() {
        MpjWrapper<?> wrapper = wrapper(new ProbeCriteria().leftJoin(join("one", Kind.ONE)));
        Probe first = new Probe();
        Probe second = new Probe();
        first.setId(1L);
        second.setId(2L);
        Probe root = new Probe();
        root.getRelatedResultSlots().put("branch0", List.of(first, second));
        assertThrows(IllegalStateException.class, () -> wrapper.materializeJoinResults(List.of(root)));
    }

    private static MpjWrapper<?> wrapper(ProbeCriteria criteria) {
        return assertInstanceOf(MpjWrapper.class, WrapperUtil.getQueryWrapper(criteria.setReturnField("id")));
    }

    private static JoinCondition join(String alias, Kind kind) {
        return new JoinCondition().setTargetCriteria(new ProbeCriteria().setReturnField("id"))
                .setSourceProperty("id").setCondition(Condition.Compare.EQUAL).setTargetProperty("id")
                .setTargetResource("fixture/probe").setResultProperty(alias).setResultKind(kind);
    }

    private static String childIdColumn(Configuration cfg, ResultMap parent, String alias) {
        ResultMapping association = parent.getResultMappings().stream()
                .filter(mapping -> ("relatedResultSlots." + alias).equals(mapping.getProperty())).findFirst().orElseThrow();
        return cfg.getResultMap(association.getNestedResultMapId()).getIdResultMappings().getFirst().getColumn();
    }

    private static void row(CachedRowSet rows, long root, Long child, Long detail) throws SQLException {
        rows.moveToInsertRow();
        rows.updateLong(1, root);
        if (child == null) rows.updateNull(2); else rows.updateLong(2, child);
        if (detail == null) rows.updateNull(3); else rows.updateLong(3, detail);
        rows.insertRow();
        rows.moveToCurrentRow();
    }

}
