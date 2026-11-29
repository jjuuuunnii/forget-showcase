#!/bin/bash
# Claude Code 자동 태스크 러너 (세션 경계 인식 버전)
# TASKS.md의 미완료 태스크를 순차 실행하고, 사용량 90% 이상이면 디스코드 알림 후 중단
#
# 세션 경계 처리 (.claude/rules/04b-task-execution.md §4 무인 모드 대리):
# - 태스크 블록의 `- **세션**: Phase {N} / 세션 {X}` 필드를 파싱해 session_key 추출
# - 같은 session_key 태스크는 `--resume $UUID`로 컨텍스트 유지 (사전 컨텍스트 파일 재사용)
# - session_key가 바뀌면 새 UUID로 `--session-id`를 시작해 /clear 등가 처리
# - 연속 resume 횟수에 인위적 상한을 두지 않음. rule 04a §3 "누적 규모 초과"가 상류에서
#   세션 크기(≈25 edit / 6 파일)를 이미 제한하므로, 세션 경계는 오직 session_key 변경과
#   사용량 한도 대기(캐시 소실 가정)에서만 발생시킨다.

set -uo pipefail

# ===== 설정 =====
DISCORD_WEBHOOK_URL="${DISCORD_WEBHOOK_URL:-}"  # 공개용 발췌: 원본의 웹훅 주소는 제거함, 환경변수로만 주입
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TASKS_FILE="${PROJECT_DIR}/TASKS.md"
USAGE_THRESHOLD=90  # 사용량 임계값 (%)
POLL_INTERVAL=300   # 사용량 초기화 대기 중 폴링 간격 (초, 기본 5분)
DRY_RUN="${DRY_RUN:-false}"
MAX_TASKS=50        # 무한 루프 방지 안전장치
STOP_FILE="${PROJECT_DIR}/.stop-runner"  # 이 파일이 존재하면 다음 태스크 전에 중단
prev_task_id=""     # 같은 태스크 반복 감지
retry_count=0       # 같은 태스크 재시도 횟수
current_session_key=""    # 현재 유지 중인 세션 키 (예: "P48-D")
current_session_uuid=""   # --session-id / --resume 에 전달할 UUID
session_resume_count=0    # 현재 UUID로 연속 resume한 횟수 (로그 표시용)

# ===== 함수 =====

# 스톱 파일 체크 — 존재하면 정리 후 종료
check_stop_requested() {
    if [[ -f "$STOP_FILE" ]]; then
        local reason
        reason=$(cat "$STOP_FILE" 2>/dev/null)
        rm -f "$STOP_FILE"
        echo "[$(date '+%H:%M:%S')] 🛑 중단 요청 감지! (사유: ${reason:-없음})"
        send_discord_alert "🛑 **수동 중단**: ${reason:-사유 없음}. 완료 태스크: ${task_count}개"
        exit 0
    fi
}

# macOS Keychain에서 OAuth 토큰 추출
get_oauth_token() {
    security find-generic-password -s "Claude Code-credentials" -w 2>/dev/null \
        | python3 -c "import json,sys; print(json.load(sys.stdin)['claudeAiOauth']['accessToken'])" 2>/dev/null
}

