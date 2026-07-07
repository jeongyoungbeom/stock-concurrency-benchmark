package com.project.lock.repository;

import com.project.lock.domain.Stock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface StockRepository extends JpaRepository<Stock, Long> {

    Optional<Stock> findByProductId(String productId);

    /**
     * 비관적 락: SELECT ... FOR UPDATE
     * 트랜잭션이 끝날 때까지 해당 행에 대한 다른 트랜잭션의 접근을 막는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Stock s where s.productId = :productId")
    Optional<Stock> findByProductIdForUpdate(@Param("productId") String productId);

    /**
     * 조건부 원자적 UPDATE: 조회-검증-차감을 DB 한 문장으로 축소.
     * UPDATE 문 자체가 원자적이므로 affected rows(반환값)가 1이면 차감 성공, 0이면 재고 소진.
     */
    @Modifying
    @Query("update Stock s set s.quantity = s.quantity - 1 where s.productId = :productId and s.quantity > 0")
    int decrementIfAvailable(@Param("productId") String productId);

    /**
     * 무락/synchronized 전략용 "맹목적 덮어쓰기".
     * 조회 시점 값 기반으로 계산한 결과를 조건 없이 덮어쓴다 → lost update 재현용.
     * JPQL 벌크 UPDATE는 @Version 검사를 우회하므로 낙관적 락도 개입하지 않는다.
     */
    @Modifying
    @Query("update Stock s set s.quantity = :quantity where s.productId = :productId")
    int overwriteQuantity(@Param("productId") String productId, @Param("quantity") int quantity);

    /**
     * 검증용: productId가 prefix로 시작하는 모든 행의 재고 합.
     * 단일 행 전략은 자기 자신, 샤딩 전략은 전체 샤드 합계가 나온다.
     */
    @Query("select coalesce(sum(s.quantity), 0) from Stock s where s.productId like concat(:prefix, '%')")
    long totalQuantityByPrefix(@Param("prefix") String prefix);
}
