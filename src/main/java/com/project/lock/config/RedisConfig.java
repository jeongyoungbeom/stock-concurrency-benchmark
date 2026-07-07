package com.project.lock.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Redisson 클라이언트 수동 구성.
 * redisson-spring-boot-starter 대신 코어 라이브러리를 직접 와이어링:
 * 스타터의 자동설정은 Spring Boot 버전에 민감해서, 버전 궁합 문제를 피하고
 * 설정을 명시적으로 통제하기 위함.
 */
@Configuration
public class RedisConfig {

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(@Value("${spring.data.redis.host:localhost}") String host,
                                         @Value("${spring.data.redis.port:6379}") int port) {
        Config config = new Config();
        config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                // 벤치마크 스레드 100개가 동시에 두들기므로 커넥션 풀을 넉넉히
                .setConnectionPoolSize(64)
                .setConnectionMinimumIdleSize(16);
        return Redisson.create(config);
    }
}
