package finwallet_api.funding.controller;

import finwallet_api.common.security.UserPrincipal;
import finwallet_api.funding.dto.RefundRequest;
import finwallet_api.funding.dto.RefundResponse;
import finwallet_api.funding.service.RefundService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class RefundController {

    private final RefundService refunds;

    public RefundController(RefundService refunds) {
        this.refunds = refunds;
    }

    @PostMapping("/api/funding/{reference}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    public RefundResponse refund(@PathVariable String reference, @Valid @RequestBody RefundRequest request,
                                 @AuthenticationPrincipal UserPrincipal user) {
        return refunds.refundDeposit(user.id(), reference, request);
    }

    @PostMapping("/api/admin/funding/{reference}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public RefundResponse returnPayout(@PathVariable String reference, @Valid @RequestBody RefundRequest request,
                                       @AuthenticationPrincipal UserPrincipal user) {
        return refunds.returnPayout(user.id(), reference, request);
    }

    @GetMapping("/api/refunds/{reference}")
    public RefundResponse get(@PathVariable String reference, @AuthenticationPrincipal UserPrincipal user) {
        return refunds.get(user.id(), reference);
    }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Void> unavailable(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).build();
    }
}
