package lab.universe.constellation.eventlog.integration;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.adapter.in.aop.EventCallLoggingAspect;
import lab.universe.constellation.eventlog.config.EventLogAutoConfiguration;
import ch.qos.logback.classic.*;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.event.EventListener;

import static org.assertj.core.api.Assertions.*;

class LocalLoggingTest {
    @EnableAspectJAutoProxy
    static class Proxies {}

    public record Request(String accessToken) {}

    static class Sender {
        private final ApplicationEventPublisher publisher;
        Sender(ApplicationEventPublisher publisher) { this.publisher = publisher; }

        @EventPublished
        public void send(Request request) {
            publisher.publishEvent(request);
        }
    }

    static class Receiver {
        @EventListener
        public String receive(Request request) {
            return "response";
        }
    }

    @Test
    void logsNestedSendReceiveAndAutomaticPublication() {
        var logger = (Logger) LoggerFactory.getLogger(EventCallLoggingAspect.class);
        var oldLevel = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        try {
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(EventLogAutoConfiguration.class))
                    .withUserConfiguration(Proxies.class).withBean(Sender.class).withBean(Receiver.class)
                    .withPropertyValues("constellation.eventlog.enabled=true", "spring.profiles.active=local")
                    .run(ctx -> ctx.getBean(Sender.class).send(new Request("sensitive")));
            var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).hasSize(5);
            assertThat(messages.getFirst()).contains("REQ", "depth=0", "[MASKED]");
            assertThat(messages.get(1)).contains("RES", "depth=1");
            assertThat(messages.toString()).contains("AUTO_PUBLISH", "SUCCESS").doesNotContain("sensitive");
        } finally {
            logger.detachAppender(events);
            logger.setLevel(oldLevel);
            events.stop();
        }
    }
}
