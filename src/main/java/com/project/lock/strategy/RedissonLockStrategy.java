package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [전략 8] Redisson 분산락 — 올리브영 재고 시스템이 실제로 쓰는 방식.
 *
 * synchronized(전략 2)의 분산 버전: 락의 위치를 JVM에서 Redis로 옮겨
 * 여러 인스턴스가 같은 락을 공유한다 → 스케일아웃해도 정합성 유지.
 *
 * tryLock(waitTime, leaseTime)을 사용:
 *  - waitTime: 락 대기 최대 시간. 초과 시 실패를 빠르게 반환 (올리브영이 lock() 대신
 *    tryLock을 선택한 이유 — 무한 대기로 스레드가 쌓이는 것을 방지)
 *  - leaseTime: 락 자동 해제 시간. 락 보유 중 인스턴스가 죽어도 데드락 방지.
 *
 * ★ 전략 2와 같은 함정 주의: 커밋이 락 해제보다 먼저여야 한다.
 *   TransactionTemplate을 lock~unlock "안쪽"에 두어 [락 → 트랜잭션 → 커밋 → 언락] 순서 보장.
 *   (@Transactional 프록시였다면 언락 후 커밋되어 분산락을 걸고도 정합성이 깨진다)
 */
@Component
public class RedissonLockStrategy extends AbstractDbStrategy {

    private static final long WAIT_SECONDS = 30; // 벤치마크 전 요청이 완주하도록 넉넉히
    private static final long LEASE_SECONDS = 3;

    private final RedissonClient redisson;
    private final AtomicLong lockWaitTimeouts = new AtomicLong();

    public RedissonLockStrategy(StockRepository stockRepository,
                                PlatformTransactionManager tm,
                                RedissonClient redisson) {
        super(stockRepository, tm);
        this.redisson = redisson;
    }

    @Override
    public String name() {
        return "8. Redisson Distributed Lock";
    }

    @Override
    public int order() {
        return 8;
    }

    @Override
    public boolean decrement(String productId) {
        RLock lock = redisson.getLock("lock:stock:" + productId);
        try {
            if (!lock.tryLock(WAIT_SECONDS, LEASE_SECONDS, TimeUnit.SECONDS)) {
                lockWaitTimeouts.incrementAndGet(); // 락 대기 초과 → 실패 응답
                return false;
            }
            try {
                // 락 확보 상태이므로 read-modify-write도 안전 (전략 2와 동일 로직)
                return Boolean.TRUE.equals(tx.execute(status -> {
                    Stock stock = stockRepository.findByProductId(productId).orElseThrow();
                    int current = stock.getQuantity();
                    if (current <= 0) {
                        return false;
                    }
                    stockRepository.overwriteQuantity(productId, current - 1);
                    return true;
                })); // ← 커밋 완료 후에
            } finally {
                lock.unlock(); // ← 언락 (순서 보장됨)
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Retry 컬럼 의미: 락 대기 시간 초과로 실패한 요청 수 */
    @Override
    public long retryCount() {
        return lockWaitTimeouts.get();
    }

    @Override
    public void resetMetrics() {
        lockWaitTimeouts.set(0);
    }
}
