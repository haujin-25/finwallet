package finwallet_api.funding.provider;

import finwallet_api.funding.entity.FundingType;
import java.time.Instant;

/** A trusted adapter is selected from the persisted instruction. Its input is still untrusted. */
public interface PaymentProvider {

    String id();

    /**
     * Verify provider-specific signatures or use an authenticated provider API before returning VERIFIED.
     * Never derive the verification status or confirmation facts from caller assertions.
     * This runs outside the wallet-writing transaction.
     */
    Confirmation verify(Instruction instruction, Evidence evidence);

    interface Evidence {}

    enum Scenario { SUCCESS, FAILURE, TIMEOUT }

    enum Verification { VERIFIED, UNVERIFIED, UNAVAILABLE }

    enum Outcome { SUCCESS, DEFINITIVE_FAILURE, PROCESSING }

    record Instruction(String providerId, String transactionReference, long amount, String currency,
                       FundingType direction, String merchantAccount, Instant createdAt, String originalTransactionReference) {
        public Instruction(String providerId, String transactionReference, long amount, String currency,
                           FundingType direction, String merchantAccount, Instant createdAt) {
            this(providerId, transactionReference, amount, currency, direction, merchantAccount, createdAt, null);
        }
    }

    record Confirmation(String transactionReference, String eventId, long amount, String currency,
                        FundingType direction, String merchantAccount, Instant occurredAt,
                        Verification verification, Outcome outcome, String originalTransactionReference) {
        public Confirmation(String transactionReference, String eventId, long amount, String currency,
                            FundingType direction, String merchantAccount, Instant occurredAt,
                            Verification verification, Outcome outcome) {
            this(transactionReference, eventId, amount, currency, direction, merchantAccount, occurredAt,
                    verification, outcome, null);
        }

        public static Confirmation withoutEvidence(Verification verification) {
            if (verification == Verification.VERIFIED) {
                throw new IllegalArgumentException("Verified confirmations must contain evidence");
            }
            return new Confirmation(null, null, 0, null, null, null, null, verification, null);
        }
    }
}
