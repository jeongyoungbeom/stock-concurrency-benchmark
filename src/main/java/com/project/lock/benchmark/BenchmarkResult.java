package com.project.lock.benchmark;

/**
 * 전략 하나의 벤치마크 결과.
 *
 * 정합성 판정 로직:
 *   판매량(sold)   = 초기재고 - 남은재고   (DB에 실제 반영된 차감 수)
 *   오버셀(oversell) = 성공응답수 - 판매량
 *     > 0 : 실제 차감보다 많은 성공 응답 → lost update 발생 (정합성 실패)
 *     = 0 : 성공 응답과 실제 차감이 일치 (정합성 OK)
 */
public record BenchmarkResult(
        String name,
        int requests,
        long success,
        long soldOutResponses,
        long finalStock,
        long oversell,
        double tps,
        double p50Ms,
        double p95Ms,
        double p99Ms,
        long retries,
        long errors,
        long elapsedMs
) {
    public boolean consistent() {
        return oversell == 0 && finalStock >= 0;
    }
}