# Anthropic 비공식 API로 5시간 윈도우 사용량 % 조회
# fallback: ccusage (토큰 기반 추정, 부정확할 수 있음)
get_usage_percent() {
    # 1차: 비공식 API (UI와 동일한 값)
    local token
    token=$(get_oauth_token)
    if [[ -n "$token" ]]; then
        local api_result
        api_result=$(curl -s --max-time 10 \
            "https://api.anthropic.com/api/oauth/usage" \
            -H "Authorization: Bearer $token" \
            -H "anthropic-beta: oauth-2025-04-20" 2>/dev/null)

        local pct
        pct=$(echo "$api_result" | python3 -c "
import json, sys
try:
    data = json.load(sys.stdin)
    print(int(data['five_hour']['utilization']))
except:
    print('')
" 2>/dev/null)

        if [[ -n "$pct" ]]; then
            echo "$pct"
            return
        fi
    fi

    # 2차 fallback: ccusage (부정확할 수 있음)
    echo "[$(date '+%H:%M:%S')] ⚠️ API 조회 실패, ccusage fallback 사용" >&2
    local usage_json
    usage_json=$(ccusage blocks --json 2>/dev/null) || { echo "0"; return; }
    echo "$usage_json" | python3 -c "
import json, sys
try:
    data = json.load(sys.stdin)
    active = [b for b in data['blocks'] if b.get('isActive') and not b.get('isGap')]
    if active:
        # ccusage 비용 기반 추정 (정확하지 않음)
        cost = active[-1]['costUSD']
        print(int(cost / 17 * 100))
    else:
        print(0)
except:
    print(0)
" 2>/dev/null || echo "0"
}

# TASKS.md에서 첫 번째 미완료 태스크 섹션의 제목 + 세션 키 추출
# 반환 형식: "task_id|task_name|session_key" (예: "P48-1|리마인더 테스트 추가|P48-D")
# 세션 필드가 없으면 session_key는 "{phase}-?"로 반환 → 호출부에서 항상 새 세션으로 처리
get_next_task() {
    python3 -c "
import re

with open('${TASKS_FILE}', 'r') as f:
    content = f.read()

sections = re.split(r'(?=^#{3,4} \[P)', content, flags=re.MULTILINE)

for section in sections:
    header_match = re.match(r'^#{3,4} \[(P[\d.]+-\d+)\]\s+(.+)', section)
    if header_match and '- [ ]' in section:
        task_id = header_match.group(1)
        task_name = header_match.group(2)
        # 세션 문자 추출: '- **세션**: Phase 48 / 세션 D' → 'D'
        session_match = re.search(r'-\s*\*\*세션\*\*:.*세션\s*([A-F])', section)
        session_letter = session_match.group(1) if session_match else '?'
        # Phase 번호 추출: 'P48-1' → '48' (P48.1-2 같은 sub-phase도 P48로 묶음)
        phase_match = re.match(r'P(\d+)', task_id)
        phase = phase_match.group(1) if phase_match else '0'
        session_key = f'P{phase}-{session_letter}'
        print(f'{task_id}|{task_name}|{session_key}')
        break
"
}

# 디스코드 웹훅 알림 전송
send_discord_alert() {
    local message="$1"
    # python3으로 JSON 안전하게 생성 (특수문자 이스케이프)
    local payload
    payload=$(MESSAGE="$message" python3 -c "import json,os; print(json.dumps({'content': os.environ['MESSAGE']}))")
    curl -s -H "Content-Type: application/json" \
         -d "${payload}" \
         "${DISCORD_WEBHOOK_URL}" > /dev/null 2>&1 || true
}

# claude 로 태스크 실행 (세션 경계 인식)
# 인자:
#   $1 task_id         (예: "P48-1")
#   $2 task_name       (태스크 제목)
#   $3 session_uuid    (이번 호출에 사용할 세션 UUID)
#   $4 is_new_session  ("true"면 --session-id로 새 세션 시작, "false"면 --resume으로 이어감)
# 주의: claude CLI 파싱 이슈로 포지셔널 프롬프트는 **반드시 모든 플래그 뒤**에 와야 한다.
#       (`-p "prompt"` 형태는 `--resume`과 조합할 때 프롬프트가 search term으로 오인됨)
run_task() {
    local task_id="$1"
    local task_name="$2"
    local session_uuid="$3"
    local is_new_session="$4"

    local prompt="TASKS.md의 태스크 [${task_id}] ${task_name}를 진행해줘.

중요 - forget-spec 서브모듈 git 규칙:
forget-spec/ 내부 파일을 수정한 경우:
- forget-spec/CLAUDE.md 규칙을 반드시 참조할 것 (변경 이력 테이블, 커밋 컨벤션, Breaking Change 판정 등)
- 아래 순서로 커밋:
1) cd forget-spec && git add <수정파일> && git commit -m '커밋메시지' && git push && cd ..
2) git add forget-spec TASKS.md && git commit -m '커밋메시지' && git push
서브모듈 내부에서 git 명령 실행이 가능하니, 직접 실행할 것. 사용자에게 수동 실행을 요청하지 말 것."

    echo "[$(date '+%H:%M:%S')] 실행: [${task_id}] ${task_name} (uuid=${session_uuid:0:8}…, new=${is_new_session})"

    if [[ "$DRY_RUN" == "true" ]]; then
        if [[ "$is_new_session" == "true" ]]; then
            echo "[DRY_RUN] claude --print --session-id ${session_uuid} --dangerously-skip-permissions \"<prompt ${task_id}>\""
        else
            echo "[DRY_RUN] claude --print --resume ${session_uuid} --dangerously-skip-permissions \"<prompt ${task_id}>\""
        fi
        return 0
    fi

    local exit_code=0
    local output
    if [[ "$is_new_session" == "true" ]]; then
        output=$(cd "${PROJECT_DIR}" && claude --print --session-id "${session_uuid}" --dangerously-skip-permissions "${prompt}" 2>&1) || exit_code=$?
    else
        output=$(cd "${PROJECT_DIR}" && claude --print --resume "${session_uuid}" --dangerously-skip-permissions "${prompt}" 2>&1) || exit_code=$?
    fi
    echo "$output" | tail -20

    if [[ $exit_code -ne 0 ]]; then
        echo "[$(date '+%H:%M:%S')] ❌ 태스크 실패: [${task_id}]"
        send_discord_alert "❌ **태스크 실패**: [${task_id}] ${task_name} (exit code: ${exit_code})"
        return 1
    fi

    echo "[$(date '+%H:%M:%S')] ✅ 태스크 완료: [${task_id}]"
    send_discord_alert "✅ **태스크 완료**: [${task_id}] ${task_name}"
    return 0
}

