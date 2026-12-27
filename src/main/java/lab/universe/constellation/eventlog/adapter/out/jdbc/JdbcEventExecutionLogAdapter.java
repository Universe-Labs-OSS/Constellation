package lab.universe.constellation.eventlog.adapter.out.jdbc;

import lab.universe.constellation.eventlog.application.command.*;
import lab.universe.constellation.eventlog.application.port.out.EventExecutionLogPort;
import java.sql.Timestamp;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcEventExecutionLogAdapter implements EventExecutionLogPort {
    private final EventLogSqlDialect dialect;
    private final String prefix;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final String originalSql;
    private final String transactionSql;
    private final String methodSql;
    private final String errorSql;

    public JdbcEventExecutionLogAdapter(DataSource source, EventLogSqlDialect dialect, String schema) {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new JdbcTransactionManager(source));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (schema != null && !schema.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid event log schema");
        }
        this.dialect = dialect;
        prefix = schema == null ? "" : schema + ".";
        originalSql = dialect.insertIfAbsent(prefix + "org_event_log",
                "org_event_id,service_code,originated_at", "org_event_id");
        transactionSql = dialect.insertIfAbsent(prefix + "trz_event_log",
                "org_event_id,sequence_number,trz_service_code,handler_service_code,event_name,started_at",
                "org_event_id,sequence_number");
        methodSql = EventLogSqlDialect.insert(prefix + "trz_method_log",
                "org_event_id,sequence_number,method_sequence_number,service_code,span_id,parent_span_id,"
                + "method_signature,execution_status,started_at,completed_at,elapsed_ms");
        errorSql = dialect.insertIfAbsent(prefix + "error_trz_log",
                "org_event_id,span_id,exception_type,error_message,stack_trace", "org_event_id");
    }

    private record TransactionKey(String id, int sequence) {}

    @Override
    public void saveBatch(List<EventLogCommand> commands) {
        var originals = new LinkedHashMap<String, Object[]>();
        var transactions = new LinkedHashMap<TransactionKey, Object[]>();
        var methods = new ArrayList<Object[]>();
        var errors = new LinkedHashMap<String, Object[]>();
        for (var command : commands) {
            var entry = command.transaction();
            var trace = entry.trace();
            String id = trace.id().value();
            String origin = trace.origin().value();
            String handler = entry.handler().value();
            var start = Timestamp.from(entry.startedAt());
            originals.putIfAbsent(id, new Object[]{id, origin, Timestamp.from(trace.originatedAt())});
            transactions.putIfAbsent(new TransactionKey(id, trace.sequence()),
                    new Object[]{id, trace.sequence(), origin, handler, entry.eventName(), start});
            if (command instanceof RecordEventExecutionCommand completed) {
                var result = completed.execution();
                String span = compact(result.spanId());
                methods.add(new Object[]{id, trace.sequence(), result.methodSequence(), handler, span,
                        compact(result.parentSpanId()), result.signature(), result.status().name(),
                        start, Timestamp.from(result.completedAt()), result.elapsedMs()});
                var error = result.failure();
                if (error != null) {
                    errors.putIfAbsent(id, new Object[]{id, span, error.exceptionType(),
                            error.protectedMessage(), error.protectedStack()});
                }
            }
        }
        tx.executeWithoutResult(status -> {
            dialect.beforeBatch(jdbc, prefix);
            if (!originals.isEmpty()) jdbc.batchUpdate(originalSql, new ArrayList<>(originals.values()));
            if (!transactions.isEmpty()) jdbc.batchUpdate(transactionSql, new ArrayList<>(transactions.values()));
            if (!methods.isEmpty()) jdbc.batchUpdate(methodSql, methods);
            if (!errors.isEmpty()) jdbc.batchUpdate(errorSql, new ArrayList<>(errors.values()));
        });
    }

    private static String compact(UUID id) {
        return id == null ? null : id.toString().replace("-", "");
    }
}
