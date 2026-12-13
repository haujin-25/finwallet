package finwallet_api.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;

class ReadinessHealthTest {
    @Test
    void redisFailureReportsDownWithoutExceptionDetails() {
        var redis = mock(RedisConnectionFactory.class);
        when(redis.getConnection()).thenThrow(new DataAccessResourceFailureException("synthetic-private-info"));
        var probe = new FinwalletDependenciesHealth(mock(DataSource.class), redis);

        assertThat(probe.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(probe.health().getDetails()).isEmpty();
        var availability = mock(ApplicationAvailability.class);
        when(availability.getReadinessState()).thenReturn(ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(new LocalReadinessController(probe, availability).readiness().getStatusCode().value()).isEqualTo(503);
    }
}
