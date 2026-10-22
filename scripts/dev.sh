#!/usr/bin/env bash
#
# Local development helper for offchain-ledger.
#
#   scripts/dev.sh check            verify prerequisites
#   scripts/dev.sh infra            start dependencies (docker-compose.yml) and wait until healthy
#   scripts/dev.sh run [args...]    check, start dependencies, then run the app in the foreground
#   scripts/dev.sh status           show dependency and app health
#   scripts/dev.sh test             run the test suite
#   scripts/dev.sh stop             stop dependencies, keeping their data
#   scripts/dev.sh reset [--yes]    stop dependencies and delete all of their data
#   scripts/dev.sh hooks            install the git hooks in .githooks (commit message checks)
#
# Extra arguments to `run` are passed to Micronaut as --key=value properties, e.g.
#   scripts/dev.sh run --logger.levels.com.offchain.ledger=DEBUG --ledger.instance=agent
#
# Environment variables are read by the app as usual (see README "Configuration"). With
# LEDGER_PROXY_HOST set (plus LEDGER_PROXY_TYPE and _PORT), `check` tests the proxy and
# reaches external hosts through it, as the app will.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

APP_PORT="${SERVER_PORT:-8080}"
HAZELCAST_PORT="${LEDGER_HAZELCAST_PORT:-5701}"
MIN_JAVA=17
PROXY_TYPE="${LEDGER_PROXY_TYPE:-HTTP}"
PROXY_HOST="${LEDGER_PROXY_HOST:-}"
PROXY_PORT="${LEDGER_PROXY_PORT:-8888}"

# External endpoints the service calls, as "Name|URL", checked by `check` (advisory only).
EXTERNAL_CHECKS=(
    # "Payments API|https://api.example.com/health"
)

if [ -t 1 ]; then
    RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; BOLD=$'\033[1m'; RESET=$'\033[0m'
else
    RED=""; GREEN=""; YELLOW=""; BOLD=""; RESET=""
fi

ok()   { printf '  %s✔%s %s\n' "$GREEN" "$RESET" "$*"; }
warn() { printf '  %s!%s %s\n' "$YELLOW" "$RESET" "$*"; }
fail() { printf '  %s✘%s %s\n' "$RED" "$RESET" "$*"; }
die()  { printf '%serror:%s %s\n' "$RED" "$RESET" "$*" >&2; exit 1; }
step() { printf '%s==>%s %s\n' "$BOLD" "$RESET" "$*"; }

has_compose() { [ -f docker-compose.yml ] || [ -f compose.yml ]; }

listening() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

java_major() {
    local java_cmd="java"
    [ -n "${JAVA_HOME:-}" ] && java_cmd="$JAVA_HOME/bin/java"
    command -v "$java_cmd" >/dev/null 2>&1 || return 1
    # first line looks like: openjdk version "21.0.5" ... or java version "1.8.0_402"
    "$java_cmd" -version 2>&1 | awk -F'"' '/version/ { split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit }'
}

# HTTP status of a GET to an external URL, through the outbound proxy when one is configured
external_status() {
    if [ -z "$PROXY_HOST" ]; then
        curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$1" || true
    elif [ "$PROXY_TYPE" = "SOCKS" ]; then
        curl -s -o /dev/null -w '%{http_code}' --max-time 8 --socks5-hostname "$PROXY_HOST:$PROXY_PORT" "$1" || true
    else
        curl -s -o /dev/null -w '%{http_code}' --max-time 8 --proxy "http://$PROXY_HOST:$PROXY_PORT" "$1" || true
    fi
}

