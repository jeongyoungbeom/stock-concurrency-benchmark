package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [전략 4] 낙관적 락 — @Version + 재시도.
 *
 * 락을 걸지 않고, 커밋 시점에 version을 비교해 충돌을 감지한다.
 * (UPDATE ... WHERE id = ? AND version = ? → affected rows 0이면 충돌 → 예외)
 *
 * 충돌이 드물면 락 비용이 없어 가장 빠르지만,
 * 이 시나리오(한 행에 동시 요청 집중)처럼 충돌이 극심하면
 * 재시도가 폭증하면서 비관적 락보다 느려지는 역전이 일어난다.
 * → 결과 테이블의 "재시도" 컬럼이 이 비용을 보여준다.
 *
 * 재시도가 소진되면 재고가 남았는데도 실패 처리(기아 상태)될 수 있다.
 * → "남은재고 > 0"으로 관찰된다.
 */
@Component
public class OptimisticLockStrategy extends AbstractDbStrategy {

    private final int maxRetries;
    private final AtomicLong retries = new AtomicLong();

    public OptimisticLockStrategy(StockRepository stockRepository,
                                  PlatformTransactionManager tm,
                                  @Value("${benchmark.optimistic-max-retries:300}") int maxRetries) {
        super(stockRepository, tm);
        this.maxRetries = maxRetries;
    }

    @Override
    public String name() {
        return "4. Optimistic Lock (@Version+retry)";
    }

    @Override
    public int order() {
        return 4;
    }

    @Override
    public boolean decrement(String productId) {
        for (int attempt = 0; attempt < maxRetries; attempt++) {
            try {
                // 시도마다 새 트랜잭션 (버전 검사는 커밋 시점의 flush에서 일어남)
                return Boolean.TRUE.equals(tx.execute(status -> {
                    Stock stock = stockRepository.findByProductId(productId).orElseThrow();
                    return stock.decreaseIfAvailable();
                }));
            } catch (OptimisticLockingFailureException e) {
                retries.incrementAndGet();
                backoff();
            }
        }
        return false; // 재시도 소진 (기아)
    }

    /** 전원이 같은 타이밍에 재충돌하는 라이브락 방지용 랜덤 백오프 */
    private void backoff() {
        try {
            Thread.sleep(0, ThreadLocalRandom.current().nextInt(100_000, 1_000_000)); // 0.1~1ms
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public long retryCount() {
        return retries.get();
    }

    @Override
    public void resetMetrics() {
        retries.set(0);
    }
}
