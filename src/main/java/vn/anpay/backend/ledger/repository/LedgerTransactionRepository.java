package vn.anpay.backend.ledger.repository;

import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;
import vn.anpay.backend.ledger.entity.LedgerTransaction;

import java.time.Instant;
import java.util.*;

public interface LedgerTransactionRepository extends JpaRepository<LedgerTransaction,UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from LedgerTransaction t where t.id = :id")
    Optional<LedgerTransaction> lockById(@Param("id") UUID id);

    // Lock both rows so a concurrent confirmation or OTP renewal wins cleanly.
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = """
        UPDATE ledger_transactions SET status = 'EXPIRED', updated_at = now()
        WHERE id IN (
            SELECT lt.id FROM ledger_transactions lt
            JOIN transfer_requests tr ON tr.transaction_id = lt.id
            WHERE lt.type = 'UTILITY_DEMO' AND lt.status = 'AUTH_REQUIRED'
              AND tr.recipient_type = 'UTILITY_DEMO' AND tr.expires_at <= now()
            ORDER BY tr.expires_at LIMIT 200
            FOR UPDATE OF lt, tr SKIP LOCKED
        )
        """, nativeQuery = true)
    int expireUtilityPayments();

    Page<LedgerTransaction> findBySenderWalletIdOrReceiverWalletId(UUID sender, UUID receiver, Pageable p);

    interface ActivityGroup {
        String getKind();
        String getService();
        boolean getOutgoing();
        long getUses();
        java.math.BigDecimal getTotal();
    }

    // Same date and amount basis as Flutter's TransactionSummary. A top-up can have
    // no receiver_wallet_id, in which case its payment intent identifies the owner.
    @Query(value = """
        SELECT tx.type AS kind,
               CASE WHEN tx.type = 'UTILITY_DEMO' THEN tx.metadata -> 'order' ->> 'service' END AS service,
               COALESCE(tx.sender_wallet_id = w.id, false) AS outgoing,
               COUNT(*) AS uses, SUM(tx.amount) AS total
        FROM wallets w
        JOIN ledger_transactions tx ON (
            tx.sender_wallet_id = w.id OR tx.receiver_wallet_id = w.id
            OR (tx.type = 'TOP_UP' AND tx.id IN (
                SELECT pi.transaction_id FROM payment_intents pi WHERE pi.user_id = :userId
            ))
        )
        WHERE w.user_id = :userId AND tx.status = 'COMPLETED'
          AND tx.created_at >= :startAt AND tx.created_at < :endAt
        GROUP BY 1, 2, 3
        ORDER BY total DESC, kind, service
        """, nativeQuery = true)
    List<ActivityGroup> summarizeActivity(@Param("userId") UUID userId,
                                          @Param("startAt") Instant startAt,
                                          @Param("endAt") Instant endAt);

    interface UsedPromotion {
        String getTitle();
        long getUses();
        java.math.BigDecimal getDiscount();
        java.math.BigDecimal getCashback();
    }

    // Only a completed checkout counts. Use the amounts recorded at checkout even
    // if the catalog entry has since expired, changed or been removed.
    @Query(value = """
        SELECT COALESCE(p.title, 'Ưu đãi đã áp dụng') AS title, COUNT(*) AS uses,
               COALESCE(SUM(CAST(tx.metadata -> 'quote' ->> 'discount' AS numeric)), 0) AS discount,
               COALESCE(SUM(CAST(tx.metadata -> 'quote' ->> 'cashback' AS numeric)), 0) AS cashback
        FROM wallets w
        JOIN ledger_transactions tx ON tx.sender_wallet_id = w.id
        LEFT JOIN promotions p ON CAST(p.id AS text) = (tx.metadata -> 'order' ->> 'promotionId')
        WHERE w.user_id = :userId AND tx.status = 'COMPLETED' AND tx.type = 'UTILITY_DEMO'
          AND tx.created_at >= :startAt AND tx.created_at < :endAt
          AND NULLIF(tx.metadata -> 'order' ->> 'promotionId', '') IS NOT NULL
        GROUP BY tx.metadata -> 'order' ->> 'promotionId', p.title
        ORDER BY uses DESC, title
        """, nativeQuery = true)
    List<UsedPromotion> summarizePromotions(@Param("userId") UUID userId,
                                            @Param("startAt") Instant startAt,
                                            @Param("endAt") Instant endAt);

    @Query(value = """
        SELECT lt.*
        FROM ledger_transactions lt
        LEFT JOIN payment_intents pi ON pi.transaction_id = lt.id
        LEFT JOIN wallets sw ON sw.id = lt.sender_wallet_id
        LEFT JOIN users su ON su.id = sw.user_id
        LEFT JOIN wallets rw ON rw.id = lt.receiver_wallet_id
        LEFT JOIN users ru ON ru.id = rw.user_id
        WHERE (
            lt.sender_wallet_id = :walletId
            OR lt.receiver_wallet_id = :walletId
            OR pi.user_id = :userId
        )
        AND (
            :txType IS NULL OR :txType = '' OR UPPER(:txType) = 'ALL'
            OR (UPPER(:txType) = 'TRANSFER' AND lt.type IN ('INTERNAL_TRANSFER', 'EXTERNAL_BANK_TRANSFER'))
            OR (UPPER(:txType) = 'TOPUP' AND lt.type = 'TOP_UP')
            OR UPPER(lt.type) = UPPER(:txType)
        )
        AND (
            :direction IS NULL OR :direction = '' OR UPPER(:direction) = 'ALL'
            OR (UPPER(:direction) = 'OUT' AND lt.sender_wallet_id = :walletId)
            OR (UPPER(:direction) = 'IN' AND (lt.receiver_wallet_id = :walletId OR pi.user_id = :userId))
        )
        AND (
            :status IS NULL OR :status = '' OR UPPER(:status) = 'ALL'
            OR UPPER(lt.status) = UPPER(:status)
        )
        AND lt.status IN ('COMPLETED', 'FAILED')
        AND lt.created_at >= :fromAt
        AND lt.created_at <= :toAt
        AND (
            :keyword IS NULL OR :keyword = '' OR
            LOWER(lt.reference) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.description, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.provider, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.provider_reference, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(sw.wallet_code, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(rw.wallet_code, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(su.full_name, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(ru.full_name, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'bankName', '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'accountName', '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'accountNumber', '')) LIKE LOWER(CONCAT('%', :keyword, '%'))
        )
        ORDER BY lt.created_at DESC, lt.id DESC
        """,
            countQuery = """
        SELECT COUNT(DISTINCT lt.id)
        FROM ledger_transactions lt
        LEFT JOIN payment_intents pi ON pi.transaction_id = lt.id
        LEFT JOIN wallets sw ON sw.id = lt.sender_wallet_id
        LEFT JOIN users su ON su.id = sw.user_id
        LEFT JOIN wallets rw ON rw.id = lt.receiver_wallet_id
        LEFT JOIN users ru ON ru.id = rw.user_id
        WHERE (
            lt.sender_wallet_id = :walletId
            OR lt.receiver_wallet_id = :walletId
            OR pi.user_id = :userId
        )
        AND (
            :txType IS NULL OR :txType = '' OR UPPER(:txType) = 'ALL'
            OR (UPPER(:txType) = 'TRANSFER' AND lt.type IN ('INTERNAL_TRANSFER', 'EXTERNAL_BANK_TRANSFER'))
            OR (UPPER(:txType) = 'TOPUP' AND lt.type = 'TOP_UP')
            OR UPPER(lt.type) = UPPER(:txType)
        )
        AND (
            :direction IS NULL OR :direction = '' OR UPPER(:direction) = 'ALL'
            OR (UPPER(:direction) = 'OUT' AND lt.sender_wallet_id = :walletId)
            OR (UPPER(:direction) = 'IN' AND (lt.receiver_wallet_id = :walletId OR pi.user_id = :userId))
        )
        AND (
            :status IS NULL OR :status = '' OR UPPER(:status) = 'ALL'
            OR UPPER(lt.status) = UPPER(:status)
        )
        AND lt.status IN ('COMPLETED', 'FAILED')
        AND lt.created_at >= :fromAt
        AND lt.created_at <= :toAt
        AND (
            :keyword IS NULL OR :keyword = '' OR
            LOWER(lt.reference) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.description, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.provider, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.provider_reference, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(sw.wallet_code, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(rw.wallet_code, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(su.full_name, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(ru.full_name, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'bankName', '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'accountName', '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR
            LOWER(COALESCE(lt.metadata ->> 'accountNumber', '')) LIKE LOWER(CONCAT('%', :keyword, '%'))
        )
        """,
            nativeQuery = true)
    Page<LedgerTransaction> searchForUser(
            @Param("userId") UUID userId,
            @Param("walletId") UUID walletId,
            @Param("txType") String txType,
            @Param("direction") String direction,
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("fromAt") Instant fromAt,
            @Param("toAt") Instant toAt,
            Pageable pageable
    );
}
