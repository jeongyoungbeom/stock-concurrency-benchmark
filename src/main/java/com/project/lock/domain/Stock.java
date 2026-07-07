package com.project.lock.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "stock", indexes = @Index(name = "idx_product_id", columnList = "productId", unique = true))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Stock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String productId;

    @Column(nullable = false)
    private int quantity;

    /**
     * 낙관적 락 전용 버전 컬럼.
     * 낙관적 락을 쓰지 않는 전략에서도 컬럼은 존재하지만,
     * JPQL 벌크 UPDATE(원자적 UPDATE 전략)는 영속성 컨텍스트를 우회하므로 version 검사가 일어나지 않는다.
     */
    @Version
    private Long version;

    public Stock(String productId, int quantity) {
        this.productId = productId;
        this.quantity = quantity;
    }

    /** 재고가 있으면 1 차감하고 true, 없으면 false */
    public boolean decreaseIfAvailable() {
        if (quantity <= 0) {
            return false;
        }
        quantity -= 1;
        return true;
    }
}
