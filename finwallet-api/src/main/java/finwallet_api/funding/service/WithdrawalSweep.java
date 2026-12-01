package finwallet_api.funding.service;

import finwallet_api.funding.repository.WithdrawalQueries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class WithdrawalSweep {

    private static final Logger log = LoggerFactory.getLogger(WithdrawalSweep.class);

    private final WithdrawalQueries queries;
    private final WithdrawalProperties settings;
    private final FundingSettlementService settlement;

    public WithdrawalSweep(WithdrawalQueries queries, WithdrawalProperties settings, FundingSettlementService settlement) {
        this.queries = queries;
        this.settings = settings;
        this.settlement = settlement;
    }

    @Scheduled(initialDelayString = "${finwallet.withdrawal.sweep-delay}",
               fixedDelayString = "${finwallet.withdrawal.sweep-delay}")
    public void sweep() {
        for (String reference : queries.due(settings.batchSize())) {
            try {
                settlement.expire(reference);
            } catch (RuntimeException failure) {
                // A failed transaction leaves the deadline in place for the next sweep.
                log.warn("Withdrawal sweep could not process {} ({})", reference, failure.getClass().getSimpleName());
            }
        }
    }
}
