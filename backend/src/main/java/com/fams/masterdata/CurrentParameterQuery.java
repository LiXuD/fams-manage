package com.fams.masterdata;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Project the active version using the consuming workflow's existing named row type. */
public final class CurrentParameterQuery {
    private CurrentParameterQuery() { }

    public static <T> T read(JdbcTemplate db, RowMapper<T> mapper) {
        return db.query("""
                SELECT v.id,v.snapshot_json FROM fams_business_parameter_state s
                JOIN fams_business_parameter_version v ON v.id=s.current_version_id WHERE s.singleton_id=1
                """, mapper).stream().findFirst().orElse(null);
    }
}