# ===== 메인 루프 =====

echo "========================================="
echo " Claude Code 자동 태스크 러너"
echo " 프로젝트: ${PROJECT_DIR}"
echo " 사용량 임계값: ${USAGE_THRESHOLD}%"
echo " Dry Run: ${DRY_RUN}"
echo " 중단: echo '사유' > ${STOP_FILE}"
echo "========================================="

# 이전 실행에서 남은 스톱 파일 정리
rm -f "$STOP_FILE"

task_count=0

while true; do
    # 0. 중단 요청 확인
    check_stop_requested

    # 1. 사용량 확인
    usage=$(get_usage_percent)
    echo "[$(date '+%H:%M:%S')] 현재 사용량: ${usage}%"

    if [[ "$usage" -ge "$USAGE_THRESHOLD" ]]; then
        echo "[$(date '+%H:%M:%S')] ⚠️ 사용량 ${usage}% >= ${USAGE_THRESHOLD}%. 초기화 대기 시작."
        send_discord_alert "⏸️ **사용량 한도 도달** (${usage}%). 초기화될 때까지 대기합니다. 완료 태스크: ${task_count}개"

        # 사용량이 임계값 아래로 떨어질 때까지 대기 (알림 없이 폴링만)
        while true; do
            sleep "$POLL_INTERVAL"
            check_stop_requested
            usage=$(get_usage_percent)
            echo "[$(date '+%H:%M:%S')] 대기 중... 현재 사용량: ${usage}%"

            if [[ "$usage" -lt "$USAGE_THRESHOLD" ]]; then
                echo "[$(date '+%H:%M:%S')] ✅ 사용량 초기화 감지 (${usage}%). 작업 재개!"
                send_discord_alert "▶️ **사용량 초기화 완료** (${usage}%). 태스크 러너를 재개합니다."
                prev_task_id=""
                # 장기 대기 후에는 프롬프트 캐시가 소실되었을 가능성이 높으므로 세션을 강제 새로 시작
                current_session_key=""
                current_session_uuid=""
                session_resume_count=0
                break
            fi
        done
    fi

    # 2. 다음 태스크 가져오기
    next_task=$(get_next_task)

    if [[ -z "$next_task" ]]; then
        echo "[$(date '+%H:%M:%S')] 🎉 모든 태스크 완료!"
        send_discord_alert "🎉 **모든 태스크 완료!** 총 ${task_count}개 태스크 실행"
        exit 0
    fi

    task_id=$(echo "$next_task" | cut -d'|' -f1)
    task_name=$(echo "$next_task" | cut -d'|' -f2)
    session_key=$(echo "$next_task" | cut -d'|' -f3)

    # 같은 태스크 반복 감지 (TASKS.md가 업데이트되지 않은 경우)
    is_retry="false"
    if [[ "$task_id" == "$prev_task_id" ]]; then
        ((retry_count++)) || true
        if [[ "$retry_count" -ge 2 ]]; then
            echo "[$(date '+%H:%M:%S')] ⚠️ 같은 태스크 [${task_id}]가 ${retry_count}회 반복. 중단."
            send_discord_alert "⚠️ **태스크 반복 감지**: [${task_id}] ${task_name}. ${retry_count}회 실패 후 중단합니다."
            exit 1
        fi
        echo "[$(date '+%H:%M:%S')] 🔄 같은 태스크 [${task_id}] 재시도 (${retry_count}/2)"
        is_retry="true"
    else
        retry_count=0
    fi
    prev_task_id="$task_id"

    # 2-b. 세션 경계 판단
    # 새 세션을 시작하는 조건:
    #  (1) session_key가 바뀌었다 (세션 문자 / Phase 변경)
    #  (2) session_key가 "{phase}-?" (TASKS.md에 세션 필드 누락) — 안전한 기본값
    # 연속 resume 수에 인위적 상한은 두지 않는다 (rule 04a §3이 세션 크기를 상류에서 제한).
    # 컨텍스트 누적은 Claude Code의 자동 compaction에 위임한다.
    needs_new_session="false"
    if [[ -z "$current_session_key" || "$session_key" != "$current_session_key" || "$session_key" == *"-?" ]]; then
        needs_new_session="true"
    fi

    if [[ "$needs_new_session" == "true" ]]; then
        current_session_uuid=$(python3 -c 'import uuid; print(uuid.uuid4())')
        current_session_key="$session_key"
        session_resume_count=0
        is_new_session="true"
        echo "[$(date '+%H:%M:%S')] 🔄 세션 경계: 새 세션 ${session_key} 시작 (uuid=${current_session_uuid:0:8}…)"
        send_discord_alert "🔄 **세션 전환**: ${session_key} — 컨텍스트 초기화 (/clear 대리)"
    else
        is_new_session="false"
        echo "[$(date '+%H:%M:%S')] ✅ 같은 세션 ${session_key} — 컨텍스트 유지 (resume #${session_resume_count})"
    fi

    # 3. 태스크 실행
    if ! run_task "$task_id" "$task_name" "$current_session_uuid" "$is_new_session"; then
        echo "[$(date '+%H:%M:%S')] 태스크 실패. 다음 루프에서 재시도합니다."
        # 재시도 정책: 1회차는 같은 세션 유지(실패 맥락 전달), 다음 루프의 retry_count=2 시점에서
        # 위의 중단 로직이 먼저 발동하므로 여기서는 추가 조치 없음.
        continue
    fi

    # 태스크 성공 시 같은 세션을 재사용했으면 resume 카운트 증가
    if [[ "$is_new_session" == "false" ]]; then
        ((session_resume_count++)) || true
    fi

    ((task_count++)) || true

    # 무한 루프 방지
    if [[ "$task_count" -ge "$MAX_TASKS" ]]; then
        echo "[$(date '+%H:%M:%S')] 최대 태스크 수(${MAX_TASKS}) 도달. 중단."
        send_discord_alert "⚠️ **최대 태스크 수 도달** (${MAX_TASKS}개). 러너를 중단합니다."
        exit 0
    fi

    echo "[$(date '+%H:%M:%S')] 완료 태스크 수: ${task_count}"
    echo "-----------------------------------------"
done
