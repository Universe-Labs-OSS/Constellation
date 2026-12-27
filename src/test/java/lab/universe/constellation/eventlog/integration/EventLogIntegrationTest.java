package lab.universe.constellation.eventlog.integration;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.domain.*;
import lab.universe.constellation.eventlog.config.EventLogAutoConfiguration;
import lab.universe.constellation.eventlog.application.service.EventLogWriter;
import lab.universe.constellation.eventlog.adapter.in.aop.EventCallLoggingAspect;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.*;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;

class EventLogIntegrationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(EventLogAutoConfiguration.class))
            .withUserConfiguration(Proxies.class);
    private final ApplicationContextRunner enabled = runner.withPropertyValues("constellation.eventlog.enabled=true");
    private final ApplicationContextRunner jdbc = enabled.withPropertyValues("constellation.eventlog.jdbc.enabled=true")
            .withBean(EmbeddedDatabase.class, () -> new EmbeddedDatabaseBuilder().generateUniqueName(true)
                    .setType(EmbeddedDatabaseType.H2).addScript("classpath:eventlog/sql/h2.sql").build())
            .withBean(Handler.class).withBean(Sender.class);

    @EnableAspectJAutoProxy
    static class Proxies {}

    record Message(EventTrace trace) implements TraceableEvent {}

    static class Sender {
        private final Handler handler;
        private final EventTraceContext context;
        Sender(Handler handler, EventTraceContext context) {
            this.handler = handler;
            this.context = context;
        }

        @EventTracked(serviceCode = "ORDR", propagation = EventTracePropagation.ORIGINAL)
        public void send(RuntimeException error) {
            var trace = context.current();
            handler.next(new Message(trace), error);
        }

        @EventTracked(serviceCode = "ORDR")
        public void nested() {
            var trace = context.current();
            assertThat(handler.current(new Message(trace))).isSameAs(trace);
            assertThat(handler.required()).isSameAs(trace);
            assertThat(context.current()).isSameAs(trace);
        }
    }

    static class Handler {
        private final EventTraceContext context;
        Handler(EventTraceContext context) { this.context = context; }

        @EventTracked(serviceCode = "SHIP", propagation = EventTracePropagation.NEXT)
        public void next(Message message, RuntimeException error) {
            if (error != null) throw error;
        }

        @EventTracked(serviceCode = "SHIP", propagation = EventTracePropagation.CURRENT)
        public EventTrace current(Message message) { return context.current(); }

        @EventTracked(serviceCode = "SHIP")
        public EventTrace required() { return context.current(); }

        @EventTracked(serviceCode = "SHIP")
        public CompletableFuture<String> async(CompletableFuture<String> future) { return future; }
    }

    @Test
    void requiresExplicitActivation() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(EventTraceContext.class));
        enabled.withBean(Handler.class).run(ctx -> {
            assertThat(ctx).doesNotHaveBean(EventLogWriter.class).doesNotHaveBean(EventCallLoggingAspect.class);
            var id = ctx.getBean(Handler.class).required().id().value();
            assertThat(UUID.fromString(id).version()).isEqualTo(4);
        });
        enabled.withPropertyValues("spring.profiles.active=local")
                .run(ctx -> assertThat(ctx).hasSingleBean(EventCallLoggingAspect.class));
        enabled.withPropertyValues("constellation.eventlog.jdbc.enabled=true")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void preservesBusinessExceptionAndStoresOnlyFirstFailure() {
        jdbc.withBean(EventIdGenerator.class, () -> service -> "a:99")
                .withPropertyValues("constellation.eventlog.jdbc.batch-size=1").run(ctx -> {
            var db = new JdbcTemplate(ctx.getBean(EmbeddedDatabase.class));
            var error = new IllegalArgumentException("private");
            assertThatThrownBy(() -> ctx.getBean(Sender.class).send(error)).isSameAs(error);
            assertThat(ctx.getBean(EventTraceContext.class).find()).isEmpty();
            ctx.getBean(EventLogWriter.class).close();
            assertThat(ctx.getBean(EventLogMetrics.class).failedCommands()).isZero();
            assertThat(db.queryForObject("select org_event_id from org_event_log", String.class)).isEqualTo("a:99");
            assertThat(db.queryForList("select handler_service_code from trz_event_log order by sequence_number",
                    String.class)).containsExactly("ORDR", "SHIP");
            assertThat(db.queryForList("select execution_status from trz_method_log", String.class))
                    .containsExactly("FAILED", "FAILED");
            var child = db.queryForMap("select * from trz_method_log where sequence_number=2");
            assertThat(child.get("parent_span_id")).isEqualTo(db.queryForObject(
                    "select span_id from trz_method_log where sequence_number=1", String.class));
            var detail = db.queryForMap("select * from error_trz_log");
            assertThat(detail.get("span_id")).isEqualTo(child.get("span_id"));
            assertThat(detail.get("error_message")).isNull();
            assertThat(detail.get("stack_trace")).isNull();
        });
    }

    @Test
    void ordersNestedCallsAtEntry() {
        jdbc.run(ctx -> {
            ctx.getBean(Sender.class).nested();
            ctx.getBean(EventLogWriter.class).close();
            var db = new JdbcTemplate(ctx.getBean(EmbeddedDatabase.class));
            assertThat(db.queryForList("select service_code from trz_method_log order by method_sequence_number",
                    String.class)).containsExactly("ORDR", "SHIP", "SHIP");
        });
    }

    @Test
    void recordsActualAsyncOutcomeAndProtectsDetails() {
        jdbc.withBean(ErrorDetailProtector.class, () -> text -> "protected").run(ctx -> {
            var handler = ctx.getBean(Handler.class);
            var success = new CompletableFuture<String>();
            var failed = new CompletableFuture<String>();
            var cancelled = new CompletableFuture<String>();
            assertThat(handler.async(success)).isSameAs(success);
            handler.async(failed);
            handler.async(cancelled);
            assertThat(ctx.getBean(EventTraceContext.class).find()).isEmpty();
            CompletableFuture.runAsync(() -> success.complete("ok")).join();
            failed.completeExceptionally(new IllegalStateException("private"));
            cancelled.cancel(false);
            ctx.getBean(EventLogWriter.class).close();
            var db = new JdbcTemplate(ctx.getBean(EmbeddedDatabase.class));
            assertThat(db.queryForList("select execution_status from trz_method_log", String.class))
                    .containsExactlyInAnyOrder("SUCCESS", "FAILED", "FAILED");
            assertThat(db.queryForList("select stack_trace from error_trz_log", String.class))
                    .containsExactly("protected", "protected");
        });
    }

    @Test
    void omitsDetailsIfProtectionFails() {
        jdbc.withBean(ErrorDetailProtector.class, () -> text -> { throw new Exception("unavailable"); })
                .run(ctx -> {
                    var failure = new RuntimeException("private");
                    assertThatThrownBy(() -> ctx.getBean(Sender.class).send(failure)).isSameAs(failure);
                    ctx.getBean(EventLogWriter.class).close();
                    var db = new JdbcTemplate(ctx.getBean(EmbeddedDatabase.class));
                    var detail = db.queryForMap("select * from error_trz_log");
                    assertThat(detail.get("error_message")).isNull();
                    assertThat(detail.get("stack_trace")).isNull();
                });
    }

    @Test
    void skipsInvalidTraceWithoutSuppressingBusinessCalls() {
        jdbc.withBean(EventIdGenerator.class, () -> service -> " ").run(ctx -> {
            var failure = new IllegalStateException("business");
            var handler = ctx.getBean(Handler.class);
            assertThatThrownBy(() -> handler.next(null, failure)).isSameAs(failure);
            var result = new CompletableFuture<String>();
            assertThat(handler.async(result)).isSameAs(result);
            assertThat(ctx.getBean(EventLogMetrics.class).droppedCommands()).isEqualTo(2);
            assertThat(ctx.getBean(EventTraceContext.class).find()).isEmpty();
        });
    }
}
