package com.agrihungry.price.mapper;

import com.agrihungry.price.domain.PriceStatus;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** {@code price_daily_actual.status} ↔ {@link PriceStatus}. 읽기는 {@link PriceStatus#fromDatabase}라 모르는 값(NULL 포함)은 실패한다. */
public class PriceStatusTypeHandler extends BaseTypeHandler<PriceStatus> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, PriceStatus parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setString(i, parameter.name());
    }

    @Override
    public PriceStatus getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return PriceStatus.fromDatabase(rs.getString(columnName));
    }

    @Override
    public PriceStatus getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return PriceStatus.fromDatabase(rs.getString(columnIndex));
    }

    @Override
    public PriceStatus getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return PriceStatus.fromDatabase(cs.getString(columnIndex));
    }
}
