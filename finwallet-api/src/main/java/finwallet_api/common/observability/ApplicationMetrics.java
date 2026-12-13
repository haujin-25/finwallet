package finwallet_api.common.observability;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.config.MeterFilter;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ApplicationMetrics {
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE",
            "OPTIONS", "TRACE", "CONNECT");
    private static final Set<String> REDIS_TAGS = Set.of("db.operation", "db.system");
    private static final Set<String> HTTP_TAGS = Set.of("method", "uri", "status", "outcome");

    @Bean
    MeterFilter safeProtocolLabels() {
        return new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                if (id.getName().equals("lettuce") || id.getName().startsWith("lettuce.")) {
                    var tags = Tags.of(id.getTags().stream()
                            .filter(tag -> REDIS_TAGS.contains(tag.getKey())).toList());
                    String error = id.getTag("error");
                    if (error != null) tags = tags.and("error", "none".equals(error) ? "none" : "failure");
                    return id.replaceTags(tags);
                }
                if (!id.getName().startsWith("http.server.requests")) return id;
                var tags = Tags.of(id.getTags().stream().filter(tag -> HTTP_TAGS.contains(tag.getKey())).toList());
                String method = id.getTag("method");
                if (method != null && !METHODS.contains(method)) {
                    tags = Tags.of(tags.stream().filter(tag -> !tag.getKey().equals("method")).toList())
                            .and("method", "UNKNOWN");
                }
                return id.replaceTags(tags);
            }
        };
    }
}
