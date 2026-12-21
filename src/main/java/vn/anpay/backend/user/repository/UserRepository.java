package vn.anpay.backend.user.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import vn.anpay.backend.user.entity.User;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {
    int SESSION_IDLE_MINUTES = 5;

    Optional<User> findByEmailIgnoreCase(String email);
    Optional<User> findByPhone(String phone);
    Optional<User> findByPhoneNormalized(String phoneNormalized);
    Optional<User> findByFirebasePhoneUid(String firebasePhoneUid);
    @Query("select u.fullName from User u where u.id = :id")
    Optional<String> findFullNameById(@Param("id") UUID id);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByPhone(String phone);
    boolean existsByPhoneNormalized(String phoneNormalized);
    List<User> findAllByStatus(String status);
    @Query(value = """
            SELECT EXISTS (
                SELECT 1
                FROM active_session_deadlines d
                JOIN users u ON u.id = d.user_id AND u.active_session_id = d.session_id
                WHERE d.user_id = :id AND d.session_id = :sessionId
                  AND u.status = 'ACTIVE' AND d.expires_at > statement_timestamp()
            )
            """, nativeQuery = true)
    boolean isSessionActive(@Param("id") UUID id, @Param("sessionId") UUID sessionId);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO active_session_deadlines (user_id, session_id, expires_at)
            VALUES (:id, :sessionId, statement_timestamp() + make_interval(mins => :minutes))
            ON CONFLICT (user_id) DO UPDATE
            SET session_id = EXCLUDED.session_id, expires_at = EXCLUDED.expires_at
            """, nativeQuery = true)
    void startSessionDeadline(@Param("id") UUID id, @Param("sessionId") UUID sessionId,
                              @Param("minutes") int minutes);

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE active_session_deadlines d
            SET expires_at = GREATEST(
                d.expires_at, statement_timestamp() + make_interval(mins => :minutes)
            )
            FROM users u
            WHERE d.user_id = :id AND d.session_id = :sessionId
              AND u.id = d.user_id AND u.active_session_id = d.session_id
              AND u.status = 'ACTIVE' AND d.expires_at > statement_timestamp()
            """, nativeQuery = true)
    int extendSessionDeadline(@Param("id") UUID id, @Param("sessionId") UUID sessionId,
                              @Param("minutes") int minutes);

    @Modifying
    @Query(value = """
            DELETE FROM active_session_deadlines WHERE user_id = :id AND session_id = :sessionId
            """, nativeQuery = true)
    void removeSessionDeadline(@Param("id") UUID id, @Param("sessionId") UUID sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> lockById(@Param("id") UUID id);
}
