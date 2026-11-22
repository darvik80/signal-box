package dev.cogitor.signal.config;

import dev.cogitor.signal.util.Times;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;

/**
 * SQLite has no timestamp type: every {@code *_at} column stores an ISO-8601 UTC string, which is the
 * format {@link Times} produces. Registering this handler for {@link Instant} replaces the built-in one
 * (it expects a JDBC TIMESTAMP), so mappers bind and read instants without any per-repository conversion.
 */
@MappedTypes(Instant.class)
public class InstantTextTypeHandler extends BaseTypeHandler<Instant> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Instant parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setString(i, Times.write(parameter));
    }

    @Override
    public Instant getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return Times.read(rs.getString(columnName));
    }

    @Override
    public Instant getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return Times.read(rs.getString(columnIndex));
    }

    @Override
    public Instant getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return Times.read(cs.getString(columnIndex));
    }
}
