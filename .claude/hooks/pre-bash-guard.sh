#!/bin/bash
# PreToolUse 훅 — Bash 명령 위험도 가드
#
# 분류:
#   - HARD BLOCK (exit 2): main/dev/master force push, rm -rf / 또는 ~ 전체
#   - SOFT WARN (exit 0 + stderr): ./gradlew clean*, git reset --hard, git checkout/restore .
#
# stderr 출력은 차단(exit 2) 시 모델 컨텍스트로 들어가 자가수정을 유도.
# 통과(exit 0) 시 stderr는 사용자 표시용. 모델 자체 실행은 막지 않음.
#
# 참고: .claude/rules/04a-task-writing.md §5 "전체 clean build 대신 모듈만 ./gradlew :{module}:test"

set -uo pipefail

input=$(cat)
command=$(printf '%s' "$input" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d.get("tool_input",{}).get("command",""))' 2>/dev/null || echo "")

# 빈 명령이거나 파싱 실패는 통과 (가드 실패가 작업 차단으로 번지지 않게)
[ -z "$command" ] && exit 0

# ─── HARD BLOCK ────────────────────────────────────────────────────────────

# main / dev / master 로의 force push (3-조건 AND: git push + force 플래그 + main/dev/master 토큰)
if printf '%s' "$command" | grep -qE '^[[:space:]]*git[[:space:]]+push([[:space:]]|$)' \
   && printf '%s' "$command" | grep -qE '(--force|--force-with-lease|(^|[[:space:]])-f([[:space:]]|$))' \
   && printf '%s' "$command" | grep -qE '(^|[[:space:]:])(main|dev|master)([[:space:]:]|$)'; then
  cat >&2 <<'EOF'
[차단] main/dev/master 브랜치 force push는 정책상 금지.
- 다른 사람·CI/CD의 변경을 덮어쓸 위험이 매우 큼 (되돌리기 불가에 가까움).
- 정말 필요한 상황이면 사용자에게 명시적 확인을 받고, 사용자가 직접 실행하도록 안내.
- feature/* 같은 일반 브랜치 force push는 가드 통과함 — 그쪽으로 재시도 가능.
EOF
  exit 2
fi

# rm -rf / 또는 rm -rf ~ 또는 rm -rf $HOME (홈/루트 전체)
if printf '%s' "$command" | grep -qE 'rm[[:space:]]+(-[a-zA-Z]*r[a-zA-Z]*f[a-zA-Z]*|-[a-zA-Z]*f[a-zA-Z]*r[a-zA-Z]*|-rf|-fr)[[:space:]]+(/([[:space:]]|$)|~([[:space:]/]|$)|\$HOME([[:space:]/]|$))'; then
  cat >&2 <<'EOF'
[차단] 루트(/) 또는 홈(~, $HOME) 디렉토리 전체 재귀 삭제는 금지.
- 의도한 경우라도 좁은 경로(예: rm -rf ./build/cache)로 명시 권장.
EOF
  exit 2
fi

# ─── SOFT WARN (통과시키되 알림) ──────────────────────────────────────────

# ./gradlew clean ... — 전체 clean 빌드 류
if printf '%s' "$command" | grep -qE '(^|[[:space:]])\./gradlew[[:space:]]+(:[A-Za-z0-9_-]+:)?clean([[:space:]]|$)'; then
  cat >&2 <<'EOF'
[경고] 전체 clean 빌드 감지.
- ForGet 규칙(.claude/rules/04a §5): 전체 clean build 대신 모듈/테스트 범위로 좁히기.
- 권장: ./gradlew :{module}:test --tests '*Foo*'
- 캐시 무효화가 정말 필요한 상황(예: Flyway 머지 충돌 직후)이면 그대로 진행해도 됨.
EOF
fi

# git reset --hard
if printf '%s' "$command" | grep -qE 'git[[:space:]]+reset[[:space:]]+(--hard|-[a-zA-Z]*)'; then
  if printf '%s' "$command" | grep -qE 'git[[:space:]]+reset[[:space:]]+--hard'; then
    cat >&2 <<'EOF'
[경고] git reset --hard — 미커밋 변경이 모두 소실.
- 의도하지 않은 변경이 있다면 git stash push 로 먼저 보존 권장.
- 정말 폐기가 목적이면 그대로 진행.
EOF
  fi
fi

# git checkout . / git restore .
if printf '%s' "$command" | grep -qE 'git[[:space:]]+(checkout|restore)[[:space:]]+\.([[:space:]]|$)'; then
  cat >&2 <<'EOF'
[경고] 작업 트리 전체 변경 폐기(git checkout . / git restore .).
- 의도하지 않은 파일까지 되돌릴 위험. 파일 경로를 명시하면 더 안전.
EOF
fi

exit 0
