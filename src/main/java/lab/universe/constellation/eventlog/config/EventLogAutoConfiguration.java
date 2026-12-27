package lab.universe.constellation.eventlog.config;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.adapter.in.aop.*;
import lab.universe.constellation.eventlog.adapter.out.jdbc.*;
import lab.universe.constellation.eventlog.application.service.*;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@AutoConfiguration
@ConditionalOnProperty(prefix = "constellation.eventlog", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(EventLogProperties.class)
public class EventLogAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    EventIdGenerator eventLogIdGenerator() {
        return EventIdGenerator.uuid();
    }

    @Bean
    EventTraceContext eventLogTraceContext() {
        return new EventTraceContext();
    }

    @Bean
    EventLogMetrics eventLogMetrics() {
        return new EventLogMetrics();
    }

    @Bean
    EventTraceAspect eventLogTraceAspect(EventTraceContext context, EventIdGenerator generator,
            ObjectProvider<Clock> clocks, EventLogMetrics metrics) {
        return new EventTraceAspect(context, generator, clocks.getIfUnique(Clock::systemUTC), metrics);
    }

    @Bean
    @Profile("local")
    EventCallLoggingAspect eventCallLoggingAspect(EventTraceContext context) {
        return new EventCallLoggingAspect(new EventLogValueFormatter(), context);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "constellation.eventlog.jdbc", name = "enabled", havingValue = "true")
    static class JdbcConfiguration {
        @Bean
        JdbcEventExecutionLogAdapter eventLogJdbcAdapter(EventLogProperties properties, ListableBeanFactory beans,
                ObjectProvider<DataSource> sources, ObjectProvider<EventLogSqlDialect> dialects) throws java.sql.SQLException {
            var settings = properties.jdbc();
            var source = settings.dataSourceBean() == null ? sources.getIfUnique()
                    : beans.getBean(settings.dataSourceBean(), DataSource.class);
            if (source == null) throw new IllegalStateException("Set constellation.eventlog.jdbc.data-source-bean");
            var dialect = dialects.getIfAvailable();
            if (dialect == null) {
                try (var connection = source.getConnection()) {
                    dialect = EventLogSqlDialect.forDatabase(connection.getMetaData().getDatabaseProductName());
                }
            }
            return new JdbcEventExecutionLogAdapter(source, dialect, settings.schema());
        }

        @Bean(destroyMethod = "close")
        EventLogWriter eventLogWriter(JdbcEventExecutionLogAdapter port, EventLogProperties properties,
                EventLogMetrics metrics) {
            var settings = properties.jdbc();
            return new EventLogWriter(port, metrics, settings.queueCapacity(), settings.batchSize(),
                    settings.flushInterval(), settings.shutdownTimeout());
        }

        @Bean
        EventLoggingAspect eventLoggingAspect(EventTraceContext context, EventLogWriter writer,
                ObjectProvider<Clock> clocks, ObjectProvider<ErrorDetailProtector> protectors, EventLogMetrics metrics) {
            var service = new RecordEventExecutionService(writer, clocks.getIfUnique(Clock::systemUTC),
                    protectors.getIfAvailable(), metrics);
            return new EventLoggingAspect(context, service, metrics);
        }
    }
}
