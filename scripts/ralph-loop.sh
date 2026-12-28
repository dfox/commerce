#!/bin/bash
#
# Runs Claude Code over and over, each time with a fresh context, so that each run does one
# step of the spec in progress, or else of the first one queued, and commits it. The workflow
# is in .specify/memory/constitution.md.
#
# Adapted from https://github.com/fstandhartinger/ralph-wiggum (MIT), which builds on
# Geoffrey Huntley's https://github.com/ghuntley/how-to-ralph-wiggum.
#
# Usage:
#   ./scripts/ralph-loop.sh            # build until nothing is queued
#   ./scripts/ralph-loop.sh 5          # build, for at most 5 runs
#   ./scripts/ralph-loop.sh plan       # one run that writes the steps of every spec to plan
#   ./scripts/ralph-loop.sh plan 181   # one run that writes the steps of #181
#
# CLAUDE_MODEL picks the model, and CLAUDE_CMD the command, if set.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
LOG_DIR="$PROJECT_DIR/logs"
SETTINGS_FILE="$PROJECT_DIR/.specify/loop-settings.json"
CONSTITUTION="$PROJECT_DIR/.specify/memory/constitution.md"
CLAUDE_CMD="${CLAUDE_CMD:-claude}"
MODE="build"
PLAN_SPEC=""
MAX_RUNS=0
MAX_FAILURES=3

source "$SCRIPT_DIR/lib/spec_queue.sh"

case "${1:-}" in
    "") ;;
    -h|--help)
        sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'
        exit 0
        ;;
    plan)
        MODE="plan"
        PLAN_SPEC="${2:-}"
        if [[ "$PLAN_SPEC" == *[!0-9]* ]]; then
            echo "Give plan a spec's number, such as 181" >&2
            exit 1
        fi
        ;;
    *[!0-9]*)
        echo "Unknown argument: $1" >&2
        exit 1
        ;;
    *) MAX_RUNS="$1" ;;
esac

cd "$PROJECT_DIR"

if [ "$MODE" = "plan" ]; then
    PROMPT_FILE="$PROJECT_DIR/.specify/prompts/plan.md"
    # Planning compares every spec it plans with the code in one context, so it's one run
    MAX_RUNS=1
    if [ -n "$PLAN_SPEC" ]; then
        TARGET=$(find specs -maxdepth 1 -name "${PLAN_SPEC}-*.md" | head -n 1)
        if [ -z "$TARGET" ]; then
            echo "There's no spec #$PLAN_SPEC in specs/" >&2
            exit 1
        fi
    fi
else
    PROMPT_FILE="$PROJECT_DIR/.specify/prompts/build.md"
fi

BRANCH=$(git branch --show-current)
# Each run commits, so the loop stays off main and its work can be reviewed as a branch
if [ "$BRANCH" = "main" ] || [ -z "$BRANCH" ]; then
    echo "Switch to a branch first: the loop commits each step, and doesn't run on main or a detached HEAD." >&2
    exit 1
fi
if ! command -v "$CLAUDE_CMD" > /dev/null; then
    echo "Claude Code's CLI ($CLAUDE_CMD) isn't on the PATH." >&2
    exit 1
fi

CLAUDE_FLAGS=(-p --settings "$SETTINGS_FILE")
if ! grep -q "YOLO Mode: DISABLED" "$CONSTITUTION"; then
    CLAUDE_FLAGS+=(--dangerously-skip-permissions)
fi
if [ -n "${CLAUDE_MODEL:-}" ]; then
    CLAUDE_FLAGS+=(--model "$CLAUDE_MODEL")
fi

mkdir -p "$LOG_DIR"
SESSION_LOG="$LOG_DIR/ralph_session_$(date '+%Y%m%d_%H%M%S').log"
exec > >(tee -a "$SESSION_LOG") 2>&1

echo "Ralph loop, $MODE mode, on branch $BRANCH, logging to $SESSION_LOG"

RUN=0
FAILURES=0
while true; do
    if [ "$MAX_RUNS" -gt 0 ] && [ "$RUN" -ge "$MAX_RUNS" ]; then
        [ "$MODE" = "build" ] && echo "Stopped after $MAX_RUNS runs."
        break
    fi
    if [ "$MODE" = "plan" ]; then
        if [ -n "$PLAN_SPEC" ]; then
            SPEC="$TARGET"
            PROMPT=$(cat "$PROMPT_FILE"; echo; echo "Plan only #$PLAN_SPEC, in $TARGET, whatever its status.")
        else
            SPEC=$(specs_to_plan specs | tr '\n' ' ')
            PROMPT=$(cat "$PROMPT_FILE")
        fi
        if [ -z "$SPEC" ]; then
            echo "No spec is planned, queued or in progress."
            break
        fi
    else
        SPEC=$(next_spec specs)
        PROMPT=$(cat "$PROMPT_FILE")
        if [ -z "$SPEC" ]; then
            echo "No spec is in progress or queued."
            break
        fi
    fi

    RUN=$((RUN + 1))
    LOG_FILE="$LOG_DIR/ralph_run_${RUN}_$(date '+%Y%m%d_%H%M%S').log"
    HEAD_BEFORE=$(git rev-parse HEAD)
    echo ""
    echo "Run $RUN, $(date '+%H:%M:%S'): $SPEC"

    if ! OUTPUT=$(printf '%s\n' "$PROMPT" | "$CLAUDE_CMD" "${CLAUDE_FLAGS[@]}" 2>&1 | tee "$LOG_FILE"); then
        echo "Claude Code failed. See $LOG_FILE"
        FAILURES=$((FAILURES + 1))
    elif echo "$OUTPUT" | grep -q "<promise>ALL_DONE</promise>"; then
        echo "Nothing left to do."
        break
    elif ! echo "$OUTPUT" | grep -q "<promise>DONE</promise>"; then
        echo "No DONE signal, so the step isn't finished. See $LOG_FILE"
        FAILURES=$((FAILURES + 1))
    elif [ "$(git rev-parse HEAD)" = "$HEAD_BEFORE" ]; then
        # A finished step is always committed, so DONE without a commit is a run that went wrong
        echo "DONE, but nothing was committed. See $LOG_FILE"
        FAILURES=$((FAILURES + 1))
    elif [ "$MODE" = "plan" ] && git diff --name-only "$HEAD_BEFORE" HEAD | grep -qv '^specs/'; then
        # A plan only writes specs, so anything else in its commits is a run that started building
        echo "The plan changed files outside specs/, which it mustn't. Review the commits since $HEAD_BEFORE"
        exit 1
    else
        echo "Committed: $(git log -1 --format=%s)"
        FAILURES=0
    fi

    if [ "$FAILURES" -ge "$MAX_FAILURES" ]; then
        echo "Stopped after $MAX_FAILURES runs in a row that didn't finish a step."
        echo "The step may need splitting, or a decision. See the logs in $LOG_DIR"
        exit 1
    fi
done
