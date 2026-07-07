package com.project.lock.strategy;

/**
 * 재고 차감 전략의 공통 인터페이스.
 * 벤치마크 러너는 이 인터페이스의 모든 빈을 주입받아 동일한 시나리오로 실행한다.
 */
public interface StockDecrementStrategy {

    /** 결과 테이블에 표시될 이름 */
    String name();

    /** 실행 순서 (작을수록 먼저) */
    int order();

    /** 전략에 맞는 초기 데이터 세팅 (예: 샤딩 전략은 재고를 N개 행으로 분할) */
    void prepare(String productId, int initialStock);

    /**
     * 재고 1개 차감 시도.
     * @return 재고 확보 성공 여부 (false = 품절 응답)
     */
    boolean decrement(String productId);

    /** 벤치마크 종료 후 남은 재고 조회 (샤딩 전략은 샤드 합계) */
    long currentStock(String productId);

    /** 낙관적 락 등에서 발생한 총 재시도 횟수 */
    default long retryCount() {
        return 0;
    }

    /** 실행 간 지표 초기화 */
    default void resetMetrics() {
    }
}
