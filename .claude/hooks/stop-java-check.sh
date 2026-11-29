#!/bin/bash
# Stop 훅 — 세션 종료 시 uncommitted Java 변경 감지 알림
#
# 동작:
#   - git diff (working tree) + git diff --cached 에서 .java 파일 변경을 찾는다
#   - 발견 시 stderr 로 한 줄 리마인드. 사용자에게만 표시.
#   - exit 0 으로 통과 (Claude 의 Stop 을 막지 않음).
#
# 왜 exit 0 인가:
#   - exit 2 는 Claude 를 멈추지 못하게 해서 다음 응답을 강제 — 의도와 다르고,
#     루프 위험. 사용자가 보고 판단하면 충분.
#   - 더 강한 제어가 필요해지면 PostToolUse(Edit/.java) + Stop 의 조합으로 v2 설계.

set -uo pipefail

cd "${CLAUDE_PROJECT_DIR:-$(pwd)}" 2>/dev/null || exit 0

# git 저장소가 아니면 통과
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

unstaged=$(git diff --name-only 2>/dev/null | grep -E '\.java$' || true)
staged=$(git diff --cached --name-only 2>/dev/null | grep -E '\.java$' || true)

changes=$(printf '%s\n%s\n' "$unstaged" "$staged" | sort -u | grep -E '\.java$' || true)

if [ -n "$changes" ]; then
  count=$(printf '%s\n' "$changes" | wc -l | tr -d ' ')
  cat >&2 <<EOF
[Stop 알림] uncommitted Java 변경 ${count}건 — 컴파일/테스트 통과 확인 권장:
$(printf '%s\n' "$changes" | head -8 | sed 's/^/  - /')
$( [ "$count" -gt 8 ] && echo "  ... 외 $((count - 8))건" )
  ▷ 권장: ./gradlew :{module}:test --tests '*Foo*'  (전체 build 대신 모듈만)
EOF
fi

exit 0
