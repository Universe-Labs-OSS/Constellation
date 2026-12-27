package lab.universe.constellation.eventlog.adapter.out.jdbc;

import java.util.Arrays;
import java.util.Collections;
import java.util.stream.Collectors;

@FunctionalInterface
public interface EventLogSqlDialect {
    String insertIfAbsent(String table, String columns, String keys);

    default void beforeBatch(org.springframework.jdbc.core.JdbcTemplate jdbc, String prefix) {}

    static String insert(String table, String columns) {
        var values = String.join(",", Collections.nCopies(columns.split(",").length, "?"));
        return "INSERT INTO " + table + " (" + columns + ") VALUES (" + values + ")";
    }

    static EventLogSqlDialect forDatabase(String product) {
        return switch (product) {
            case "PostgreSQL" -> (table, columns, keys) ->
                    insert(table, columns) + " ON CONFLICT (" + keys + ") DO NOTHING";
            case "MySQL" -> (table, columns, keys) ->
                    insert(table, columns) + " ON DUPLICATE KEY UPDATE org_event_id=org_event_id";
            case "H2" -> new EventLogSqlDialect() {
                @Override
                public String insertIfAbsent(String table, String columns, String keys) {
                    return merge(table, columns, keys);
                }

                @Override
                public void beforeBatch(org.springframework.jdbc.core.JdbcTemplate jdbc, String prefix) {
                    // H2 MERGE can race on missing keys. Lock one row for the transaction.
                    jdbc.queryForObject("SELECT id FROM " + prefix + "eventlog_writer_lock WHERE id=1 FOR UPDATE",
                            Integer.class);
                }
            };
            default -> throw new IllegalArgumentException("Register an EventLogSqlDialect for " + product);
        };
    }

    private static String merge(String table, String columns, String keys) {
        var fields = columns.split(",");
        var values = String.join(",", Collections.nCopies(fields.length, "?"));
        var on = Arrays.stream(keys.split(",")).map(key -> "t." + key + "=s." + key)
                .collect(Collectors.joining(" AND "));
        return "MERGE INTO " + table + " t USING (VALUES (" + values + ")) s(" + columns + ") ON " + on
                + " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (s." + String.join(",s.", fields) + ")";
    }
}
