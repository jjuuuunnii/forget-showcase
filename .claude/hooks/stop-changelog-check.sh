#!/bin/bash
# Stop 훅 — forget-spec API 문서 수정 시 CHANGELOG.md 동시 갱신 검증
#
# 동작:
#   - forget-spec/ submodule 안에서 command/, view/, internal/, reference/ 하위
#     *.md 파일의 변경 여부 확인 (uncommitted + staged)
#   - 같은 디렉토리의 CHANGELOG.md 변경 여부 확인
#   - 스펙 수정 있는데 CHANGELOG 없으면 stderr 알림 (exit 0 — 사용자용)
#
# forget-spec/CLAUDE.md §6-2 "API 문서 수정 시 CHANGELOG.md 엔트리 추가 필수" 의 보조 가드.

set -uo pipefail

cd "${CLAUDE_PROJECT_DIR:-$(pwd)}" 2>/dev/null || exit 0

# forget-spec submodule 디렉토리가 없으면 통과
[ -e "forget-spec/.git" ] || exit 0

cd forget-spec 2>/dev/null || exit 0
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

# API 문서 변경 검출 (command/, view/, internal/, reference/ 하위 *.md, _templates 제외)
spec_files=$( (git diff --name-only 2>/dev/null; git diff --cached --name-only 2>/dev/null) \
              | sort -u \
              | grep -E '^(command|view|internal|reference)/.*\.md$' \
              | grep -v '_templates' || true )

# CHANGELOG.md 변경 여부
changelog_modified=$( (git diff --name-only 2>/dev/null; git diff --cached --name-only 2>/dev/null) \
                     | grep -cE '^CHANGELOG\.md$' || true )

if [ -n "$spec_files" ] && [ "${changelog_modified:-0}" -eq 0 ]; then
  count=$(printf '%s\n' "$spec_files" | wc -l | tr -d ' ')
  cat >&2 <<EOF
[Stop 알림] forget-spec API 문서 ${count}건 수정 — CHANGELOG.md 갱신 누락:
$(printf '%s\n' "$spec_files" | head -5 | sed 's|^|  - forget-spec/|')
$( [ "$count" -gt 5 ] && echo "  ... 외 $((count - 5))건" )
  ▷ forget-spec/CLAUDE.md §6-2: 모든 스펙 변경은 CHANGELOG 엔트리 필수.
  ▷ 슬래시 커맨드: /changelog-add (템플릿 생성 가이드)
EOF
fi

exit 0
