package finwallet_api.funding.controller;

import finwallet_api.common.security.UserPrincipal;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.repository.FundingOperationRepository;
import finwallet_api.funding.service.FundingSettlementService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WithdrawalController {

    private final FundingSettlementService settlement;
    private final FundingOperationRepository operations;

    public WithdrawalController(FundingSettlementService settlement, FundingOperationRepository operations) {
        this.settlement = settlement;
        this.operations = operations;
    }

    @PostMapping("/api/withdrawals/{reference}/cancel")
    public FundingResponse cancel(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String reference) {
        return settlement.cancel(principal.id(), reference);
    }

    @GetMapping("/api/admin/withdrawals/review")
    @PreAuthorize("hasRole('ADMIN')")
    public ReviewPage review(@RequestParam(defaultValue = "0") @PositiveOrZero int page,
                             @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        var results = operations.findRequiringReview(PageRequest.of(page, size));
        return new ReviewPage(results.map(FundingResponse::from).getContent(), page, size, results.hasNext());
    }

    public record ReviewPage(List<FundingResponse> items, int page, int size, boolean hasNext) {}
}
