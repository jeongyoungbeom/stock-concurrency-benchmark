package com.project.lock.strategy;

import com.project.lock.domain.Stock;
import com.project.lock.repository.StockRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * [전략 1] 무락 (read-modify-write) — 베이스라인.
 *
 * 조회 → 검증 → 계산된 값 덮어쓰기. 아무 동시성 제어가 없다.
 * 두 스레드가 동시에 quantity=100을 읽으면 둘 다 99를 써서
 * 성공 응답은 2건인데 재고는 1만 줄어드는 lost update가 발생한다.
 * → 결과 테이블에서 "오버셀" 수치로 확인된다.
 */
@Component
public class NoLockStrategy extends AbstractDbStrategy {

    public NoLockStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        super(stockRepository, tm);
    }

    @Override
    public String name() {
        return "1. NoLock (read-modify-write)";
    }

    @Override
    public int order() {
        return 1;
    }

    @Override
    public boolean decrement(String productId) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            Stock stock = stockRepository.findByProductId(productId).orElseThrow();
            int current = stock.getQuantity();
            if (current <= 0) {
                return false;
            }
            // 조회 시점 값 기반의 맹목적 덮어쓰기 → race condition의 근원
            stockRepository.overwriteQuantity(productId, current - 1);
            return true;
        }));
    }
}
