package finwallet_api.funding.provider;

import org.springframework.stereotype.Component;

@Component
public class SimulatedPaymentProvider implements PaymentProvider {

    public static final String ID = "SIMULATOR";
    public static final String MERCHANT = "FINWALLET_SIM";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Confirmation verify(Instruction instruction, Evidence evidence) {
        if (!(evidence instanceof Simulation simulation) || simulation.scenario() == null) {
            return Confirmation.withoutEvidence(Verification.UNVERIFIED);
        }
        Scenario scenario = simulation.scenario();
        if (scenario == Scenario.TIMEOUT) {
            return Confirmation.withoutEvidence(Verification.UNAVAILABLE);
        }
        return new Confirmation(instruction.transactionReference(), instruction.transactionReference() + ":" + scenario,
                instruction.amount(), instruction.currency(), instruction.direction(), instruction.merchantAccount(),
                instruction.createdAt(), Verification.VERIFIED,
                scenario == Scenario.SUCCESS ? Outcome.SUCCESS : Outcome.DEFINITIVE_FAILURE);
    }

    public record Simulation(Scenario scenario) implements Evidence {}
}
