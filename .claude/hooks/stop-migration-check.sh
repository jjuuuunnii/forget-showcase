#!/bin/bash
# Stop 훅 — JPA Entity 변경 시 대응 Flyway 마이그레이션(V{n}) 동반 검증
#
# 동작:
#   - git diff(working tree) + git diff --cached 에서 *JpaEntity.java 변경을 찾는다
#   - src/main/resources/db/migration/ 하위 V{n}.sql 의 신규 추가(untracked/staged)
#     또는 변경 여부를 확인한다
#   - Entity 변경은 있는데 마이그레이션 추가가 없으면 stderr 알림 (exit 0 — 사용자용)
#
# 왜 필요한가:
#   - local/dev/prod 모두 ddl-auto: validate 라서, Entity 에 컬럼/테이블을 추가·변경하면
#     반드시 대응 V{n} 마이그레이션을 같이 작성해야 부팅 시 validate 가 통과한다.
#     누락하면 부팅 실패 → (prod 는) 헬스체크 실패 → 롤백으로 직결된다.
#   - arch/data-security-external.md §8.4 "DB 마이그레이션 전략" 의 보조 가드.
#
# 왜 exit 0 인가:
#   - exit 2 는 Claude 의 Stop 을 막아 루프 위험. 사용자가 보고 판단하면 충분.
#   - Entity 의 스키마 무관 리팩토링(메서드 추가 등)에도 뜰 수 있는 false positive 는
#     알림 성격상 허용 — 더 강한 제어가 필요하면 PostToolUse 조합으로 v2 설계.

set -uo pipefail

cd "${CLAUDE_PROJECT_DIR:-$(pwd)}" 2>/dev/null || exit 0

# git 저장소가 아니면 통과
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

# JPA Entity 변경 검출 (수정 + staged)
entity_files=$( (git diff --name-only 2>/dev/null; git diff --cached --name-only 2>/dev/null) \
                | sort -u \
                | grep -E 'JpaEntity\.java$' || true )

# Flyway 마이그레이션 신규/변경 검출 (수정 + staged + untracked, archived 제외)
migration_changes=$( (git diff --name-only 2>/dev/null; \
                      git diff --cached --name-only 2>/dev/null; \
                      git ls-files --others --exclude-standard 2>/dev/null) \
                    | sort -u \
                    | grep -E '^src/main/resources/db/migration/V[0-9].*\.sql$' || true )

if [ -n "$entity_files" ] && [ -z "$migration_changes" ]; then
  count=$(printf '%s\n' "$entity_files" | wc -l | tr -d ' ')
  cat >&2 <<EOF
[Stop 알림] JPA Entity ${count}건 변경 — Flyway 마이그레이션(V{n}) 동반 누락:
$(printf '%s\n' "$entity_files" | head -8 | sed 's|^|  - |')
$( [ "$count" -gt 8 ] && echo "  ... 외 $((count - 8))건" )
  ▷ ddl-auto: validate 환경 — Entity 의 컬럼/테이블 변경은 대응 V{n} 마이그레이션 필수.
  ▷ 누락 시 부팅 시 schema validate 실패 → (prod) 헬스체크 실패 → 롤백.
  ▷ src/main/resources/db/migration/V{다음번호}__{설명}.sql 추가 (arch §8.4).
  ▷ 적용 완료된 V 파일은 절대 수정 금지 — 항상 새 번호로 추가.
EOF
fi

exit 0
