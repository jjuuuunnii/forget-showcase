#!/bin/bash
# 태스크 러너 수동 중단 스크립트
# 현재 태스크 완료 후 러너가 종료됩니다.

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
STOP_FILE="${PROJECT_DIR}/.stop-runner"

reason="${*:-수동 중단}"

echo "$reason" > "$STOP_FILE"
echo "🛑 중단 요청 완료 (사유: ${reason})"
echo "   현재 실행 중인 태스크가 끝나면 러너가 종료됩니다."
