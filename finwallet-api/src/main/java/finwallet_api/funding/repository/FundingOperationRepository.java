package finwallet_api.funding.repository;

import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FundingOperationRepository extends JpaRepository<FundingOperation, Long> {

    Optional<FundingOperation> findByWalletIdAndOperationTypeAndIdempotencyKeyAndOriginalFundingIdIsNull(
            Long walletId, FundingType type, String key);

    @Query(value = """
            SELECT coalesce(sum(amount), 0) FROM funding_operations
            WHERE original_funding_id = :id AND status IN ('PENDING', 'COMPLETED')
            """, nativeQuery = true)
    BigDecimal refundedOrPending(@Param("id") Long originalId);

    Optional<FundingOperation> findByOriginalFundingIdAndIdempotencyKey(Long originalId, String key);

    Optional<FundingOperation> findByReference(String reference);

    Optional<FundingOperation> findByWalletIdAndReference(Long walletId, String reference);

    @Query("""
            select operation from FundingOperation operation
            where operation.withdrawalState = finwallet_api.funding.entity.WithdrawalState.UNKNOWN
            order by operation.reviewRequiredAt, operation.id
            """)
    Slice<FundingOperation> findRequiringReview(Pageable page);

    @Query("select operation.walletId from FundingOperation operation where operation.reference = :reference")
    Optional<Long> findWalletIdByReference(@Param("reference") String reference);
}
