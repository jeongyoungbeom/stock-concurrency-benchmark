package com.project.lock.strategy;

import com.project.lock.repository.StockRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * [전략 5] 조건부 원자적 UPDATE.
 *
 * UPDATE stock SET quantity = quantity - 1
 *  WHERE product_id = ? AND quantity > 0
 *
 * 조회-검증-차감 3단계를 DB 한 문장으로 축소했다.
 * UPDATE 문 하나는 원자적이므로 애플리케이션 레벨 race condition이 사라지고,
 * affected rows(0/1)가 곧 품절/성공 판정이 된다.
 *
 * ★ 학습 포인트: "락을 안 걸었다"는 건 명시적 락이 없다는 뜻일 뿐,
 *   DB는 UPDATE 실행 중 해당 행에 배타적 행 락을 잡는다.
 *   다만 락 보유 시간이 "문장 실행 + 커밋"으로 극도로 짧아
 *   비관적 락(조회~커밋 전체 구간 보유)보다 훨씬 빠르다.
 */
@Component
public class AtomicUpdateStrategy extends AbstractDbStrategy {

    public AtomicUpdateStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        super(stockRepository, tm);
    }

    @Override
    public String name() {
        return "5. Atomic UPDATE (conditional)";
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public boolean decrement(String productId) {
        Integer updated = tx.execute(status -> stockRepository.decrementIfAvailable(productId));
        return updated != null && updated == 1;
    }
}
