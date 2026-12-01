package finwallet_api.user.repository;

import finwallet_api.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);

    @Query(value = """
            SELECT id FROM users WHERE id = :id AND password_hash = :hash AND status = 'ACTIVE' FOR SHARE
            """, nativeQuery = true)
    Optional<Long> lockCurrentCredentials(@Param("id") long userId, @Param("hash") String verifiedHash);

    boolean existsByEmail(String email);
}