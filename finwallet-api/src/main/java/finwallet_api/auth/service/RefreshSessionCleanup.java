package finwallet_api.auth.service;

import finwallet_api.auth.repository.RefreshSessionRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RefreshSessionCleanup {

    private final RefreshSessionRepository sessions;

    RefreshSessionCleanup(RefreshSessionRepository sessions) {
        this.sessions = sessions;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    void purge() {
        sessions.purgeExpiredBatch();
    }
}
