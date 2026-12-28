#!/usr/bin/env bash
# AC-S1-139. Use a dedicated emulator with both debug APKs already installed.
set -euo pipefail
umask 077

platform=eee3fc4a9652b283b0f928d82b5fc9f323e5d05b
test_class=com.couli.app.FavoritesPlatformDeviceTest
runner=com.couli.app.test/androidx.test.runner.AndroidJUnitRunner
base=$(cd "$(dirname "$0")" && pwd -P)
archive=${1:-}
serial=${2:-}
adb=${ADB:-adb}

die() { echo "$*" >&2; exit 1; }
[[ -f "$archive" && "$serial" =~ ^emulator-[0-9]+$ ]] ||
  die "Usage: bash run-local.sh /path/to/platform.tar emulator-<port>"
[[ $(git get-tar-commit-id < "$archive") == "$platform" ]] ||
  die "Use git archive of the tested rebate-platform revision $platform."
[[ -z ${DOCKER_HOST:-} && $(docker context inspect --format '{{.Endpoints.docker.Host}}') == unix://* ]] ||
  die "A local Docker socket is required."
[[ -z ${ADB_SERVER_SOCKET:-} && -z ${ANDROID_ADB_SERVER_ADDRESS:-} ]] ||
  die "Use the local adb server."
device() { "$adb" -s "$serial" "$@"; }
[[ $(device shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || die "Expected an Android emulator."
device shell pm list instrumentation com.couli.app | grep -F "$runner" >/dev/null ||
  die "Install app-debug.apk and the matching androidTest APK first."
device shell run-as com.couli.app id >/dev/null || die "Expected a debug build."

work=$(mktemp -d /tmp/couli-favorites.XXXXXXXX)
pg= rd= job= api_bound= control_bound=
cleanup() {
  local result=$?
  trap - EXIT INT TERM
  set +e
  if [[ $control_bound ]]; then device reverse --remove tcp:18632; fi
  if [[ $api_bound ]]; then device reverse --remove tcp:18631; fi
  if [[ $job ]]; then
    if kill -0 "$job" 2>/dev/null; then kill -TERM -- "-$job" 2>/dev/null; fi
    wait "$job" 2>/dev/null
  fi
  for id in "$rd" "$pg"; do
    if [[ "$id" =~ ^[0-9a-f]{64}$ ]]; then
      docker stop -t 5 "$id" >/dev/null || result=1
    fi
  done
  if [[ "$work" =~ ^/tmp/couli-favorites\.[a-zA-Z0-9]{8}$ && $(realpath "$work") == "$work" ]]; then
    cd /tmp || exit 1
    rm -rf -- "$work" || result=1
  fi
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

mkdir "$work/platform"
tar -xf "$archive" -C "$work/platform"
cd "$work/platform"
test -f pnpm-lock.yaml && test -d test/spec/catalog || die "Need a complete platform archive."
spec=spec/catalog/android-favorites
mkdir "test/$spec"
cp "$base/host.int.test.ts" "test/$spec/"
# No package downloads, no local platform .env, no external DB.
unset DATABASE_URL REDIS_URL TEST_PG_ADMIN_URL TEST_REDIS_URL
pnpm install --offline --frozen-lockfile --reporter=append-only >"$work/install.log" ||
  die "Provide the platform's locked dependencies in the pnpm cache."
POSTGRES_PASSWORD=$(openssl rand -hex 24)
FIXTURE_REDIS_PASSWORD=$(openssl rand -hex 24)
export POSTGRES_PASSWORD FIXTURE_REDIS_PASSWORD
pg=$(docker run --pull never --rm -d -e POSTGRES_PASSWORD --tmpfs /var/lib/postgresql:rw \
  -p 127.0.0.1::5432 pgvector/pgvector:0.8.6-pg18-trixie)
rd=$(docker run --pull never --rm -d -e FIXTURE_REDIS_PASSWORD --tmpfs /data:rw \
  -p 127.0.0.1::6379 redis:7.4.11-alpine sh -c \
  'exec redis-server --requirepass "$FIXTURE_REDIS_PASSWORD" --save "" --appendonly no')
pg_address=$(docker port "$pg" 5432/tcp)
rd_address=$(docker port "$rd" 6379/tcp)
[[ $pg_address =~ ^127\.0\.0\.1:[0-9]+$ && $rd_address =~ ^127\.0\.0\.1:[0-9]+$ ]] ||
  die "Refusing a non-loopback database."
export TEST_PG_ADMIN_URL="postgres://postgres:$POSTGRES_PASSWORD@$pg_address/postgres"
export TEST_REDIS_URL="redis://:$FIXTURE_REDIS_PASSWORD@$rd_address/0"
unset POSTGRES_PASSWORD FIXTURE_REDIS_PASSWORD
export ANDROID_FAVORITES_READY="$work/ports.json"
cd test
setsid timeout 600 pnpm run test:int --maxWorkers=1 "$spec/host.int.test.ts" >"$work/server.log" 2>&1 &
job=$!
for ((s=0;s<180;s++)); do
  [[ -s "$ANDROID_FAVORITES_READY" ]] && break
  kill -0 "$job" 2>/dev/null || die "Local platform test failed to start."
  sleep 1
done
[[ -s "$ANDROID_FAVORITES_READY" ]] || die "Timed out waiting for the local platform."
read -r api fixture < <(node -e 'const p=require(process.env.ANDROID_FAVORITES_READY); console.log(p.api,p.fixture)')
[[ $api =~ ^[0-9]{4,5}$ && $fixture =~ ^[0-9]{4,5}$ ]] || die "Invalid local ports."
device reverse --no-rebind tcp:18631 "tcp:$api" >/dev/null
api_bound=1
device reverse --no-rebind tcp:18632 "tcp:$fixture" >/dev/null
control_bound=1
device shell am instrument -w -r -e couliFavoritesLocal 1 -e class "$test_class" "$runner" > "$work/device.log"
grep -q '^OK (1 test)' "$work/device.log" || die "Android instrumentation failed."
grep -q '^INSTRUMENTATION_STATUS_CODE: 0' "$work/device.log" || die "Android test did not run."
wait "$job" || die "Platform or PostgreSQL assertions failed."
job=
# Vitest can prepend terminal colors to console output even while redirected.
grep -oE 'API search to detail OK \([0-9]+ items\)|Android fixture check [a-z-]+ OK|HTTP totals \{[a-z0-9":,]+\}' "$work/server.log" > "$work/checks" ||
  die "No verification summary from the platform."
grep -q '^API search to detail OK ' "$work/checks" || die "Missing API search checks."
[[ $(grep -c '^Android fixture check ' "$work/checks") == 15 ]] || die "Incomplete verification output."
grep -q '^HTTP totals ' "$work/checks" || die "Missing HTTP totals."
cat "$work/checks"
echo "Android, API and PostgreSQL checks passed."
