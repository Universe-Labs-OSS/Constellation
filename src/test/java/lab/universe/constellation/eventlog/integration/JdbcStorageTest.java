package lab.universe.constellation.eventlog.integration;

import lab.universe.constellation.eventlog.adapter.out.jdbc.*;
import lab.universe.constellation.eventlog.application.command.*;
import lab.universe.constellation.eventlog.domain.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.embedded.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import javax.sql.DataSource;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

class JdbcStorageTest {
    @Test
    void verifiesEmbeddedStorage() throws Exception {
        var db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try {
            verifyStorage(db, "h2");
        } finally {
            db.shutdown();
        }
    }

    @TestFactory
    List<DynamicTest> verifyConfiguredDatabases() {
        var tests = new ArrayList<DynamicTest>();
        for (String engine : List.of("postgresql", "mysql")) {
            var prefix = "EVENTLOG_TEST_" + engine.toUpperCase(Locale.ROOT);
            var url = System.getenv(prefix + "_URL");
            if (url != null) {
                tests.add(DynamicTest.dynamicTest(engine, () -> verifyStorage(new DriverManagerDataSource(
                        url, System.getenv(prefix + "_USER"), System.getenv(prefix + "_PASSWORD")), engine)));
            }
        }
        return tests;
    }

    private void verifyStorage(DataSource db, String engine) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("eventlog/sql/" + engine + ".sql")).execute(db);
        var jdbc = new JdbcTemplate(db);
        EventLogSqlDialect dialect;
        try (var connection = db.getConnection()) {
            dialect = EventLogSqlDialect.forDatabase(connection.getMetaData().getDatabaseProductName());
        }
        var adapter = new JdbcEventExecutionLogAdapter(db, dialect, null);
        var first = failure("one", 1);
        var second = failure("one", 2);
        var business = new TransactionTemplate(new JdbcTransactionManager(db));
        business.executeWithoutResult(status -> {
            adapter.saveBatch(List.of(first, second));
            status.setRollbackOnly();
        });
        adapter.saveBatch(List.of(failure("one", 3)));
        assertThat(jdbc.queryForObject("select span_id from error_trz_log", String.class))
                .isEqualTo(first.execution().spanId().toString().replace("-", ""));
        var duplicate = failure("two", 1);
        assertThatThrownBy(() -> adapter.saveBatch(List.of(duplicate, duplicate)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("select count(*) from org_event_log", Integer.class)).isOne();

        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var writers = new ArrayList<Future<?>>();
            for (int i = 0; i < 4; i++) {
                writers.add(executor.submit(() -> {
                    start.await();
                    adapter.saveBatch(List.of(failure("concurrent", 1)));
                    return null;
                }));
            }
            start.countDown();
            for (var writer : writers) writer.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("select count(*) from error_trz_log", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from trz_method_log", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("select count(*) from trz_event_log", Integer.class)).isEqualTo(4);
    }

    private RecordEventExecutionCommand failure(String id, int sequence) {
        var service = new EventServiceCode("ORDR");
        var now = Instant.now();
        var trace = new EventTrace(new EventId(id), service, now, sequence);
        return new RecordEventExecutionCommand(new PrepareEventTransactionCommand(trace, service, "order", now),
                new EventExecutionLog(1, UUID.randomUUID(), null, "order()", now, 0,
                        new EventFailureDetail("Error", null, null)));
    }
}
