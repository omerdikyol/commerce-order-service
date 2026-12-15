package com.commerce.orderservice.ledger.repository;

import com.commerce.orderservice.ledger.entity.LedgerAccount;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, Long> {

    Optional<LedgerAccount> findByCode(String code);

    @Query("SELECT a.id FROM LedgerAccount a WHERE a.code = :code")
    Optional<Long> findIdByCode(@Param("code") String code);

    Optional<LedgerAccount> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM LedgerAccount a WHERE a.id IN :ids ORDER BY a.id ASC")
    List<LedgerAccount> findAllByIdInForUpdate(@Param("ids") Collection<Long> ids);

    @Query("SELECT COALESCE(SUM(a.balance), 0) FROM LedgerAccount a")
    BigDecimal sumAllBalances();
}
