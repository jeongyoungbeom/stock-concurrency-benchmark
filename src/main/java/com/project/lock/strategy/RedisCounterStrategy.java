package com.project.lock.strategy;

import com.project.lock.repository.StockRepository;
import jakarta.annotation.PreDestroy;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * [전략 7] Redis 원자 카운터 + 비동기 DB 반영 — 실무 하이브리드 구조.
 *
 *   요청 → [Redis Lua: 재고>0이면 DECR (원자적, 락 없음)] → 즉시 성공/품절 응답
 *                  ↓ (성공 건만)
 *            단일 워커 스레드 → DB 원자적 UPDATE (비동기, 사용자 지연과 무관)
 *
 * 핵심: "사용자가 기다리는 판정"은 인메모리 원자 연산으로,
 *       "기다릴 필요 없는 영속화"는 비동기로 분리한다.
 *       분산락이 아니다 — Redis는 단일 스레드라 Lua 스크립트 하나가 통째로 원자적이고
 *       락 대기 자체가 존재하지 않는다.
 *
 * 트레이드오프 (꼬리질문 대비):
 *  - Redis 장애 시 카운터 유실 → AOF 영속화 or DB 재고로 재구성 전략 필요
 *  - Redis 성공 후 후속 실패 → INCR 보상 트랜잭션 필요 (Saga의 축소판)
 *  - Redis-DB 정합성 갭은 "최종적 일관성" → currentStock()에서 워커 드레인을 기다린 뒤
 *    DB 기준으로 검증하고, Redis 값과의 차이를 로그로 확인한다.
 */
@Component
public class RedisCounterStrategy extends AbstractDbStrategy {

    private static final Logger log = LoggerFactory.getLogger(RedisCounterStrategy.class);

    /** 재고 > 0 이면 DECR 하고 1, 아니면 0 — 스크립트 전체가 원자적으로 실행됨 */
    private static final String DECREMENT_IF_AVAILABLE_LUA = """
            local stock = tonumber(redis.call('GET', KEYS[1]) or '0')
            if stock > 0 then
                redis.call('DECR', KEYS[1])
                return 1
            else
                return 0
            end
            """;

    private final RedissonClient redisson;
    /** DB 반영 워커: 단일 스레드라 DB 쓰기가 자연 직렬화되어 경합이 없다 */
    private final ExecutorService dbWriter = Executors.newSingleThreadExecutor();
    private final AtomicLong pendingDbWrites = new AtomicLong();

    public RedisCounterStrategy(StockRepository stockRepository,
                                PlatformTransactionManager tm,
                                RedissonClient redisson) {
        super(stockRepository, tm);
        this.redisson = redisson;
    }

    @Override
    public String name() {
        return "7. Redis Counter + Async DB";
    }

    @Override
    public int order() {
        return 7;
    }

    @Override
    public void prepare(String productId, int initialStock) {
        awaitDrain(5_000); // 이전 라운드(워밍업)의 잔여 비동기 쓰기 정리
        super.prepare(productId, initialStock);              // DB: 진실의 원천
        redisson.getAtomicLong(counterKey(productId)).set(initialStock); // Redis: 판정용 카운터
    }

    @Override
    public boolean decrement(String productId) {
        Long result = redisson.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                DECREMENT_IF_AVAILABLE_LUA,
                RScript.ReturnType.INTEGER,
                List.of(counterKey(productId)));

        if (result == null || result != 1) {
            return false; // 품절 — DB 근처에도 안 가고 판정 종료
        }

        // 성공 건만 DB에 비동기 반영 (사용자 응답은 이미 나감)
        pendingDbWrites.incrementAndGet();
        dbWriter.submit(() -> {
            try {
                tx.execute(status -> stockRepository.decrementIfAvailable(productId));
            } catch (Exception e) {
                log.error("비동기 DB 반영 실패 — 실무라면 재시도 큐/DLQ 대상: {}", e.toString());
            } finally {
                pendingDbWrites.decrementAndGet();
            }
        });
        return true;
    }

    /**
     * 정합성 검증: 비동기 반영이 끝나길 기다린 뒤 DB 기준으로 조회.
     * "최종적 일관성"이 실제로 수렴하는지를 확인하는 지점.
     */
    @Override
    public long currentStock(String productId) {
        boolean drained = awaitDrain(30_000);
        long dbRemaining = super.currentStock(productId);
        long redisRemaining = redisson.getAtomicLong(counterKey(productId)).get();
        if (!drained || dbRemaining != redisRemaining) {
            log.warn("Redis-DB 정합성 갭: redis={}, db={}, drained={}", redisRemaining, dbRemaining, drained);
        } else {
            log.info("Redis-DB 정합성 수렴 확인: redis={} == db={}", redisRemaining, dbRemaining);
        }
        return dbRemaining;
    }

    private boolean awaitDrain(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (pendingDbWrites.get() > 0) {
            if (System.currentTimeMillis() > deadline) {
                return false;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private String counterKey(String productId) {
        return "stock:counter:" + productId;
    }

    @PreDestroy
    void shutdown() {
        dbWriter.shutdown();
    }
}
