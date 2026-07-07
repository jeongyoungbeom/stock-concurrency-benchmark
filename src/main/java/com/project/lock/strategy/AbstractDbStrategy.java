package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DB 기반 전략들의 공통 부모.
 * 프록시 기반 @Transactional 대신 TransactionTemplate을 쓰는 이유:
 * 1) 전략 메서드가 벤치마크 스레드에서 직접 호출되므로 트랜잭션 경계를 코드로 명확히 통제
 * 2) synchronized 전략에서 "락 해제 후 커밋" 문제를 피하려면 트랜잭션을 락 안쪽에 명시적으로 둬야 함
 */
public abstract class AbstractDbStrategy implements StockDecrementStrategy {

    protected final StockRepository stockRepository;
    protected final TransactionTemplate tx;

    protected AbstractDbStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        this.stockRepository = stockRepository;
        this.tx = new TransactionTemplate(tm);
    }

    @Override
    public void prepare(String productId, int initialStock) {
        tx.executeWithoutResult(status -> stockRepository.save(new Stock(productId, initialStock)));
    }

    @Override
    public long currentStock(String productId) {
        return stockRepository.totalQuantityByPrefix(productId);
    }
}
