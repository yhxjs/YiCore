/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.datasource;

import com.yicore.engine.runtime.error.ComponentFailureKind;
import com.yicore.engine.runtime.error.ComponentProcessingFailure;
import org.springframework.jdbc.support.JdbcUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;

/** Charges values before retaining them, matching the service's plain JSON normalization. */
final class SqlResultReader {
    private final int maxColumnBytes;
    private final int maxResultBytes;
    private int columnBytes;
    private int resultBytes;

    SqlResultReader(int maxColumnBytes, int maxResultBytes) {
        this.maxColumnBytes = maxColumnBytes;
        this.maxResultBytes = maxResultBytes;
    }

    Object readColumn(ResultSet rows, int column) throws SQLException {
        columnBytes = 0;
        return switch (rows.getMetaData().getColumnType(column)) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR,
                    Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB -> readText(rows, column);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> readBinary(rows, column);
            case Types.NULL, Types.BOOLEAN, Types.BIT, Types.TINYINT, Types.SMALLINT,
                    Types.INTEGER, Types.BIGINT, Types.FLOAT, Types.REAL, Types.DOUBLE,
                    Types.NUMERIC, Types.DECIMAL, Types.DATE, Types.TIME, Types.TIMESTAMP -> readScalar(rows, column);
            default -> throw new SQLException("SQL data source unsupported column type");
        };
    }

    private Object readScalar(ResultSet rows, int column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(rows, column);
        if (value == null) {
            addResultBytes(4);
            return null;
        }
        if (value instanceof byte[] bytes) { // MySQL BIT(n > 1), at most 64 bits
            addColumnBytes(bytes.length);
            addResultBytes(2);
            for (int index = 0; index < bytes.length; index++) {
                addResultBytes(jsonByteDigits(bytes[index]) + (index == 0 ? 0 : 1));
            }
            return value;
        }
        Object plain = value;
        if (value instanceof Timestamp timestamp) {
            plain = timestamp.toInstant().toString();
        } else if (value instanceof java.sql.Date date) {
            plain = date.toLocalDate().toString();
        } else if (value instanceof Time time) {
            plain = time.toLocalTime().toString();
        }
        String text = plain.toString();
        addColumnBytes(text.getBytes(StandardCharsets.UTF_8).length);
        if (plain instanceof String) {
            addJsonStringBytes(text);
        } else {
            addResultBytes(text.length());
        }
        return value;
    }

    private String readText(ResultSet rows, int column) throws SQLException {
        try (Reader stream = rows.getCharacterStream(column)) {
            if (stream == null) {
                addResultBytes(4);
                return null;
            }
            addResultBytes(2); // JSON string quotes
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[1024];
            char pendingHigh = 0;
            int count;
            while ((count = stream.read(buffer, 0, readSize(buffer.length))) != -1) {
                for (int index = 0; index < count; index++) {
                    char character = buffer[index];
                    if (pendingHigh != 0) {
                        if (Character.isLowSurrogate(character)) {
                            addColumnBytes(4);
                            addResultBytes(4);
                            text.append(pendingHigh).append(character);
                            pendingHigh = 0;
                            continue;
                        }
                        addTextCharacter(pendingHigh);
                        text.append(pendingHigh);
                        pendingHigh = 0;
                    }
                    if (Character.isHighSurrogate(character)) {
                        pendingHigh = character;
                    } else {
                        addTextCharacter(character);
                        text.append(character);
                    }
                }
            }
            if (pendingHigh != 0) {
                addTextCharacter(pendingHigh);
                text.append(pendingHigh);
            }
            return text.toString();
        } catch (IOException failure) {
            throw new SQLException("SQL data source text read failed", failure);
        }
    }

    private byte[] readBinary(ResultSet rows, int column) throws SQLException {
        try (InputStream stream = rows.getBinaryStream(column)) {
            if (stream == null) {
                addResultBytes(4);
                return null;
            }
            addResultBytes(2); // byte[] normalizes to a JSON array of signed byte numbers
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = stream.read(buffer, 0, readSize(buffer.length))) != -1) {
                for (int index = 0; index < count; index++) {
                    addResultBytes(jsonByteDigits(buffer[index]) + (columnBytes == 0 ? 0 : 1));
                    addColumnBytes(1);
                }
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new SQLException("SQL data source binary read failed", failure);
        }
    }

    private int readSize(int bufferSize) {
        // One extra unit distinguishes EOF at the limit from an oversized value.
        return Math.min(bufferSize, Math.min(maxColumnBytes - columnBytes, maxResultBytes - resultBytes) + 1);
    }

    private static int jsonByteDigits(byte value) {
        return value < 0 ? (value <= -100 ? 4 : value <= -10 ? 3 : 2)
                : value >= 100 ? 3 : value >= 10 ? 2 : 1;
    }

    private void addTextCharacter(char character) {
        addColumnBytes(utf8Bytes(character));
        addResultBytes(jsonCharacterBytes(character));
    }

    void addJsonStringBytes(String value) {
        addResultBytes(2);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character) && index + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(index + 1))) {
                addResultBytes(4);
                index++;
            } else {
                addResultBytes(jsonCharacterBytes(character));
            }
        }
    }

    private static int jsonCharacterBytes(char character) {
        if (character == '"' || character == '\\' || character == '\b' || character == '\f'
                || character == '\n' || character == '\r' || character == '\t') {
            return 2;
        }
        return character < 0x20 ? 6 : utf8Bytes(character);
    }

    private static int utf8Bytes(char character) {
        return character < 0x80 || Character.isSurrogate(character) ? 1 : character < 0x800 ? 2 : 3;
    }

    private void addColumnBytes(int bytes) {
        if (bytes > maxColumnBytes - columnBytes) {
            throw limit("column");
        }
        columnBytes += bytes;
    }

    void addResultBytes(int bytes) {
        if (bytes > maxResultBytes - resultBytes) {
            throw limit("result");
        }
        resultBytes += bytes;
    }

    private static ComponentProcessingFailure limit(String kind) {
        return new ComponentProcessingFailure(ComponentFailureKind.EXECUTION, false,
                new IllegalStateException("SQL data source " + kind + " byte limit exceeded"));
    }
}
