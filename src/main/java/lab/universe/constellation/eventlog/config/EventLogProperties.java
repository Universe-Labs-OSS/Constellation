package lab.universe.constellation.eventlog.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("constellation.eventlog")
public record EventLogProperties(boolean enabled, @DefaultValue Jdbc jdbc) {
    public record Jdbc(boolean enabled, String dataSourceBean, String schema,
            @DefaultValue("500") int batchSize, @DefaultValue("100ms") Duration flushInterval,
            @DefaultValue("10000") int queueCapacity, @DefaultValue("10s") Duration shutdownTimeout) {
        public Jdbc {
            if (batchSize < 1 || queueCapacity < 1 || flushInterval.isNegative() || flushInterval.isZero()
                    || shutdownTimeout.toMillis() < 1) {
                throw new IllegalArgumentException("Event log batch, queue and timeout values must be positive");
            }
            if (schema != null && !schema.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("Invalid event log schema");
            }
        }
    }
}
