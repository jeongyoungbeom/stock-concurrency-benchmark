package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * [전략 3] 비관적 락 — SELECT ... FOR UPDATE.
 *
 * 조회 시점에 행 락을 잡아 트랜잭션 종료(커밋)까지 유지한다.
 * 정합성은 완벽하지만, 모든 요청이 한 행의 락을 두고 줄을 서므로
 * 처리량은 "락 보유 시간의 역수"로 수렴하고 p99 지연이 크게 늘어난다.
 * 관전 포인트: 커넥션 풀(50) < 스레드(100) 상황에서 풀 대기까지 겹치는 것.
 */
@Component
public class PessimisticLockStrategy extends AbstractDbStrategy {

    public PessimisticLockStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        super(stockRepository, tm);
    }

    @Override
    public String name() {
        return "3. Pessimistic Lock (FOR UPDATE)";
    }

    @Override
    public int order() {
        return 3;
    }

    @Override
    public boolean decrement(String productId) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            Stock stock = stockRepository.findByProductIdForUpdate(productId).orElseThrow();
            // 락을 잡은 상태이므로 검증-차감이 안전. 커밋 시 더티체킹으로 UPDATE.
            return stock.decreaseIfAvailable();
        }));
    }
}
