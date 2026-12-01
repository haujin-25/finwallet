package finwallet_api.wallet.repository;

import finwallet_api.wallet.entity.Wallet;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WalletRepository extends JpaRepository<Wallet, Long> {

    Optional<Wallet> findByUserId(Long userId);

    @Query("SELECT w.id FROM Wallet w WHERE w.userId = :userId")
    Optional<Long> findIdByUserId(@Param("userId") Long userId);

    boolean existsByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM Wallet w WHERE w.id = :id")
    Optional<Wallet> findByIdWithLock(@Param("id") Long id);

    @Query(value = "SELECT * FROM wallets WHERE id = :id FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<Wallet> tryLockById(@Param("id") Long id);
}
