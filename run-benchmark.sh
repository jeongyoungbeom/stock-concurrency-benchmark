#!/usr/bin/env bash
# 재고 차감 동시성 벤치마크 원샷 실행 스크립트
# 사용법: ./run-benchmark.sh
set -e

docker compose up --build --abort-on-container-exit --exit-code-from benchmark
docker compose down
