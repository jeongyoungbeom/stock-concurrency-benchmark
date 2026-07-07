package com.project.lock.strategy;

import com.project.lock.repository.StockRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [전략 9] 원자적 UPDATE + 품절 플래그 — 실무의 "첫 방어선".
 *
 * 이전 측정에서 확인했듯 이 시나리오는 트래픽의 95%(1,900/2,000)가 품절 확인이다.
 * 품절이 확정된 순간 플래그를 세우고, 이후 요청은 DB에 도달하기 전에
 * 메모리에서 즉시 차단한다. 성공 경로는 전략 5(원자적 UPDATE) 그대로.
 *
 *   플래그 확인 (메모리, ~ns) → [품절이면 즉시 응답] 
 *                              → [아니면 조건부 원자적 UPDATE → 실패 시 플래그 set]
 *
 * ★ 한계 (멀티 인스턴스): AtomicBoolean은 인스턴스별 로컬 상태다.
 *   실무에서는 Redis 플래그 + 로컬 캐시(TTL) 또는 pub/sub 전파로 확장한다.
 *   — 포트폴리오의 "멀티 인스턴스 로컬 캐시 정합성" 이슈와 정확히 같은 구조의 문제.
 *
 * ★ 재입고 시나리오: 플래그를 내리는(재입고) 경로가 없으면 영구 품절이 된다.
 *   재고 증가 이벤트 시 플래그 해제 로직이 반드시 세트로 필요하다.
 */
@Component
public class SoldOutFlagStrategy extends AbstractDbStrategy {

    private final AtomicBoolean soldOut = new AtomicBoolean(false);
    private final AtomicLong fastPathBlocked = new AtomicLong();

    public SoldOutFlagStrategy(StockRepository stockRepository, PlatformTransactionManager tm) {
        super(stockRepository, tm);
    }

    @Override
    public String name() {
        return "9. Atomic UPDATE + SoldOut Flag";
    }

    @Override
    public int order() {
        return 9;
    }

    @Override
    public void prepare(String productId, int initialStock) {
        super.prepare(productId, initialStock);
        soldOut.set(false); // 새 라운드 = 재입고와 동일한 의미
    }

    @Override
    public boolean decrement(String productId) {
        // 1차 방어선: 메모리 플래그 — DB 왕복 없이 즉시 품절 응답
        if (soldOut.get()) {
            fastPathBlocked.incrementAndGet();
            return false;
        }
        // 성공 경로: 전략 5와 동일한 조건부 원자적 UPDATE
        Integer updated = tx.execute(status -> stockRepository.decrementIfAvailable(productId));
        if (updated != null && updated == 1) {
            return true;
        }
        // affected rows 0 = 재고 소진 확정 → 이후 트래픽 차단
        soldOut.set(true);
        return false;
    }

    /** Retry 컬럼 의미: 플래그로 DB 도달 전에 차단된 요청 수 (클수록 DB 보호 효과 큼) */
    @Override
    public long retryCount() {
        return fastPathBlocked.get();
    }

    @Override
    public void resetMetrics() {
        fastPathBlocked.set(0);
        soldOut.set(false);
    }
}
