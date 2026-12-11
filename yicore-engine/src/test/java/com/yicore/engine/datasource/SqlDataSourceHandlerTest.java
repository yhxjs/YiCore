/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SqlDataSourceHandlerTest {
    @Test
    void listRejectsRowsBeyondConfiguredLimit() throws Exception {
        QueryFixture fixture = new QueryFixture(1, 2, 3);

        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                () -> fixture.handler.fetch(
                        "{\"sql\":\"select value from t\",\"maxRows\":2}", Map.of(), 5_000));

        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertFalse(failure.retryable());
        verify(fixture.statement).setMaxRows(3);
        verify(fixture.rows, times(3)).next();
    }

    @Test
    void listReturnsRowsAtLimitAndDefaultIsBounded() throws Exception {
        QueryFixture bounded = new QueryFixture(1, 2);
        assertEquals(List.of(Map.of("value", 1), Map.of("value", 2)),
                bounded.handler.fetch("{\"sql\":\"select value from t\",\"maxRows\":2}", Map.of(), 5_000));
        verify(bounded.statement).setMaxRows(3);

        QueryFixture defaults = new QueryFixture(1);
        defaults.handler.fetch("{\"sql\":\"select value from t\"}", Map.of(), 5_000);
        verify(defaults.statement).setMaxRows(1_001);
    }

    @Test
    void rowLimitMustBeWithinHardCap() {
        SqlDataSourceHandler handler = new SqlDataSourceHandler(
                new ObjectMapper(), mock(JdbcTemplate.class));

        for (String value : List.of("0", "1001", "1.5", "\"2\"")) {
            ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                    () -> handler.fetch(
                            "{\"sql\":\"select value from t\",\"maxRows\":" + value + "}",
                            Map.of(), 5_000));
            assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        }
    }

    private static final class QueryFixture {
        private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        private final PreparedStatement statement = mock(PreparedStatement.class);
        private final ResultSet rows = mock(ResultSet.class);
        private final SqlDataSourceHandler handler = new SqlDataSourceHandler(new ObjectMapper(), jdbc);

        private QueryFixture(Object... values) throws Exception {
            ResultSetMetaData metadata = mock(ResultSetMetaData.class);
            when(rows.getMetaData()).thenReturn(metadata);
            when(metadata.getColumnCount()).thenReturn(1);
            when(metadata.getColumnLabel(1)).thenReturn("value");
            AtomicInteger index = new AtomicInteger(-1);
            when(rows.next()).thenAnswer(invocation -> index.incrementAndGet() < values.length);
            when(rows.getObject(1)).thenAnswer(invocation -> values[index.get()]);
            when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                    any(ResultSetExtractor.class))).thenAnswer(invocation -> {
                PreparedStatementSetter setter = invocation.getArgument(1);
                setter.setValues(statement);
                ResultSetExtractor<?> extractor = invocation.getArgument(2);
                return extractor.extractData(rows);
            });
        }
    }

    @Test
    void duplicateLabelsAreRejectedEvenForEmptyResults() throws Exception {
        for (String second : List.of("id", "ID")) {
            for (boolean hasRow : List.of(false, true)) {
                var failure = assertThrows(ComponentProcessingFailure.class,
                        () -> handler("id", second, hasRow).fetch("{\"sql\":\"select 1\"}", Map.of(), 1000));
                assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
                assertFalse(failure.retryable());
                assertEquals("SQL result column labels must be unique; use explicit AS aliases", failure.getCause().getMessage());
            }
        }
    }

    @Test
    void uniqueAliasesKeepBothValuesAndEmptyRowsRemainEmpty() throws Exception {
        assertEquals(List.of(Map.of("source_id", 1, "target_id", 2)),
                handler("source_id", "target_id", true).fetch("{\"sql\":\"select 1\"}", Map.of(), 1000));
        assertEquals(List.of(), handler("source_id", "target_id", false).fetch("{\"sql\":\"select 1\"}", Map.of(), 1000));
    }

    private SqlDataSourceHandler handler(String first, String second, boolean hasRow) throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var rows = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(rows.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(2);
        when(metadata.getColumnLabel(1)).thenReturn(first);
        when(metadata.getColumnLabel(2)).thenReturn(second);
        when(rows.next()).thenReturn(hasRow, false);
        when(rows.getObject(1)).thenReturn(1);
        when(rows.getObject(2)).thenReturn(2);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(call -> ((ResultSetExtractor<?>) call.getArgument(2)).extractData(rows));
        return new SqlDataSourceHandler(new ObjectMapper(), jdbc);
    }

    @Test
    void positiveMillisecondBudgetSetsPerStatementCeilingInSeconds() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(
                eq("select value from t where id=?"),
                any(PreparedStatementSetter.class),
                any(ResultSetExtractor.class)))
                .thenReturn(java.util.List.of(Map.of("value", 7)));
        SqlDataSourceHandler handler = new SqlDataSourceHandler(
                new ObjectMapper(), jdbcTemplate);

        Object result = handler.fetch(
                "{\"sql\":\"select value from t where id=${id}\",\"maxRows\":1}",
                Map.of("id", 9),
                1_500L);

        assertEquals(java.util.List.of(Map.of("value", 7)), result);
        ArgumentCaptor<PreparedStatementSetter> setter =
                ArgumentCaptor.forClass(PreparedStatementSetter.class);
        verify(jdbcTemplate).query(
                eq("select value from t where id=?"),
                setter.capture(),
                any(ResultSetExtractor.class));
        PreparedStatement statement = mock(PreparedStatement.class);
        setter.getValue().setValues(statement);
        verify(statement).setObject(1, 9);
        verify(statement).setQueryTimeout(2);
        verify(statement).setMaxRows(2);
        verify(jdbcTemplate, never()).setQueryTimeout(anyInt());
    }

    private static final String CONFIG = "{\"sql\":\"select * from t\",\"single\":false}";

    @Test
    void configBindingMissingJdbcAndBadGrammarAreNonRetryable() {
        assertConfigurationFailure(
                new SqlDataSourceHandler(new ObjectMapper(), null), CONFIG, Map.of());
        assertConfigurationFailure(handler(mock(JdbcTemplate.class)), "not-json", Map.of());
        assertConfigurationFailure(
                handler(mock(JdbcTemplate.class)), "{\"single\":false}", Map.of());
        assertConfigurationFailure(handler(mock(JdbcTemplate.class)),
                "{\"sql\":\"select * from t where id=${id}\"}", Map.of());

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                any(ResultSetExtractor.class))).thenThrow(
                new BadSqlGrammarException("query", "select", new SQLException("bad")));
        assertConfigurationFailure(handler(jdbc), CONFIG, Map.of());
    }

    @Test
    void multiNodeCauseCycleTerminatesAsNonRetryable() {
        GuardedCause first = new GuardedCause();
        GuardedCause second = new GuardedCause();
        first.next(second);
        second.next(first);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                any(ResultSetExtractor.class))).thenThrow(first);

        assertExecutionFailure(handler(jdbc), false);
    }

    private static SqlDataSourceHandler handler(JdbcTemplate jdbc) {
        return new SqlDataSourceHandler(new ObjectMapper(), jdbc);
    }

    private static void assertExecutionFailure(
            SqlDataSourceHandler handler,
            boolean retryable
    ) {
        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                () -> handler.fetch(CONFIG, Map.of(), 5_000));
        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertEquals(retryable, failure.retryable());
    }

    private static void assertConfigurationFailure(
            SqlDataSourceHandler handler,
            String config,
            Map<String, Object> params
    ) {
        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                () -> handler.fetch(config, params, 5_000));
        assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        assertFalse(failure.retryable());
    }

    private static final class GuardedCause extends RuntimeException {
        private Throwable next;
        private int reads;

        private void next(Throwable next) {
            this.next = next;
        }

        @Override
        public synchronized Throwable getCause() {
            if (++reads > 4) {
                throw new IllegalStateException("cause cycle was not terminated");
            }
            return next;
        }
    }

    @ParameterizedTest
    @MethodSource("executionFailures")
    void classifiesExecutionFailure(RuntimeException cause, boolean retryable) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenThrow(cause);
        assertExecutionFailure(handler(jdbc), retryable);
    }

    private static Stream<Arguments> executionFailures() {
        return Stream.of(
                Arguments.of(new TransientDataAccessResourceException("temporary"), true),
                Arguments.of(new RecoverableDataAccessException("recoverable"), true),
                Arguments.of(new DataRetrievalFailureException("wrapped", new SQLTransientException("temporary")), true),
                Arguments.of(new DataRetrievalFailureException("wrapped", new SQLRecoverableException("recoverable")), true),
                Arguments.of(new DataRetrievalFailureException("ordinary", new SQLException("permanent")), false),
                Arguments.of(new DataRetrievalFailureException("io", new IOException("io")), false));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT ${@java.lang.Integer@parseInt('42')} AS value",
            "SELECT ${param.class.name} AS value",
            "SELECT ${param['value']} AS value",

            "SELECT * FROM yc_user",
            "SELECT * FROM yc_role_permission",
            "SELECT * FROM yc_connection",
            "SELECT * FROM yc_interaction_own_key",
            "SELECT 1 FROM `mysql`.`user`",
            "SELECT 1 FROM `MySQL` . `user`",
            "SELECT 1 FROM `sys`.`version`",
            "SELECT 1 FROM \"mysql\".\"user\"",
            "WITH users AS (SELECT * FROM `mysql`.`user`) SELECT * FROM users",
            "SELECT * FROM (SELECT * FROM `sys`.`version`) v",
            "SELECT (SELECT COUNT(*) FROM `mysql`.`user`) FROM orders",
            "SELECT * FROM orders JOIN `sys`.`version` v ON 1=1",
            "SELECT * FROM orders WHERE EXISTS (SELECT 1 FROM `mysql`.`user`)",
            "SELECT 1 UNION ALL SELECT 1 FROM `mysql`.`user`",
            "WITH RECURSIVE users AS (SELECT 1 UNION ALL SELECT 1 FROM `mysql`.`user`) SELECT * FROM users",

            "SELECT GET_LOCK('audit', 0)",
            "SELECT RELEASE_LOCK('audit')",
            "SELECT RELEASE_ALL_LOCKS()",
            "SELECT COALESCE(gEt_LoCk('audit', 0), 0)",
            "WITH c AS (SELECT GET_LOCK('audit', 0) AS n) SELECT n FROM c",
            "SELECT `GET_LOCK`('audit', 0)",
            "SELECT app.`GET_LOCK`('audit', 0)",
            "SELECT \"GET_LOCK\"('audit', 0)",
            "SELECT SLEEP(10)",
            "SELECT BENCHMARK(1000000, SHA2('audit', 256))",
            "SELECT LAST_INSERT_ID(41)",
            "SELECT app.`LAST_INSERT_ID` (41)",
            "SELECT LAST_INSERT_ID( (SELECT 41) )",
            "SELECT @audit := 41",
            "SELECT 41 INTO @audit",
            "SELECT GET_LOCK# function comment\n('audit', 0)",
            "SELECT SERVICE_GET_WRITE_LOCKS('audit', 0, 'key')",

            "WITH c AS (SELECT 1) UPDATE orders SET amount = 0",
            "WITH c AS (SELECT 1) DELETE FROM orders",
            "WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n<3) UPDATE orders SET amount=0",
            "WITH c AS (SELECT ') SELECT' AS s), d AS (SELECT 2) DELETE FROM orders",
            "WITH c AS (SELECT 1) # SELECT is only a comment\nUPDATE orders SET amount=0"
    })
    void rejectsUnsafeSqlBeforeAccessingJdbc(String sql) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
        var failure = assertThrows(ComponentProcessingFailure.class,
                () -> new SqlDataSourceHandler(new ObjectMapper(), jdbc)
                        .fetch(config, Map.of("param", Map.of("value", 42)), 5_000));
        assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
        assertFalse(failure.retryable());
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 1", "SELECT LAST_INSERT_ID()", "WITH c AS (SELECT 1 AS n) SELECT n FROM c",
            "SELECT * FROM `business`.`orders`",
            "SELECT * FROM orders JOIN `business`.`customers` c ON orders.customer_id=c.id",
            "WITH mysql AS (SELECT 1 AS n) SELECT n FROM mysql",
            "WITH c(n) AS (SELECT 1), d AS (SELECT n FROM c) SELECT * FROM d",
            "WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n<3) SELECT n FROM c"
    })
    void acceptsSelectAndReadOnlyCtes(String sql) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
        assertDoesNotThrow(() -> new SqlDataSourceHandler(new ObjectMapper(), jdbc)
                .fetch(config, Map.of(), 5_000));
        verify(jdbc).query(eq(sql), any(org.springframework.jdbc.core.PreparedStatementSetter.class),
                any(org.springframework.jdbc.core.ResultSetExtractor.class));
    }

    @org.junit.jupiter.api.Test
    void acceptsParameterizedAggregateWithoutInterpretingParameterAsSql() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String sql = "SELECT COUNT(*), SUM(amount) FROM orders WHERE label = ${label}";
        String config = new ObjectMapper().writeValueAsString(Map.of("sql", sql));
        assertDoesNotThrow(() -> new SqlDataSourceHandler(new ObjectMapper(), jdbc)
                .fetch(config, Map.of("label", "GET_LOCK('audit', 0)"), 5_000));
        verify(jdbc).query(eq("SELECT COUNT(*), SUM(amount) FROM orders WHERE label = ?"),
                any(org.springframework.jdbc.core.PreparedStatementSetter.class),
                any(org.springframework.jdbc.core.ResultSetExtractor.class));
    }

    @Test
    void rejectsOversizedTextWhileReadingAndClosesResources() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.LONGVARCHAR, "value");
        CountingReader reader = new CountingReader("x".repeat(100_000));
        when(fixture.rows.getCharacterStream(1)).thenReturn(reader);

        assertLimit(fixture, "\"maxColumnBytes\":8", "column");

        assertTrue(reader.readChars <= 9, "must stop after the limit plus one character");
        assertTrue(reader.closed);
        verify(fixture.rows, never()).getObject(1);
        verify(fixture.rows).close();
        verify(fixture.statement).close();
        verify(fixture.connection).close();
    }

    @Test
    void binaryReadsOnlyBudgetPlusOneAndClosesStream() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.BLOB, "value");
        CountingStream stream = new CountingStream(new byte[100_000]);
        when(fixture.rows.getBinaryStream(1)).thenReturn(stream);

        assertLimit(fixture, "\"maxColumnBytes\":8", "column");

        assertEquals(9, stream.readBytes);
        assertTrue(stream.closed);
        verify(fixture.rows, never()).getObject(1);
        verify(fixture.rows, never()).getBytes(1);
    }

    @Test
    void utf8TextAcceptsExactLimitIncludingSupplementaryCharacters() throws Exception {
        StreamingQuery exact = new StreamingQuery(Types.CLOB, "value");
        CountingReader reader = new CountingReader("中😀");
        when(exact.rows.getCharacterStream(1)).thenReturn(reader);
        assertEquals(List.of(Map.of("value", "中😀")), exact.fetch("\"maxColumnBytes\":7,\"maxResultBytes\":21"));
        assertTrue(reader.closed);

        StreamingQuery exceeded = new StreamingQuery(Types.CLOB, "value");
        when(exceeded.rows.getCharacterStream(1)).thenReturn(new StringReader("中😀x"));
        assertLimit(exceeded, "\"maxColumnBytes\":7", "column");
    }

    @Test
    void resultLimitStopsBeforeLaterColumnsAndRows() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.VARCHAR, "a", "b", "c");
        CountingReader first = new CountingReader("abc");
        CountingReader second = new CountingReader("x".repeat(100_000));
        when(fixture.rows.getCharacterStream(1)).thenReturn(first);
        when(fixture.rows.getCharacterStream(2)).thenReturn(second);

        // [{"a":"abc","b":"xxxx"}] already exceeds 20 UTF-8 JSON bytes.
        assertLimit(fixture, "\"maxResultBytes\":20", "result");

        assertTrue(first.closed);
        assertTrue(second.closed);
        assertTrue(second.readChars <= 5);
        verify(fixture.rows, never()).getCharacterStream(3);
        verify(fixture.rows, times(1)).next();
    }

    @Test
    void totalBudgetIncludesColumnNamesEscapesAndBinaryJsonExpansion() throws Exception {
        StreamingQuery text = new StreamingQuery(Types.VARCHAR, "v");
        when(text.rows.getCharacterStream(1)).thenReturn(new StringReader("\n"));
        assertEquals(List.of(Map.of("v", "\n")), text.fetch("\"maxResultBytes\":12"));

        StreamingQuery tooSmall = new StreamingQuery(Types.VARCHAR, "long_column_name");
        assertLimit(tooSmall, "\"maxResultBytes\":8", "result");
        verify(tooSmall.rows, never()).getCharacterStream(1);

        StreamingQuery binary = new StreamingQuery(Types.VARBINARY, "v");
        when(binary.rows.getBinaryStream(1)).thenReturn(new ByteArrayInputStream(new byte[]{-128, 127}));
        assertArrayEquals(new byte[]{-128, 127}, (byte[]) ((Map<?, ?>) ((List<?>) binary.fetch(
                "\"maxColumnBytes\":2,\"maxResultBytes\":18")).getFirst()).get("v"));
        StreamingQuery binaryTooSmall = new StreamingQuery(Types.BINARY, "v");
        when(binaryTooSmall.rows.getBinaryStream(1)).thenReturn(new ByteArrayInputStream(new byte[]{-128, 127}));
        assertLimit(binaryTooSmall, "\"maxResultBytes\":17", "result");
    }

    @Test
    void readsEveryColumnOfTheCompleteRow() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.DECIMAL, "amount", "unused");
        when(fixture.rows.getObject(1)).thenReturn(new BigDecimal("12.50"));
        when(fixture.rows.getObject(2)).thenReturn(new BigDecimal("4.25"));
        assertEquals(List.of(Map.of("amount", new BigDecimal("12.50"), "unused", new BigDecimal("4.25"))), fixture.fetch("\"maxRows\":1"));
        verify(fixture.rows).getObject(2);
        verify(fixture.statement).setFetchSize(Integer.MIN_VALUE);
        verify(fixture.statement).setMaxRows(2);
    }

    @Test
    void nullLobReturnsNullAndFailedReaderStillCloses() throws Exception {
        StreamingQuery empty = new StreamingQuery(Types.CLOB, "v");
        assertEquals(List.of(java.util.Collections.singletonMap("v", null)), empty.fetch("\"maxRows\":1"));

        StreamingQuery broken = new StreamingQuery(Types.CLOB, "v");
        CountingReader reader = new CountingReader("abc") {
            @Override
            public int read(char[] chars, int offset, int length) throws IOException {
                throw new IOException("broken reader");
            }
        };
        when(broken.rows.getCharacterStream(1)).thenReturn(reader);
        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                () -> broken.fetch("\"maxRows\":1"));
        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertFalse(failure.retryable());
        assertTrue(reader.closed);
        verify(broken.rows).close();
    }

    @Test
    void byteBudgetsMustBePositiveIntegersWithinHardCaps() {
        SqlDataSourceHandler handler = new SqlDataSourceHandler(new ObjectMapper(), mock(JdbcTemplate.class));
        for (String entry : List.of("\"maxColumnBytes\":0", "\"maxColumnBytes\":1048577",
                "\"maxColumnBytes\":1.5", "\"maxColumnBytes\":\"8\"",
                "\"maxResultBytes\":0", "\"maxResultBytes\":8388609", "\"maxResultBytes\":null")) {
            ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class,
                    () -> handler.fetch("{\"sql\":\"select value from t\"," + entry + "}", Map.of(), 5_000));
            assertEquals(ComponentFailureKind.CONFIGURATION, failure.kind());
            assertFalse(failure.retryable());
        }
    }

    @Test
    void bitByteArrayUsesTheSamePlainJsonBudgetAsBinaryColumns() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.BIT, "v");
        when(fixture.rows.getObject(1)).thenReturn(new byte[]{-128, 127});
        assertArrayEquals(new byte[]{-128, 127}, (byte[]) ((Map<?, ?>) ((List<?>) assertDoesNotThrow(() -> fixture.fetch(
                "\"maxColumnBytes\":2,\"maxResultBytes\":18"))).getFirst()).get("v"));
    }

    @Test
    void nullColumnHasNoPayloadAndStillConsumesRowJsonBytes() throws Exception {
        StreamingQuery fixture = new StreamingQuery(Types.INTEGER, "v");
        assertEquals(List.of(java.util.Collections.singletonMap("v", null)), assertDoesNotThrow(() -> fixture.fetch(
                "\"maxColumnBytes\":1,\"maxResultBytes\":12")));
    }

    private static void assertLimit(StreamingQuery fixture, String config, String kind) {
        ComponentProcessingFailure failure = assertThrows(ComponentProcessingFailure.class, () -> fixture.fetch(config));
        assertEquals(ComponentFailureKind.EXECUTION, failure.kind());
        assertFalse(failure.retryable());
        assertEquals("SQL data source " + kind + " byte limit exceeded", failure.getCause().getMessage());
    }

    private static final class StreamingQuery {
        private final Connection connection = mock(Connection.class);
        private final PreparedStatement statement = mock(PreparedStatement.class);
        private final ResultSet rows = mock(ResultSet.class);
        private final SqlDataSourceHandler handler;

        private StreamingQuery(int type, String... labels) throws Exception {
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenReturn(connection);
            when(connection.prepareStatement(anyString())).thenReturn(statement);
            when(statement.executeQuery()).thenReturn(rows);
            ResultSetMetaData metadata = mock(ResultSetMetaData.class);
            when(rows.getMetaData()).thenReturn(metadata);
            when(metadata.getColumnCount()).thenReturn(labels.length);
            for (int index = 0; index < labels.length; index++) {
                when(metadata.getColumnLabel(index + 1)).thenReturn(labels[index]);
                when(metadata.getColumnType(index + 1)).thenReturn(type);
            }
            AtomicInteger index = new AtomicInteger();
            when(rows.next()).thenAnswer(invocation -> index.getAndIncrement() == 0);
            handler = new SqlDataSourceHandler(new ObjectMapper(), new JdbcTemplate(dataSource));
        }

        private Object fetch(String config) {
            return handler.fetch("{\"sql\":\"select value from t\"," + config + "}", Map.of(), 5_000);
        }
    }

    private static class CountingReader extends StringReader {
        private int readChars;
        private boolean closed;

        private CountingReader(String value) {
            super(value);
        }

        @Override
        public int read(char[] chars, int offset, int length) throws IOException {
            int read = super.read(chars, offset, length);
            readChars += Math.max(read, 0);
            return read;
        }

        @Override
        public void close() {
            closed = true;
            super.close();
        }
    }

    private static final class CountingStream extends ByteArrayInputStream {
        private int readBytes;
        private boolean closed;

        private CountingStream(byte[] bytes) {
            super(bytes);
        }

        @Override
        public synchronized int read(byte[] bytes, int offset, int length) {
            int read = super.read(bytes, offset, length);
            readBytes += Math.max(read, 0);
            return read;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
