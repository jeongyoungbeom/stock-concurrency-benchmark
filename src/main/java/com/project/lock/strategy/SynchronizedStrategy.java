package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * [전략 2] synchronized — JVM 레벨 뮤텍스.
 *
 * 무락과 완전히 같은 read-modify-write 로직을 synchronized로만 감쌌다.
 * 단일 JVM에서는 정합성이 지켜지지만, 인스턴스를 2개 이상 띄우는 순간 깨진다.
 *
 * ★ 유명한 함정: synchronized + @Transactional 조합.
 *   프록시 기반 @Transactional은 "메서드 종료 후" 커밋한다.
 *   즉 synchronized 락은 메서드 끝에서 풀리고, 커밋은 그 바깥에서 일어나므로
 *   락 해제 ~ 커밋 사이 틈에 다른 스레드가 커밋 전의 옛 값을 읽는다.
 *   여기서는 TransactionTemplate을 synchronized 블록 "안쪽"에 두어
 *   커밋까지 락 범위에 포함시켰다. (그래서 단일 JVM에선 정확히 동작)
 */
@Component
public class SynchronizedStrategy extends AbstractDbStrategy {

    private final Object lock = new Object();

    public SynchronizedStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        super(stockRepository, tm);
    }

    @Override
    public String name() {
        return "2. synchronized (JVM mutex)";
    }

    @Override
    public int order() {
        return 2;
    }

    @Override
    public boolean decrement(String productId) {
        synchronized (lock) {
            // 트랜잭션 시작~커밋 전체가 락 안에서 수행된다
            return Boolean.TRUE.equals(tx.execute(status -> {
                Stock stock = stockRepository.findByProductId(productId).orElseThrow();
                int current = stock.getQuantity();
                if (current <= 0) {
                    return false;
                }
                stockRepository.overwriteQuantity(productId, current - 1);
                return true;
            }));
        }
    }
}