cmd_check() {
    step "Checking prerequisites"
    local missing=0

    local major
    if major="$(java_major)" && [ -n "$major" ]; then
        if [ "$major" -ge "$MIN_JAVA" ]; then
            ok "Java $major (runs Gradle; the build's JDK 25 toolchain is downloaded if absent)"
        else
            fail "Java $major found; Gradle needs Java $MIN_JAVA or newer"
            missing=1
        fi
    else
        fail "Java not found; install a JDK (e.g. https://adoptium.net) or set JAVA_HOME"
        missing=1
    fi

    if command -v curl >/dev/null 2>&1; then ok "curl"; else fail "curl not found"; missing=1; fi

    if has_compose; then
        if ! command -v docker >/dev/null 2>&1; then
            fail "Docker not found; install Docker Desktop (or Docker Engine) to run the dependencies"
            missing=1
        elif ! docker info >/dev/null 2>&1; then
            fail "Docker is installed but not running; start Docker Desktop"
            missing=1
        elif ! docker compose version >/dev/null 2>&1; then
            fail "Docker Compose v2 not found ('docker compose'); update Docker"
            missing=1
        else
            ok "Docker $(docker version --format '{{.Server.Version}}' 2>/dev/null), Compose $(docker compose version --short 2>/dev/null)"
        fi
    fi

    if listening "$APP_PORT"; then
        fail "port $APP_PORT is in use; stop that process or set SERVER_PORT (is the app already running?)"
        missing=1
    else
        ok "port $APP_PORT available for the app"
    fi

    if listening "$HAZELCAST_PORT"; then
        warn "Hazelcast port $HAZELCAST_PORT is in use; the member will take the next free port"
    else
        ok "port $HAZELCAST_PORT available for the Hazelcast member"
    fi

    if [ -n "$PROXY_HOST" ]; then
        local code
        code="$(external_status https://www.google.com/generate_204)"
        if [ "$code" != "000" ]; then
            ok "$PROXY_TYPE proxy $PROXY_HOST:$PROXY_PORT relays to the internet"
        else
            fail "$PROXY_TYPE proxy $PROXY_HOST:$PROXY_PORT is not reachable or refuses connections"
            missing=1
        fi
    fi

    local entry name url code
    for entry in ${EXTERNAL_CHECKS[@]+"${EXTERNAL_CHECKS[@]}"}; do
        name="${entry%%|*}"; url="${entry#*|}"
        code="$(external_status "$url")"
        case "$code" in
            2??|3??) ok "$name reachable" ;;
            *) warn "$name not reachable (HTTP ${code:-none})" ;;
        esac
    done

    if [ "$(git config --get core.hooksPath || true)" = ".githooks" ]; then
        ok "git commit-message hook installed"
    else
        warn "git commit-message hook not installed; run 'scripts/dev.sh hooks'"
    fi

    if [ "$missing" -ne 0 ]; then
        die "missing prerequisites, see above"
    fi
}

cmd_infra() {
    if ! has_compose; then
        step "No docker-compose.yml; no dependencies to start"
        return
    fi
    step "Starting dependencies"
    docker compose up -d --wait
    ok "dependencies healthy"
}

cmd_run() {
    cmd_check
    cmd_infra
    step "Starting offchain-ledger on http://localhost:$APP_PORT (Ctrl-C to stop)"
    if [ "$#" -gt 0 ]; then
        exec ./gradlew run --console=plain --args="$*"
    fi
    exec ./gradlew run --console=plain
}

cmd_status() {
    step "Status"
    if has_compose; then
        docker compose ps --format '  {{.Service}}: {{.Status}}' 2>/dev/null || fail "docker compose not available"
    fi
    local health
    if health="$(curl -fsS --max-time 3 "http://localhost:$APP_PORT/health" 2>/dev/null)"; then
        # the overall status comes before the nested details: {"name":...,"status":"UP","details":{...}}
        ok "app health: $(printf '%s' "$health" | sed -E 's/^\{[^{]*"status":"([A-Z_]+)".*/\1/')"
    else
        fail "app not responding on http://localhost:$APP_PORT"
    fi
}

cmd_stop() {
    has_compose || { step "No docker-compose.yml; nothing to stop"; return; }
    step "Stopping dependencies (data is kept)"
    docker compose stop
}

cmd_reset() {
    has_compose || { step "No docker-compose.yml; nothing to reset"; return; }
    if [ "${1:-}" != "--yes" ]; then
        printf 'This deletes all local dependency data (Docker volumes). Continue? [y/N] '
        local answer
        read -r answer
        case "$answer" in
            y|Y|yes|YES) ;;
            *) die "aborted" ;;
        esac
    fi
    step "Removing dependency containers and data volumes"
    docker compose down --volumes
}

cmd_hooks() {
    step "Installing git hooks from .githooks"
    chmod +x .githooks/*
    git config core.hooksPath .githooks
    ok "commit messages are now checked against .commitlintrc.json on every commit"
}

cmd_test() {
    step "Running tests"
    exec ./gradlew test
}

usage() {
    sed -n '3,20p' "$0" | sed 's/^# \{0,1\}//'
}

command="${1:-help}"
[ "$#" -gt 0 ] && shift
case "$command" in
    check)  cmd_check ;;
    infra)  cmd_infra ;;
    run)    cmd_run "$@" ;;
    status) cmd_status ;;
    stop)   cmd_stop ;;
    reset)  cmd_reset "$@" ;;
    hooks)  cmd_hooks ;;
    test)   cmd_test ;;
    help|-h|--help) usage ;;
    *) usage; die "unknown command '$command'" ;;
esac
