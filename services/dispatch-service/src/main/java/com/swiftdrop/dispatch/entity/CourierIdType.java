package com.swiftdrop.dispatch.entity;

import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import org.hibernate.HibernateException;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.type.SqlTypes;
import org.hibernate.usertype.EnhancedUserType;

import java.io.Serializable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import java.util.UUID;

/**
 * Stores the public string courier id in the existing PostgreSQL uuid columns.
 * Conversion happens only when a value is bound or read.
 */
public class CourierIdType implements EnhancedUserType<String> {

    @Override
    public int getSqlType() {
        return SqlTypes.UUID;
    }

    @Override
    public Class<String> returnedClass() {
        return String.class;
    }

    @Override
    public boolean equals(String left, String right) {
        return Objects.equals(left, right);
    }

    @Override
    public int hashCode(String value) {
        return value == null ? 0 : value.hashCode();
    }

    @Override
    public String nullSafeGet(ResultSet resultSet, int position, SharedSessionContractImplementor session, Object owner)
            throws SQLException {
        Object value = resultSet.getObject(position);
        if (value == null || resultSet.wasNull()) {
            return null;
        }
        if (value instanceof UUID uuid) {
            return uuid.toString();
        }
        return UUID.fromString(value.toString()).toString();
    }

    @Override
    public void nullSafeSet(PreparedStatement statement, String value, int index, SharedSessionContractImplementor session)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.OTHER);
            return;
        }
        statement.setObject(index, UUID.fromString(canonicalize(value)));
    }

    @Override
    public String deepCopy(String value) {
        return value;
    }

    @Override
    public boolean isMutable() {
        return false;
    }

    @Override
    public Serializable disassemble(String value) {
        return value;
    }

    @Override
    public String assemble(Serializable cached, Object owner) {
        return (String) cached;
    }

    @Override
    public String replace(String detached, String managed, Object owner) {
        return detached;
    }

    @Override
    public String toSqlLiteral(String value) {
        return "'" + canonicalize(value) + "'";
    }

    @Override
    public String toString(String value) throws HibernateException {
        return canonicalize(value);
    }

    @Override
    public String fromStringValue(CharSequence sequence) throws HibernateException {
        return sequence == null ? null : canonicalize(sequence.toString());
    }

    private static String canonicalize(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException exception) {
            throw new InvalidDispatchStateException("Courier id must be a UUID");
        }
    }
}
