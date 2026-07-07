package com.project.lock.benchmark;

import com.project.lock.repository.StockRepository;
import com.project.lock.strategy.StockDecrementStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 벤치마크 오케스트레이터.
 *
 * `benchmark` 프로필로 앱을 실행하면:
 *   전략마다 [테이블 초기화 → 재고 세팅 → 워밍업 → 동시 요청 주입 → 지표 수집]을 반복하고
 *   마지막에 전체 비교 테이블을 출력한 뒤 프로세스를 종료한다.
 */
@Component
@Profile("benchmark")
public class BenchmarkRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkRunner.class);
    private static final String PRODUCT_ID = "PRODUCT-1";
    private static final String WARMUP_PRODUCT_ID = "WARMUP-1";

    private final List<StockDecrementStrategy> strategies;
    private final StockRepository stockRepository;
    private final ConfigurableApplicationContext context;
    private final TransactionTemplate tx;

    private final int initialStock;
    private final int requests;
    private final int threads;
    private final int warmupRequests;

    public BenchmarkRunner(List<StockDecrementStrategy> strategies,
                           StockRepository stockRepository,
                           ConfigurableApplicationContext context,
                           PlatformTransactionManager tm,
                           @Value("${benchmark.initial-stock:100}") int initialStock,
                           @Value("${benchmark.requests:2000}") int requests,
                           @Value("${benchmark.threads:100}") int threads,
                           @Value("${benchmark.warmup-requests:200}") int warmupRequests) {
        this.strategies = strategies;
        this.stockRepository = stockRepository;
        this.context = context;
        this.tx = new TransactionTemplate(tm);
        this.initialStock = initialStock;
        this.requests = requests;
        this.threads = threads;
        this.warmupRequests = warmupRequests;
    }

    @Override
    public void run(String... args) throws Exception {
        List<StockDecrementStrategy> ordered = strategies.stream()
                .sorted(Comparator.comparingInt(StockDecrementStrategy::order))
                .toList();

        log.info("========================================================");
        log.info(" 재고 차감 동시성 벤치마크");
        log.info(" 시나리오: 재고 {}개 / 동시 요청 {}건 / 스레드 {}개", initialStock, requests, threads);
        log.info(" 전략 {}종: {}", ordered.size(), ordered.stream().map(StockDecrementStrategy::name).toList());
        log.info("========================================================");

        List<BenchmarkResult> results = new ArrayList<>();
        for (StockDecrementStrategy strategy : ordered) {
            results.add(benchmark(strategy));
        }

        printReport(results);

        int exitCode = SpringApplication.exit(context, () -> 0);
        System.exit(exitCode);
    }

    private BenchmarkResult benchmark(StockDecrementStrategy strategy) throws InterruptedException {
        // ── 워밍업 (JIT 컴파일 + 커넥션 풀 예열, 결과는 버림) ──
        log.info(">>> [{}] 워밍업 {}건...", strategy.name(), warmupRequests);
        resetTable();
        strategy.prepare(WARMUP_PRODUCT_ID, warmupRequests);
        runLoad(strategy, WARMUP_PRODUCT_ID, warmupRequests);
        strategy.resetMetrics();

        // ── 본 측정 ──
        log.info(">>> [{}] 본 측정 시작", strategy.name());
        resetTable();
        strategy.prepare(PRODUCT_ID, initialStock);

        LoadOutcome outcome = runLoad(strategy, PRODUCT_ID, requests);

        long finalStock = strategy.currentStock(PRODUCT_ID);
        long sold = initialStock - finalStock;
        long oversell = outcome.success() - sold;
        long soldOutResponses = requests - outcome.success() - outcome.errors();

        long[] sorted = Arrays.stream(outcome.latencies()).filter(l -> l >= 0).sorted().toArray();
        double elapsedSec = outcome.elapsedNanos() / 1_000_000_000.0;

        BenchmarkResult result = new BenchmarkResult(
                strategy.name(),
                requests,
                outcome.success(),
                soldOutResponses,
                finalStock,
                oversell,
                requests / elapsedSec,
                percentileMs(sorted, 0.50),
                percentileMs(sorted, 0.95),
                percentileMs(sorted, 0.99),
                strategy.retryCount(),
                outcome.errors(),
                outcome.elapsedNanos() / 1_000_000
        );
        log.info(">>> [{}] 완료: 성공 {} / 남은재고 {} / 오버셀 {} / {}ms",
                strategy.name(), result.success(), result.finalStock(), result.oversell(), result.elapsedMs());
        return result;
    }

    /** 스레드 풀 + 시작 게이트(CountDownLatch)로 경합을 최대화한 부하 주입 */
    private LoadOutcome runLoad(StockDecrementStrategy strategy, String productId, int requestCount)
            throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(requestCount);
        AtomicLong success = new AtomicLong();
        AtomicLong errors = new AtomicLong();
        long[] latencies = new long[requestCount];

        for (int i = 0; i < requestCount; i++) {
            final int idx = i;
            pool.submit(() -> {
                try {
                    startGate.await();
                    long begin = System.nanoTime();
                    boolean ok = strategy.decrement(productId);
                    latencies[idx] = System.nanoTime() - begin;
                    if (ok) {
                        success.incrementAndGet();
                    }
                } catch (Throwable t) {
                    latencies[idx] = -1;
                    errors.incrementAndGet();
                    if (errors.get() <= 3) { // 같은 에러 도배 방지, 앞 몇 건만 로깅
                        log.warn("요청 실패 [{}]: {}", strategy.name(), t.toString());
                    }
                } finally {
                    done.countDown();
                }
            });
        }

        long begin = System.nanoTime();
        startGate.countDown();
        done.await();
        long elapsed = System.nanoTime() - begin;
        pool.shutdownNow();

        return new LoadOutcome(success.get(), errors.get(), elapsed, latencies);
    }

    private void resetTable() {
        tx.executeWithoutResult(status -> stockRepository.deleteAllInBatch());
    }

    private double percentileMs(long[] sortedNanos, double q) {
        if (sortedNanos.length == 0) {
            return 0;
        }
        int idx = Math.min(sortedNanos.length - 1, (int) Math.ceil(q * sortedNanos.length) - 1);
        return sortedNanos[Math.max(idx, 0)] / 1_000_000.0;
    }

    private void printReport(List<BenchmarkResult> results) {
        StringBuilder sb = new StringBuilder("\n\n");
        String line = "-".repeat(150);
        sb.append("=".repeat(150)).append('\n');
        sb.append(String.format(" 결과 요약  (시나리오: 재고 %d / 요청 %d / 스레드 %d)%n", initialStock, requests, threads));
        sb.append("=".repeat(150)).append('\n');
        sb.append(String.format("%-38s | %6s | %7s | %8s | %8s | %8s | %10s | %9s | %9s | %9s | %9s | %5s%n",
                "Strategy", "Req", "Success", "SoldOut", "Stock", "Oversell", "TPS", "p50(ms)", "p95(ms)", "p99(ms)", "Retry", "Err"));
        sb.append(line).append('\n');
        for (BenchmarkResult r : results) {
            sb.append(String.format("%-38s | %6d | %7d | %8d | %8d | %+8d | %,10.1f | %9.2f | %9.2f | %9.2f | %,9d | %5d%n",
                    r.name(), r.requests(), r.success(), r.soldOutResponses(), r.finalStock(),
                    r.oversell(), r.tps(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.retries(), r.errors()));
        }
        sb.append(line).append('\n');
        sb.append(" 정합성 판정\n");
        for (BenchmarkResult r : results) {
            String verdict;
            if (!r.consistent()) {
                verdict = String.format("[FAIL] 오버셀 %+d건 — 성공 응답보다 실제 차감이 적음 (lost update)", r.oversell());
            } else if (r.finalStock() > 0 && r.soldOutResponses() > 0) {
                verdict = String.format("[WARN] 재고 %d개가 남았는데 품절 응답 존재 — 재시도 소진/샤드 미탐색 여부 확인", r.finalStock());
            } else {
                verdict = "[OK]   성공 응답 수 == 실제 차감 수";
            }
            sb.append(String.format("  %-38s %s%n", r.name(), verdict));
        }
        sb.append("=".repeat(150)).append('\n');
        log.info(sb.toString());
    }

    private record LoadOutcome(long success, long errors, long elapsedNanos, long[] latencies) {
    }
}
