package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.ThreadLocalRandom;

/**
 * [전략 6] 카운터 샤딩 — 핫 로우 분산.
 *
 * 재고 100을 N개 행(shard)으로 쪼개고, 요청은 랜덤 샤드에서 차감을 시도한다.
 * 행 하나에 몰리던 경합이 1/N로 줄어 락 대기 시간이 감소한다.
 * 차감 자체는 전략 5와 같은 조건부 원자적 UPDATE를 사용.
 *
 * 트레이드오프:
 *  - 자기 샤드가 소진되면 다른 샤드를 순회해야 함 → 재고 막바지에 시도 횟수 증가
 *  - "전체 품절" 판정에 최악 N번의 UPDATE 시도가 필요
 *  → 결과 테이블의 "재시도" 컬럼(추가 샤드 시도 횟수)으로 관찰된다.
 */
@Component
public class ShardedCounterStrategy extends AbstractDbStrategy {

    private final int shards;
    private final java.util.concurrent.atomic.AtomicLong extraAttempts = new java.util.concurrent.atomic.AtomicLong();

    public ShardedCounterStrategy(StockRepository stockRepository,
                                  PlatformTransactionManager tm,
                                  @Value("${benchmark.shards:10}") int shards) {
        super(stockRepository, tm);
        this.shards = shards;
    }

    @Override
    public String name() {
        return "6. Sharded Counter (" + shards + " shards)";
    }

    @Override
    public int order() {
        return 6;
    }

    /** 재고를 N개 샤드 행으로 균등 분할해서 세팅 */
    @Override
    public void prepare(String productId, int initialStock) {
        int base = initialStock / shards;
        int remainder = initialStock % shards;
        tx.executeWithoutResult(status -> {
            for (int i = 0; i < shards; i++) {
                int qty = base + (i < remainder ? 1 : 0);
                stockRepository.save(new Stock(shardId(productId, i), qty));
            }
        });
    }

    @Override
    public boolean decrement(String productId) {
        int start = ThreadLocalRandom.current().nextInt(shards);
        for (int i = 0; i < shards; i++) {
            String shard = shardId(productId, (start + i) % shards);
            Integer updated = tx.execute(status -> stockRepository.decrementIfAvailable(shard));
            if (updated != null && updated == 1) {
                return true;
            }
            extraAttempts.incrementAndGet(); // 소진된 샤드를 만나 다음 샤드로 넘어감
        }
        return false; // 모든 샤드 소진 = 진짜 품절
    }

    private String shardId(String productId, int index) {
        return productId + ":shard:" + index;
    }

    @Override
    public long retryCount() {
        return extraAttempts.get();
    }

    @Override
    public void resetMetrics() {
        extraAttempts.set(0);
    }

    // currentStock은 부모 구현(prefix 합계) 그대로 사용 → 샤드 전체 합이 조회된다
}
