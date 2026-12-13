package finwallet_api.common.security;

import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Status;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "finwallet.local-readiness-enabled", havingValue = "true")
class LocalReadinessController {
    private final FinwalletDependenciesHealth dependencies;

    private final ApplicationAvailability availability;

    LocalReadinessController(FinwalletDependenciesHealth dependencies, ApplicationAvailability availability) {
        this.dependencies = dependencies;
        this.availability = availability;
    }

    @GetMapping("/health/ready")
    ResponseEntity<Void> readiness() {
        return availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC
                && Status.UP.equals(dependencies.health().getStatus())
                ? ResponseEntity.ok().build() : ResponseEntity.status(503).build();
    }
}
