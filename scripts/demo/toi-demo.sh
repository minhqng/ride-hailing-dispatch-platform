#!/usr/bin/env bash
# TỚI one-click demo for a Linux laptop (built and tested on NixOS).
#
# One command prepares and starts everything the live two-device demo needs,
# then follows a readable flow log in the terminal:
#   - Android SDK, emulator, API 36 image and JDK 17 from nixpkgs
#     (scripts/demo/android-sdk.nix; no FHS environment needed);
#   - two tuned AVDs, TOI_Rider and TOI_Driver, on KVM with the host GPU;
#   - the integration stack (compose.yaml + compose.integration.yaml) with the
#     Gateway on 127.0.0.1:8090 and self-hosted Valhalla routing;
#   - demo accounts, the demo Driver row and profile, and a scoped reset of
#     leftover active demo trips;
#   - the qaRelease APK for http://127.0.0.1:8090/, installed on both
#     emulators behind `adb reverse`, permissions granted, app launched.
#
# Every step is idempotent. The first run downloads several GB and builds the
# backend images, routing tiles and APK; later runs only start what is not
# already running.
#
# Usage: scripts/demo/toi-demo.sh [command] [options]
#   start              (default) prepare + start everything, then follow the flow log
#   monitor            follow the flow log (trips, Driver, matching, payments)
#   logs [service...]  follow raw backend logs (default: all backend services)
#   status             pre-demo checklist
#   reset              clear active demo trips and put the demo Driver OFFLINE
#   layout             under niri: TOI_Rider | this terminal | TOI_Driver on one
#                      screen (start does this; re-run after moving windows)
#   gps [LAT,LON]      move both devices to the laptop's current position (or
#                      LAT,LON; `gps fixed` = Hoàn Kiếm Lake)
#   stop [--wipe]      stop emulators, Valhalla and the stack; --wipe also
#                      deletes the integration data volumes
#   studio             open android/ in Android Studio (nixpkgs) with the same SDK/AVDs
#   install-launcher   add a "TỚI Demo" desktop entry that runs `start` in a terminal
# Options for start:
#   -v, --verbose      stream every command's output instead of a status line
#   --rebuild-apk      rebuild the APK even when android/ did not change
#   --no-monitor       exit after setup instead of following the flow log
# Environment:
#   TOI_EMULATOR_GPU   emulator -gpu mode (default host; swiftshader_indirect
#                      is the software fallback)
#   TOI_EMULATOR_DNS   DNS servers for the emulators (default 1.1.1.1,8.8.8.8;
#                      some ISP resolvers do not answer for openstreetmap.org,
#                      which the app's place search and pickup address need)
#   TOI_DEMO_LOCATION  where the devices are: auto (default: the laptop's position
#                      from GeoClue Wi-Fi positioning), LAT,LON, or fixed (Hoàn Kiếm)
#   TOI_DEMO_STATE     state directory (default ~/.local/state/toi-demo)
#
# LOCAL DEMO ONLY: never point this at a shared or production host.

set -Eeuo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
REPO=$(cd -- "$SCRIPT_DIR/../.." && pwd)
PROJECT=ride-hailing-mobile-integration
NETWORK=${PROJECT}_default
STATE=${TOI_DEMO_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/toi-demo}
LOGS=$STATE/logs
TOOLCHAIN=$STATE/toolchain
GATEWAY_PORT=8090
GATEWAY=http://127.0.0.1:$GATEWAY_PORT
VALHALLA_DIR=$REPO/infra/routing/valhalla/data
VALHALLA_IMAGE=ghcr.io/valhalla/valhalla-scripted:latest
VALHALLA_CONTAINER=toi-valhalla
VALHALLA_PBF_URL=https://download.geofabrik.de/asia/vietnam/vietnam-latest.osm.pbf
APP_ID=dev.ridehailing.mobile.qa
APP_ACTIVITY=dev.ridehailing.mobile.MainActivity
APK=$STATE/TOI-demo.apk
SYSTEM_IMAGE='system-images;android-36;google_apis;x86_64'

RIDER_ID='rider-demo@toi.local'
RIDER_PW='RiderDemo123!'
DRIVER_ID='driver-demo@toi.local'
DRIVER_PW='DriverDemo123!'

# AVD|console port|latitude|longitude|role label. The Rider waits at Hoàn Kiếm
# Lake; the Driver is ~550 m away, inside the first 3 km matching ring.
EMULATORS=(
  "TOI_Rider|5554|21.0287|105.8524|Rider"
  "TOI_Driver|5556|21.0245|105.8490|Driver"
)
# Where the demo takes place, set by locate(). The Rider stands on this point
# and the Driver keeps its default offset from the Rider (about 550 m), so the
# pickup approach stays short wherever the demo is.
DEMO_LAT=
DEMO_LON=
DEMO_PLACE=

COMPOSE=(docker compose -p "$PROJECT" -f "$REPO/compose.yaml" -f "$REPO/compose.integration.yaml")
BACKEND_SERVICES=(gateway identity trip driver matching payment notification)
# Works whether or not the Nix configuration enables these features.
NIX=(nix --extra-experimental-features 'nix-command flakes')

VERBOSE=0
REBUILD_APK=0
MONITOR=1
CHILD=
START_LOCK=

# ---------------------------------------------------------------------------
# Output

if [[ -t 1 ]]; then
  C0=$'\e[0m' CB=$'\e[1m' CD=$'\e[2m' CR=$'\e[31m' CG=$'\e[32m' CY=$'\e[33m'
  CBL=$'\e[34m' CC=$'\e[36m'
else
  C0='' CB='' CD='' CR='' CG='' CY='' CBL='' CC=''
fi

STEP=0
STEP_TOTAL=7
ts() { date +%H:%M:%S; }
rule() { # N: a horizontal rule N characters wide
  local line
  printf -v line '%*s' "$1" ''
  printf '%s' "${line// /━}"
}
step() {
  STEP=$((STEP + 1))
  local title="[$STEP/$STEP_TOTAL] $1"
  printf '\n%s━━ %s %s%s\n' "$CB$CC" "$title" "$(rule $((${#title} < 70 ? 74 - ${#title} : 3)))" "$C0"
}
info() { printf '%s %s·%s %s\n' "$CD$(ts)$C0" "$CBL" "$C0" "$*"; }
ok() { printf '%s %s✔%s %s\n' "$CD$(ts)$C0" "$CG" "$C0" "$*"; }
warn() { printf '%s %s⚠ %s%s\n' "$CD$(ts)$C0" "$CY" "$*" "$C0"; }
die() {
  printf '%s %s✘ %s%s\n' "$CD$(ts)$C0" "$CR" "$*" "$C0" >&2
  exit 1
}

on_interrupt() {
  [[ -n $CHILD ]] && kill "$CHILD" 2>/dev/null || true
  printf '\n'
  warn "Stopped on request. The emulators and the backend keep running; turn them off with: scripts/demo/toi-demo.sh stop"
  exit 130
}
trap on_interrupt INT TERM

# run LABEL LOGNAME CMD...: runs CMD with its output kept in $LOGS/LOGNAME.log.
# A terminal sees a live status line carrying the latest output line; with
# --verbose (or without a terminal) the output is streamed instead. On failure
# the last lines and the log path are printed.
run() {
  local label=$1 log=$LOGS/$2.log
  shift 2
  local started=$SECONDS rc=0
  if [[ $VERBOSE == 1 || ! -t 1 ]]; then
    info "$label"
    set +e
    "$@" 2>&1 | tee "$log" | sed -u "s/^/    ${CD}│${C0} /"
    rc=${PIPESTATUS[0]}
    set -e
  else
    "$@" >"$log" 2>&1 </dev/null &
    CHILD=$!
    local frames=(⠋ ⠙ ⠹ ⠸ ⠼ ⠴ ⠦ ⠧ ⠇ ⠏) i=0 line width
    while kill -0 "$CHILD" 2>/dev/null; do
      line=$(tail -c 2000 "$log" 2>/dev/null | tr '\r' '\n' | sed 's/\x1b\[[0-9;]*[A-Za-z]//g' |
        grep -v '^[[:space:]]*$' | tail -n 1 || true)
      width=$(($(tput cols 2>/dev/null || echo 120) - ${#label} - 18))
      ((width < 10)) && width=10
      printf '\r\e[K  %s%s%s %s %s(%ds) %s%s' "$CC" "${frames[i++ % 10]}" "$C0" "$label" \
        "$CD" $((SECONDS - started)) "${line:0:width}" "$C0"
      sleep 0.25
    done
    wait "$CHILD" || rc=$?
    CHILD=
    printf '\r\e[K'
  fi
  if ((rc != 0)); then
    printf '%s %s✘ %s failed (exit %d). Last lines of %s:%s\n' "$CD$(ts)$C0" "$CR" \
      "$label" "$rc" "$log" "$C0" >&2
    tail -n 30 "$log" | sed "s/^/    ${CD}│${C0} /" >&2
    return "$rc"
  fi
  ok "$label ${CD}($((SECONDS - started))s)${C0}"
}

# ---------------------------------------------------------------------------
# Small helpers

clamp() { local v=$1 lo=$2 hi=$3; ((v < lo)) && v=$lo; ((v > hi)) && v=$hi; echo "$v"; }

env_get() { # KEY [default]: value from .env without sourcing the file
  local value=''
  [[ -f $REPO/.env ]] && value=$(sed -n "s/^$1=//p" "$REPO/.env" | tail -n 1)
  printf '%s' "${value:-${2:-}}"
}

http_code() { curl -s -o /dev/null -w '%{http_code}' --max-time "${2:-5}" "$1" 2>/dev/null || true; }

wait_http() { # URL SECONDS: wait until URL answers 200
  local url=$1 deadline=$((SECONDS + $2))
  until [[ $(http_code "$url") == 200 ]]; do
    ((SECONDS > deadline)) && return 1
    echo "waiting for $url"
    sleep 2
  done
  echo "$url ready"
}

pg_container() {
  docker ps -q --filter "label=com.docker.compose.project=$PROJECT" \
    --filter label=com.docker.compose.service=postgres | head -n 1
}

psql_db() { # DB: SQL from stdin, unaligned output with '|' separators
  local pg
  pg=$(pg_container)
  [[ -n $pg ]] || die "No PostgreSQL container found for project $PROJECT."
  docker exec -i "$pg" psql -U postgres -d "$1" -v ON_ERROR_STOP=1 -qAt -F '|'
}

sql_literal() { printf "'%s'" "${1//\'/\'\'}"; }

use_toolchain() {
  export ANDROID_HOME=$TOOLCHAIN/android-sdk
  export ANDROID_SDK_ROOT=$ANDROID_HOME
  export JAVA_HOME=$TOOLCHAIN/jdk
  export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$JAVA_HOME/bin:$PATH
  AVD_HOME=${ANDROID_AVD_HOME:-$HOME/.android/avd}
}

have_toolchain() { [[ -x $TOOLCHAIN/android-sdk/emulator/emulator && -x $TOOLCHAIN/jdk/bin/java ]]; }

emulator_serial() { echo "emulator-$1"; }

emulator_is() { # PORT AVD: the emulator on PORT is running AVD
  local name
  name=$(adb -s "emulator-$1" emu avd name 2>/dev/null | head -n 1 | tr -d '\r') || true
  [[ $name == "$2" ]]
}

# ---------------------------------------------------------------------------
# Steps

preflight() {
  step "Check the machine"
  [[ $(uname -s) == Linux && $(uname -m) == x86_64 ]] || die "This script is for Linux x86_64."
  local c
  for c in docker nix python3 curl git ss; do
    command -v "$c" >/dev/null || die "Missing command '$c'."
  done
  [[ -r /dev/kvm && -w /dev/kvm ]] ||
    die "/dev/kvm is not usable: enable VT-x/AMD-V in the BIOS and add your user to the kvm group."
  docker info >/dev/null 2>&1 || die "The Docker daemon is not running, or your user is not in the docker group."
  docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is missing."
  [[ -z ${COMPOSE_PROJECT_NAME:-} || $COMPOSE_PROJECT_NAME == "$PROJECT" ]] ||
    die "COMPOSE_PROJECT_NAME=$COMPOSE_PROJECT_NAME conflicts with project $PROJECT."
  [[ -n ${DISPLAY:-} ]] || die "No DISPLAY (X11/XWayland) to show the emulator windows."

  # The Gateway port must be free or already ours.
  if [[ -n $(ss -ltnH "sport = :$GATEWAY_PORT" 2>/dev/null) ]] &&
    [[ -z $(docker ps -q --filter "label=com.docker.compose.project=$PROJECT" \
      --filter label=com.docker.compose.service=gateway) ]]; then
    die "Port $GATEWAY_PORT is used by another program; the demo APK needs exactly this port."
  fi

  local cpus mem_gb free_gb
  cpus=$(nproc)
  mem_gb=$(awk '/MemTotal/ {printf "%d", $2 / 1048576}' /proc/meminfo)
  free_gb=$(awk '/MemAvailable/ {printf "%d", $2 / 1048576}' /proc/meminfo)
  ok "CPU $cpus threads, RAM $mem_gb GB ($free_gb GB free), KVM ready, Docker $(docker version --format '{{.Server.Version}}')"
  ((free_gb >= 12)) ||
    warn "Only $free_gb GB of RAM is free: the two emulators and the backend need about 14 GB, so close some applications."
}

toolchain() {
  step "Android SDK, emulator and the two AVDs"
  local nixfile=$SCRIPT_DIR/android-sdk.nix
  if ! have_toolchain || [[ $(stat -c %Y "$nixfile") -gt $(stat -c %Y "$TOOLCHAIN") ]]; then
    info "Downloading the Android SDK, emulator, API 36 system image (Google APIs x86_64) and JDK 17 from nixpkgs (first run ~3 GB)."
    info "Downloading these packages means accepting the Android SDK license: https://developer.android.com/studio/terms"
    run "Prepare the Android SDK + emulator + JDK 17" toolchain \
      "${NIX[@]}" build --impure --file "$nixfile" --out-link "$TOOLCHAIN" -L
  else
    ok "Android SDK + emulator + JDK 17 already installed"
  fi
  use_toolchain

  # Each AVD gets a fifth of the host threads (2-4 vCPU) and a tenth of the
  # RAM (2-4 GB): enough for a smooth Compose + MapLibre app while two
  # emulators, the backend and Gradle share the laptop.
  local ncore ram_mb entry name port lat lon label config avdmanager
  avdmanager=$(compgen -G "$ANDROID_HOME/cmdline-tools/*/bin/avdmanager" | head -n 1)
  ncore=$(clamp $(($(nproc) / 5)) 2 4)
  ram_mb=$(clamp $(($(awk '/MemTotal/ {print int($2 / 1024)}' /proc/meminfo) / 10 / 512 * 512)) 2048 4096)
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    config=$AVD_HOME/$name.avd/config.ini
    if [[ ! -f $config ]]; then
      run "Create emulator $name ($label)" "avd-$name" bash -c \
        'echo no | "$0" create avd --force --name "$1" --package "$2" --device pixel_7' \
        "$avdmanager" "$name" "$SYSTEM_IMAGE"
    fi
    avd_tune "$config" "$name" "$label" "$ncore" "$ram_mb"
  done
  ok "Emulators TOI_Rider + TOI_Driver: Pixel 7, Android 16 (API 36), ${ncore} vCPU, ${ram_mb} MB RAM, GPU ${TOI_EMULATOR_GPU:-host}, KVM"
}

avd_tune() { # CONFIG NAME LABEL NCORE RAM_MB: (re)apply the performance profile
  python3 - "$@" "${TOI_EMULATOR_GPU:-host}" <<'PY'
import pathlib, sys
config, name, label, ncore, ram, gpu = sys.argv[1:7]
want = {
    "avd.ini.displayname": f"{name} ({label})",
    "hw.cpu.ncore": ncore,
    "hw.ramSize": f"{ram}M",
    "vm.heapSize": "512M",
    "hw.gpu.enabled": "yes",
    "hw.gpu.mode": gpu,
    "hw.keyboard": "yes",          # type with the laptop keyboard
    "hw.audioInput": "no",
    "hw.audioOutput": "yes",       # Driver voice navigation
    "hw.camera.back": "none",
    "hw.camera.front": "none",
    "hw.gps": "yes",
    "showDeviceFrame": "no",
    "fastboot.forceColdBoot": "yes",
    "fastboot.forceFastBoot": "no",
}
path = pathlib.Path(config)
lines = [l for l in path.read_text().splitlines() if l.split("=", 1)[0].strip() not in want]
path.write_text("\n".join(lines + [f"{k}={v}" for k, v in want.items()]) + "\n")
PY
}

start_emulators() {
  adb start-server >/dev/null 2>&1 || true
  local entry name port lat lon label serial log
  local args
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    serial=$(emulator_serial "$port")
    if emulator_is "$port" "$name"; then
      ok "$name ($label) is already running on $serial, reusing it"
      continue
    fi
    if adb devices | grep -q "^${serial}[[:space:]]" || [[ -n $(ss -ltnH "sport = :$port" 2>/dev/null) ]]; then
      die "Port $port ($serial) is used by another emulator/program; close it and run this again."
    fi
    log=$LOGS/emulator-$name.log
    args=(-avd "$name" -port "$port" -gpu "${TOI_EMULATOR_GPU:-host}" -accel on -no-boot-anim
      -camera-back none -camera-front none -timezone Asia/Ho_Chi_Minh -netdelay none -netspeed full
      -dns-server "${TOI_EMULATOR_DNS:-1.1.1.1,8.8.8.8}"
      # Always cold boot: restoring a quick-boot snapshot with the host GPU can
      # crash the emulator, and a fresh boot also starts the app from a clean state.
      -no-snapshot)
    # Detached from this terminal so closing it does not kill the demo devices.
    (cd "$STATE" && setsid nohup emulator "${args[@]}" >"$log" 2>&1 </dev/null &)
    info "Starting $name ($label) on $serial (in the background, log: $log)"
  done
}

wait_boot() { # PORT NAME: wait for sys.boot_completed, fail fast if the emulator exits
  local serial deadline=$((SECONDS + 420))
  serial=$(emulator_serial "$1")
  until [[ $(adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; do
    if ! pgrep -f -- "-avd $2( |$)" >/dev/null; then
      echo "emulator $2 exited; last lines of its log:"
      tail -n 20 "$LOGS/emulator-$2.log"
      return 1
    fi
    ((SECONDS > deadline)) && {
      echo "timeout waiting for $serial"
      return 1
    }
    echo "waiting for $serial to finish booting"
    sleep 2
  done
  echo "$serial booted"
}

prepare_env() {
  step "Configure .env and service tokens"
  if [[ ! -f $REPO/.env ]] && docker volume inspect "${PROJECT}_pgdata" >/dev/null 2>&1; then
    die "There is no .env, but the old data volume ${PROJECT}_pgdata still exists (with old passwords). Run 'scripts/demo/toi-demo.sh stop --wipe' and try again."
  fi
  local result
  result=$(python3 - "$REPO" <<'PY'
import base64, json, os, pathlib, re, secrets, subprocess, sys, time

repo = pathlib.Path(sys.argv[1])
env_path = repo / ".env"
created = not env_path.exists()
if not created:
    os.chmod(env_path, 0o600)
# Built in memory and written once at the end, so an interrupted first run never
# leaves the example's placeholder passwords behind.
lines = (repo / ".env.example" if created else env_path).read_text().splitlines()
pattern = re.compile(r"^([A-Za-z_][A-Za-z0-9_]*)=(.*)$")

def get(key):
    value = None
    for line in lines:
        m = pattern.match(line)
        if m and m.group(1) == key:
            value = m.group(2).strip()
    return value

def put(key, value):
    for i, line in enumerate(lines):
        m = pattern.match(line)
        if m and m.group(1) == key:
            lines[i] = f"{key}={value}"
            return
    lines.append(f"{key}={value}")

def weak(value):
    v = (value or "").strip().lower()
    return not v or any(m in v for m in ("change-me", "changeme", "placeholder", "example", "replace-me", "your-", "todo"))

changes = []
# Database/broker passwords are only generated for a new .env: an initialised
# volume keeps the passwords it was created with.
for key in ("POSTGRES_SUPERUSER_PASSWORD", "IDENTITY_DB_PASSWORD", "DRIVER_DB_PASSWORD",
            "TRIP_DB_PASSWORD", "MATCHING_DB_PASSWORD", "PAYMENT_DB_PASSWORD",
            "NOTIFICATION_DB_PASSWORD", "RABBITMQ_PASSWORD"):
    if created or not get(key):
        put(key, secrets.token_urlsafe(24))
if created:
    put("GATEWAY_PORT", "8090")
    changes.append("created")

if weak(get("INTEGRATION_AUTH_SIGNING_KEY")):
    put("INTEGRATION_AUTH_SIGNING_KEY", secrets.token_urlsafe(48))
    changes.append("signing-key")
for key, default in (("INTEGRATION_AUTH_ISSUER", "ride-hailing-local"),
                     ("INTEGRATION_AUTH_AUDIENCE", "ride-hailing-mobile")):
    if not get(key):
        put(key, default)

# Identity issues the app tokens that Gateway/Trip/Driver/Matching validate,
# so it signs with the same issuer/audience/key as the integration overlay.
put("IDENTITY_PRODUCTION_ENABLED", "true")
put("IDENTITY_DB_MIGRATE_ON_STARTUP", "true")
put("IDENTITY_AUTH_ISSUER", get("INTEGRATION_AUTH_ISSUER"))
put("IDENTITY_AUTH_AUDIENCE", get("INTEGRATION_AUTH_AUDIENCE"))
put("IDENTITY_AUTH_SIGNING_KEY", get("INTEGRATION_AUTH_SIGNING_KEY"))
admin = get("IDENTITY_ADMIN_KEY")
if weak(admin) or len(admin) < 16:
    put("IDENTITY_ADMIN_KEY", secrets.token_urlsafe(24))
mfa = get("IDENTITY_MFA_ENCRYPTION_KEY")
try:
    mfa_ok = len(base64.b64decode(mfa or "", validate=True)) == 32
except ValueError:
    mfa_ok = False
if not mfa_ok:
    put("IDENTITY_MFA_ENCRYPTION_KEY", base64.b64encode(secrets.token_bytes(32)).decode())
if not get("PAYMENT_SANDBOX_SECRET"):
    put("PAYMENT_SANDBOX_SECRET", secrets.token_urlsafe(32))
if get("PAYMENT_SANDBOX_PUBLIC_BASE_URL") is None:
    put("PAYMENT_SANDBOX_PUBLIC_BASE_URL", "")

# Services read their bearer token once, at container start, so a token that
# expires mid-demo breaks service-to-service calls until a restart. Mint 7-day
# tokens (the local maximum) whenever the current one is missing, signed for
# another issuer/audience, or has less than 2 days left; a changed token makes
# Compose recreate the services that use it.
def claims(token):
    try:
        payload = token.split(".")[1]
        return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    except Exception:
        return None

key = get("INTEGRATION_AUTH_SIGNING_KEY")
issuer = get("INTEGRATION_AUTH_ISSUER")
audience = get("INTEGRATION_AUTH_AUDIENCE")
mint_env = dict(os.environ, INTEGRATION_AUTH_SIGNING_KEY=key,
                INTEGRATION_AUTH_ISSUER=issuer, INTEGRATION_AUTH_AUDIENCE=audience)
minted = 0
for var, role, subject in (("INTEGRATION_TRIP_SERVICE_TOKEN", "TripService", "trip-service"),
                           ("INTEGRATION_DRIVER_SERVICE_TOKEN", "DriverService", "driver-service"),
                           ("INTEGRATION_MATCHING_SERVICE_TOKEN", "MatchingService", "matching-service")):
    c = claims(get(var) or "")
    aud = c.get("aud") if c else None
    fresh = (c is not None and "signing-key" not in changes and c.get("iss") == issuer
             and (aud == audience or (isinstance(aud, list) and audience in aud))
             and int(c.get("exp", 0)) - time.time() > 48 * 3600)
    if not fresh:
        out = subprocess.run([sys.executable, str(repo / "scripts/local-integration/mint-token.py"),
                              "--role", role, "--subject", subject, "--minutes", "10080"],
                             env=mint_env, capture_output=True, text=True)
        token = out.stdout.strip().splitlines()[-1] if out.stdout.strip() else ""
        if out.returncode != 0 or token.count(".") != 2:
            sys.exit(f"mint-token.py failed for {role}: {out.stderr.strip()[-300:]}")
        put(var, token)
        minted += 1
if minted:
    changes.append(f"tokens:{minted}")

tmp = env_path.with_name(".env.toi-demo.tmp")
fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
os.fchmod(fd, 0o600)
with os.fdopen(fd, "w") as handle:
    handle.write("\n".join(lines) + "\n")
os.replace(tmp, env_path)
print(" ".join(changes))
PY
  ) || die "Could not prepare .env."
  [[ $result == *created* ]] && ok "Created a new .env with random passwords/keys (local use only, never commit it)"
  [[ $result == *signing-key* ]] && ok "Generated a new local JWT signing key"
  if [[ $result =~ tokens:([0-9]) ]]; then
    ok "Minted ${BASH_REMATCH[1]} new service tokens (valid for 7 days)"
  else
    ok "Service tokens are valid for more than 2 days, keeping them"
  fi
  # The APK is built for :8090 and the Gateway runs in Development mode, so pin
  # the port and the loopback bind; shell values win over .env for Compose.
  export GATEWAY_PORT GATEWAY_BIND=127.0.0.1
  [[ $(env_get GATEWAY_PORT 8080) == "$GATEWAY_PORT" ]] ||
    info ".env sets another GATEWAY_PORT; this script uses $GATEWAY_PORT for the Gateway (the demo APK points to it)."
}

valhalla_tiles() {
  local pbf=$VALHALLA_DIR/vietnam-latest.osm.pbf marker=$VALHALLA_DIR/tiles/.tiles-complete
  if [[ -f $marker && -f $VALHALLA_DIR/config/valhalla.json ]]; then
    ok "Valhalla routing data (OSM Vietnam) is already there"
    return
  fi
  mkdir -p "$VALHALLA_DIR/config" "$VALHALLA_DIR/tiles"
  if [[ ! -s $pbf ]]; then
    # The partial name still matches the data/*.pbf ignore rule.
    run "Download the OSM Vietnam map (~320 MB)" valhalla-download \
      curl -fL --retry 3 --retry-delay 5 -o "$VALHALLA_DIR/vietnam-latest.part.pbf" "$VALHALLA_PBF_URL"
    mv "$VALHALLA_DIR/vietnam-latest.part.pbf" "$pbf"
  fi
  local jobs user
  jobs=$(clamp $(($(nproc) / 2)) 2 12)
  user="$(id -u):$(id -g)"
  run "Create the Valhalla configuration" valhalla-config \
    docker run --rm --user "$user" -v "$VALHALLA_DIR:/data" --entrypoint sh "$VALHALLA_IMAGE" -lc \
    "valhalla_build_config --mjolnir-tile-dir /data/tiles --mjolnir-concurrency $jobs \
       --mjolnir-admin /data/admin.sqlite -o /data/config/valhalla.json"
  run "Build the Vietnam routing tiles ($jobs threads, a few minutes)" valhalla-tiles \
    docker run --rm --user "$user" -v "$VALHALLA_DIR:/data" --entrypoint valhalla_build_tiles \
    "$VALHALLA_IMAGE" -c /data/config/valhalla.json /data/vietnam-latest.osm.pbf
  touch "$marker"
}

valhalla_start() {
  local threads
  threads=$(clamp $(($(nproc) / 4)) 2 8)
  if docker container inspect "$VALHALLA_CONTAINER" >/dev/null 2>&1; then
    if [[ $(docker inspect -f '{{.State.Running}}' "$VALHALLA_CONTAINER") != true ]]; then
      docker start "$VALHALLA_CONTAINER" >/dev/null
    fi
  else
    # Loopback-only: clients reach routing through the Gateway, never 8002.
    docker run -d --name "$VALHALLA_CONTAINER" --restart unless-stopped \
      --user "$(id -u):$(id -g)" -p 127.0.0.1:8002:8002 -v "$VALHALLA_DIR:/data" \
      --entrypoint valhalla_service "$VALHALLA_IMAGE" /data/config/valhalla.json "$threads" >/dev/null
  fi
  if ! docker inspect -f '{{json .NetworkSettings.Networks}}' "$VALHALLA_CONTAINER" | grep -q "\"$NETWORK\""; then
    docker network connect --alias valhalla "$NETWORK" "$VALHALLA_CONTAINER"
  fi
  run "Wait for Valhalla" valhalla-wait wait_http http://127.0.0.1:8002/status 120
  local route
  route=$(curl -s --max-time 10 -X POST http://127.0.0.1:8002/route -H 'Content-Type: application/json' \
    -d '{"locations":[{"lat":21.0287,"lon":105.8524},{"lat":21.0313,"lon":105.8128}],"costing":"auto","units":"kilometers"}' |
    python3 -c 'import json,sys; s=json.load(sys.stdin)["trip"]["summary"]; print("%.1f km, %.0f min" % (s["length"], s["time"] / 60))' 2>/dev/null) ||
    die "Valhalla does not return a route; see: docker logs $VALHALLA_CONTAINER"
  ok "Valhalla route Hoàn Kiếm Lake → Lotte Center: $route"
}

backend() {
  step "Backend: PostgreSQL, Redis, RabbitMQ, 7 .NET services and Valhalla"
  valhalla_tiles
  run "Build + start the backend (the first .NET image build takes a few minutes)" backend-up \
    "${COMPOSE[@]}" --progress plain up -d --build --wait --wait-timeout 900
  run "Wait for the Gateway $GATEWAY/health/ready" gateway-wait wait_http "$GATEWAY/health/ready" 180
  valhalla_start
}

api() { # METHOD PATH [JSON] [ADMIN]: prints the HTTP status; body in $API_BODY
  local tmp args=(-s -o /dev/stdout -w '\n%{http_code}' --max-time 20 -X "$1" "$GATEWAY$2"
    -H 'Content-Type: application/json')
  [[ -n ${3:-} ]] && args+=(--data "$3")
  if [[ -n ${4:-} ]]; then
    # The admin key goes through stdin, not the process arguments.
    tmp=$(printf 'X-Identity-Admin-Key: %s\n' "$(env_get IDENTITY_ADMIN_KEY)" | curl "${args[@]}" -H @-) || true
  else
    tmp=$(curl "${args[@]}") || true
  fi
  API_BODY=${tmp%$'\n'*}
  API_STATUS=${tmp##*$'\n'}
}

login_ok() { # IDENTIFIER PASSWORD
  api POST /auth/login "{\"accountIdentifier\":\"$1\",\"password\":\"$2\"}"
  [[ $API_STATUS == 200 && $API_BODY == *accessToken* ]]
}

seed() {
  step "Demo accounts and data"
  local who
  api POST /auth/register "{\"accountIdentifier\":\"$RIDER_ID\",\"password\":\"$RIDER_PW\",\"displayName\":\"Khách Demo\",\"role\":\"Rider\"}"
  [[ $API_STATUS == 201 || $API_STATUS == 409 ]] || die "Rider registration failed, HTTP $API_STATUS: $API_BODY"
  api POST /auth/register "{\"accountIdentifier\":\"$DRIVER_ID\",\"password\":\"$DRIVER_PW\",\"displayName\":\"Tài xế Demo\",\"role\":\"Driver\"}"
  [[ $API_STATUS == 201 || $API_STATUS == 409 ]] || die "Driver registration failed, HTTP $API_STATUS: $API_BODY"
  api POST "/auth/accounts/${DRIVER_ID/@/%40}/approve" '' admin
  [[ $API_STATUS == 200 ]] || die "Driver approval failed, HTTP $API_STATUS."
  for who in "$RIDER_ID|$RIDER_PW" "$DRIVER_ID|$DRIVER_PW"; do
    login_ok "${who%%|*}" "${who#*|}" ||
      die "Cannot sign in as ${who%%|*} (HTTP $API_STATUS). Does an old account have another password? Use 'stop --wipe' to start clean."
  done
  ok "The Rider and (approved) Driver accounts can sign in"

  local driver_db trip_db active status
  driver_db=$(env_get POSTGRES_DB_DRIVER driver_db)
  trip_db=$(env_get POSTGRES_DB_TRIP trip_db)
  active=$(psql_db "$trip_db" <<<"SELECT count(*) FROM trips WHERE (rider_id = $(sql_literal "$RIDER_ID") OR assigned_driver_id = $(sql_literal "$DRIVER_ID")) AND state NOT IN ('COMPLETED','CANCELLED','MATCH_FAILED');")
  status=$(psql_db "$driver_db" <<<"SELECT status FROM drivers WHERE driver_id = $(sql_literal "$DRIVER_ID");")
  if ((active > 0)) || [[ $status == RESERVED || $status == ON_TRIP ]]; then
    warn "Unfinished demo trips: $active (Driver: ${status:-none}); clearing them so the demo starts clean."
    reset_demo
  fi

  # Seed the Driver authority row (driver_id = JWT subject) when it is missing,
  # then fill only empty profile fields so manual edits survive re-runs. A new
  # row starts OFFLINE: an AVAILABLE row without a device session makes the app
  # show "online" while it shares no location, so Matching never offers a trip.
  # Going online in the app starts the session and the location stream.
  psql_db "$driver_db" >/dev/null <<SQL
INSERT INTO drivers (driver_id, status, version, reservation_id, reserved_trip_id, created_at, updated_at, session_epoch)
VALUES ($(sql_literal "$DRIVER_ID"), 'OFFLINE', 0, NULL, NULL, now(), now(), 0)
ON CONFLICT (driver_id) DO NOTHING;
UPDATE drivers
   SET display_name  = COALESCE(NULLIF(display_name, ''), 'Tài xế Demo'),
       vehicle_model = COALESCE(NULLIF(vehicle_model, ''), 'Toyota Vios'),
       vehicle_color = COALESCE(NULLIF(vehicle_color, ''), 'Trắng'),
       vehicle_plate = COALESCE(NULLIF(vehicle_plate, ''), '30A-123.45')
 WHERE driver_id = $(sql_literal "$DRIVER_ID");
SQL
  local row
  row=$(psql_db "$driver_db" <<<"SELECT status, display_name, vehicle_model, vehicle_plate FROM drivers WHERE driver_id = $(sql_literal "$DRIVER_ID");")
  ok "Driver profile in driver_db: ${row//|/ · }"
}

# Scoped reset of the demo subjects only, mirroring scripts/demo/reset-demo.ps1:
# active (non-terminal) demo trips and their workflow, chat and payment rows are
# deleted in trip_db and matching_db, demo ratings/message receipts are cleared,
# pending demo scheduled rides are cancelled, and the demo Driver goes OFFLINE
# but keeps its device session. Completed trips stay.
reset_demo() {
  local trip_db matching_db driver_db rider driver ids
  trip_db=$(env_get POSTGRES_DB_TRIP trip_db)
  matching_db=$(env_get POSTGRES_DB_MATCHING matching_db)
  driver_db=$(env_get POSTGRES_DB_DRIVER driver_db)
  rider=$(sql_literal "$RIDER_ID")
  driver=$(sql_literal "$DRIVER_ID")

  # One list of active demo trips drives both databases, so a trip booked while
  # the reset runs is left whole instead of losing only its matching rows.
  ids=$(psql_db "$trip_db" <<<"SELECT string_agg(quote_literal(trip_id::text) || '::uuid', ',') FROM trips WHERE (rider_id = $rider OR assigned_driver_id = $driver) AND state NOT IN ('COMPLETED','CANCELLED','MATCH_FAILED');")
  local selected=${ids:-NULL}

  local ratings=''
  if [[ $(psql_db "$trip_db" <<<"SELECT to_regclass('public.trip_ratings') IS NOT NULL;") == t ]]; then
    ratings="DELETE FROM trip_ratings WHERE \"RiderId\" = $rider OR \"DriverId\" = $driver OR \"TripId\" IN (SELECT trip_id FROM demo_reset_all_trips);"
  fi
  # trip_db first: if it fails nothing has been deleted anywhere. Every table
  # with a RESTRICT foreign key to trips is cleared before the trips themselves.
  psql_db "$trip_db" >/dev/null <<SQL
BEGIN;
SET LOCAL lock_timeout = '5s';
CREATE TEMP TABLE demo_reset_all_trips ON COMMIT DROP AS
  SELECT trip_id FROM trips WHERE rider_id = $rider OR assigned_driver_id = $driver;
CREATE TEMP TABLE demo_reset_trips ON COMMIT DROP AS
  SELECT trip_id FROM trips WHERE trip_id IN ($selected);
$ratings
DELETE FROM trip_message_receipts WHERE "TripId" IN (SELECT trip_id FROM demo_reset_all_trips);
DELETE FROM trip_chat_reads WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_chat_messages WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM sandbox_payment_sessions WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM cash_collections WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_pickup_challenges WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_cleanup_intents WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_driver_operations WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_sagas WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_replacement_admissions WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trip_outbox WHERE "AggregateId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM ride_create_keys WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM trips WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
-- A pending scheduled ride would otherwise be dispatched in the middle of the demo.
UPDATE scheduled_rides SET status = 'CANCELLED', updated_at = now()
 WHERE rider_id = $rider AND status = 'PENDING';
COMMIT;
SQL

  if [[ -n $ids ]]; then
    psql_db "$matching_db" >/dev/null <<SQL
BEGIN;
SET LOCAL lock_timeout = '5s';
DELETE FROM matching_cancellations WHERE trip_id IN ($ids);
DELETE FROM matching_outbox WHERE "TripId" IN ($ids);
DELETE FROM matching_receipts WHERE "TripId" IN ($ids);
DELETE FROM matching_stages WHERE "TripId" IN ($ids);
DELETE FROM matching_attempts WHERE trip_id IN ($ids);
DELETE FROM matching_inputs WHERE "TripId" IN ($ids);
DELETE FROM matching_rounds WHERE trip_id IN ($ids);
COMMIT;
SQL
  fi

  psql_db "$driver_db" >/dev/null <<SQL
BEGIN;
SET LOCAL lock_timeout = '5s';
DELETE FROM driver_outbox WHERE "DriverId" = $driver;
DELETE FROM driver_runtime_operations WHERE "DriverId" = $driver;
DELETE FROM driver_reservation_decisions WHERE driver_id = $driver;
DELETE FROM driver_reservation_history WHERE driver_id = $driver;
-- Change only what going offline changes. The device session (session_epoch,
-- lifecycle_* fence, sequence numbers) stays: the Driver app keeps its session
-- grant across restarts, and Driver accepts go-online only for that same
-- session and epoch, so clearing them would leave the app unable to go online.
UPDATE drivers
   SET status = 'OFFLINE', reservation_id = NULL, reserved_trip_id = NULL,
       version = version + 1, updated_at = now()
 WHERE driver_id = $driver;
COMMIT;
SQL
  ok "Cleared unfinished demo trips; the demo driver is OFFLINE"
  restart_apps
}

# An app left open during a reset still shows the removed trip, and bringing it
# to the front keeps that screen. Restarting it makes it read the server state.
restart_apps() {
  have_toolchain || return 0
  use_toolchain
  local entry name port lat lon label serial restarted=0
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    emulator_is "$port" "$name" || continue
    serial=$(emulator_serial "$port")
    [[ -n $(adb -s "$serial" shell pm path "$APP_ID" 2>/dev/null) ]] || continue
    adb -s "$serial" shell am force-stop "$APP_ID" >/dev/null 2>&1 || true
    adb -s "$serial" shell am start -n "$APP_ID/$APP_ACTIVITY" >/dev/null 2>&1 || true
    restarted=1
  done
  if ((restarted == 1)); then
    ok "Reopened the app on the emulators; on TOI_Driver tap \"Bắt đầu nhận chuyến\" (Start receiving trips)"
  fi
}

apk_fingerprint() {
  (
    cd "$REPO"
    git rev-parse HEAD
    git status --porcelain -- android
    git diff HEAD -- android
    # Untracked files count by content, not only by name.
    git ls-files --others --exclude-standard -z -- android | xargs -0 -r sha256sum
    echo "$GATEWAY"
  ) | sha256sum | cut -c1-16
}

ensure_keystore() {
  local ks=$STATE/qa-demo-keystore.p12 pass=$STATE/qa-demo-keystore.pass
  [[ -f $ks && -f $pass ]] && return
  (umask 077 && python3 -c 'import secrets; print(secrets.token_urlsafe(24))' >"$pass")
  keytool -genkeypair -keystore "$ks" -storetype PKCS12 -alias toi-demo -keyalg RSA -keysize 2048 \
    -validity 3650 -dname "CN=TOI Demo, O=TOI, C=VN" \
    -storepass:file "$pass" -keypass:file "$pass" >/dev/null 2>&1 ||
    die "Could not create the keystore for the demo APK."
  chmod 600 "$ks"
}

gradle_build() {
  cd "$REPO/android"
  # Signing values travel as ORG_GRADLE_PROJECT_* variables, not arguments.
  ORG_GRADLE_PROJECT_qaStoreFile=$STATE/qa-demo-keystore.p12 \
    ORG_GRADLE_PROJECT_qaStorePassword=$(<"$STATE/qa-demo-keystore.pass") \
    ORG_GRADLE_PROJECT_qaKeyAlias=toi-demo \
    ORG_GRADLE_PROJECT_qaKeyPassword=$(<"$STATE/qa-demo-keystore.pass") \
    ./gradlew :app:assembleQaRelease --no-daemon --console=plain \
    "-PqaGatewayBaseUrl=$GATEWAY/" "-PqaIdentityBaseUrl=$GATEWAY/" -PqaAllowLoopbackCleartext=true \
    -Porg.gradle.java.installations.auto-download=false \
    "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8"
}

build_apk() {
  step "Build the qaRelease APK (R8, $GATEWAY through adb reverse)"
  local fp out=$REPO/android/app/build/outputs/apk/qaRelease/app-qaRelease.apk
  fp=$(apk_fingerprint)
  if ((REBUILD_APK == 0)) && [[ -f $APK && $(cat "$STATE/apk.fingerprint" 2>/dev/null) == "$fp" ]]; then
    ok "android/ has not changed, reusing the APK: $APK"
    return
  fi
  ensure_keystore
  run "Gradle :app:assembleQaRelease (the first run downloads dependencies, a few minutes)" apk-build gradle_build
  [[ -f $out ]] || die "$out is missing after the build."
  cp "$out" "$APK"
  echo "$fp" >"$STATE/apk.fingerprint"
  ok "Signed APK: $APK ($(du -h "$APK" | cut -f1), sha256 $(sha256sum "$APK" | cut -c1-12)…)"
}

# Gboard follows the system language, so a Vietnamese system gives it the
# Vietnamese keyboard, which turns the laptop's keys into Telex (aa → â,
# s → sắc). The emulator forwards only ASCII keys, so text composed on the
# laptop (fcitx5/Lotus) never reaches the device; composing on the device
# does. The language is a persistent property on the AVD's data disk, so this
# runs once per AVD; it restarts the Android framework.
set_vietnamese() { # PORT NAME
  local serial
  serial=$(emulator_serial "$1")
  adb -s "$serial" root
  adb -s "$serial" wait-for-device
  # boot_completed goes back to 1 once the restarted framework is up.
  adb -s "$serial" shell 'setprop persist.sys.locale vi-VN; setprop sys.boot_completed 0; stop; start'
  wait_boot "$1" "$2"
  adb -s "$serial" unroot
  adb -s "$serial" wait-for-device
  wait_boot "$1" "$2"
}

# Prints "LAT LON ACCURACY_M SOURCE" for the laptop's position from GeoClue's
# demo client. GeoClue (a system service) locates the laptop from the Wi-Fi
# access points around it, through the service its configuration names
# (BeaconDB on NixOS); without a Wi-Fi match it falls back to an IP estimate.
geoclue_fix() {
  local unit_exe client
  unit_exe=$(systemctl show -p ExecStart --value geoclue 2>/dev/null | grep -oE '/[^ ;]+/libexec/geoclue' | head -n 1) || true
  for client in ${unit_exe:+"${unit_exe%/geoclue}/geoclue-2.0/demos/where-am-i"} \
    /usr/libexec/geoclue-2.0/demos/where-am-i /usr/lib/geoclue-2.0/demos/where-am-i; do
    [[ -x $client ]] || continue
    python3 - "$client" <<'PY'
import subprocess
import sys

# Accuracy level 8 = exact: allows the Wi-Fi source. Stop at the first fix.
proc = subprocess.Popen([sys.argv[1], "-a", "8", "-t", "20"], stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL, text=True)
fix = {}
try:
    for line in proc.stdout:
        key, _, value = line.partition(":")
        key, value = key.strip(), value.strip()
        if key in ("Latitude", "Longitude", "Accuracy"):
            fix[key] = value.split()[0].rstrip("°")
        elif key == "Description" and "Accuracy" in fix:
            print(fix["Latitude"], fix["Longitude"], fix["Accuracy"], value.replace(" ", "_"))
            break
finally:
    proc.kill()
PY
    return
  done
  return 1
}

# Sets DEMO_LAT/DEMO_LON/DEMO_PLACE from SPEC (default TOI_DEMO_LOCATION, then
# auto): auto = the laptop's current position when GeoClue knows it to within
# 1 km inside Vietnam (the routing tiles' area), LAT,LON, or fixed. Anything
# else falls back to the Rider's default point, Hoàn Kiếm Lake.
locate() {
  local spec=${1:-${TOI_DEMO_LOCATION:-auto}} lat='' lon='' acc='' src=''
  IFS='|' read -r _ _ DEMO_LAT DEMO_LON _ <<<"${EMULATORS[0]}"
  DEMO_PLACE="Hoàn Kiếm Lake $DEMO_LAT,$DEMO_LON (default)"
  case $spec in
    fixed) ;;
    auto)
      read -r lat lon acc src < <(geoclue_fix 2>/dev/null) || true
      if [[ -z $acc ]]; then
        warn "GeoClue returned no current location; using $DEMO_PLACE (set it by hand: toi-demo.sh gps LAT,LON)"
      elif awk -v a="$acc" -v la="$lat" -v lo="$lon" \
        'BEGIN { exit !(a <= 1000 && la >= 8 && la <= 23.5 && lo >= 102 && lo <= 110) }'; then
        DEMO_LAT=$lat DEMO_LON=$lon
        DEMO_PLACE="current laptop location $lat,$lon (${src//_/ }, ±${acc%.*} m)"
      else
        warn "The current location $lat,$lon is too coarse (±${acc%.*} m, ${src//_/ }) or outside the Vietnam map; using $DEMO_PLACE"
      fi
      ;;
    *,*)
      lat=${spec%%,*} lon=${spec##*,}
      [[ $lat =~ ^-?[0-9]+(\.[0-9]+)?$ && $lon =~ ^-?[0-9]+(\.[0-9]+)?$ ]] ||
        die "Invalid coordinates: $spec (expected form: 21.0287,105.8524)"
      DEMO_LAT=$lat DEMO_LON=$lon DEMO_PLACE="$lat,$lon (set by hand)"
      ;;
    *) die "Invalid location: $spec (auto | fixed | LAT,LON)" ;;
  esac
  ok "GPS: $DEMO_PLACE"
}

device_point() { # DEFAULT_LAT DEFAULT_LON: the demo point plus this device's default offset
  local rider_lat rider_lon
  IFS='|' read -r _ _ rider_lat rider_lon _ <<<"${EMULATORS[0]}"
  awk -v b="$DEMO_LAT" -v c="$DEMO_LON" -v la="$1" -v lo="$2" -v rl="$rider_lat" -v ro="$rider_lon" \
    'BEGIN { printf "%.6f %.6f\n", b + la - rl, c + lo - ro }'
}

cmd_gps() {
  have_toolchain || die "The Android SDK is missing; run 'toi-demo.sh start' first."
  use_toolchain
  locate "${1:-}"
  local entry name port lat lon label
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    emulator_is "$port" "$name" || continue
    read -r lat lon < <(device_point "$lat" "$lon")
    adb -s "$(emulator_serial "$port")" emu geo fix "$lon" "$lat" >/dev/null
    ok "$name ($label): GPS $lat,$lon"
  done
}

prepare_devices() {
  step "Install the app on both emulators"
  local entry name port lat lon label serial sha
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    run "Wait for $name ($label) to boot" "boot-$name" wait_boot "$port" "$name"
  done
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    if [[ $(adb -s "$(emulator_serial "$port")" shell getprop persist.sys.locale | tr -d '\r') != vi-VN ]]; then
      run "Switch $name to Vietnamese with the Telex keyboard (once, ~30 seconds)" "lang-$name" set_vietnamese "$port" "$name"
    fi
  done
  locate
  sha=$(sha256sum "$APK" | cut -c1-64)
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    serial=$(emulator_serial "$port")
    read -r lat lon < <(device_point "$lat" "$lon")
    adb -s "$serial" emu geo fix "$lon" "$lat" >/dev/null
    adb -s "$serial" reverse "tcp:$GATEWAY_PORT" "tcp:$GATEWAY_PORT" >/dev/null
    if [[ -f $STATE/clear-app-$name ]]; then
      # Set by 'stop --wipe': drop the app data that belonged to the old database.
      adb -s "$serial" uninstall "$APP_ID" >/dev/null 2>&1 || true
      rm -f "$STATE/clear-app-$name"
      info "Deleted the old app data on $name (the backend was wiped)"
    fi
    # Keep the screen on during the presentation; the power button still works.
    adb -s "$serial" shell svc power stayon true >/dev/null 2>&1 || true
    # The emulator's touch device also declares stylus support, so Gboard opens
    # its "Try out your stylus" tutorial on text fields instead of the keyboard.
    adb -s "$serial" shell settings put secure stylus_handwriting_enabled 0 >/dev/null 2>&1 || true
    # The online sandbox checkout opens in Chrome: skip its first-run sign-in and
    # notification prompts (the command-line file is honoured on userdebug images).
    adb -s "$serial" shell "echo '_ --disable-fre --no-default-browser-check --no-first-run' >/data/local/tmp/chrome-command-line" >/dev/null 2>&1 || true
    adb -s "$serial" shell pm grant com.android.chrome android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
    if [[ $(cat "$STATE/installed-$name.sha256" 2>/dev/null) != "$sha" ]] ||
      [[ -z $(adb -s "$serial" shell pm path "$APP_ID" 2>/dev/null) ]]; then
      if ! adb -s "$serial" install -r -g "$APK" >"$LOGS/install-$name.log" 2>&1; then
        # A different signing key (e.g. a new demo keystore) or a build with a
        # higher version code cannot be updated in place: install it clean.
        grep -qE 'INSTALL_FAILED_(UPDATE_INCOMPATIBLE|VERSION_DOWNGRADE)' "$LOGS/install-$name.log" ||
          die "Installing the APK on $name failed: $(tail -n 2 "$LOGS/install-$name.log")"
        adb -s "$serial" uninstall "$APP_ID" >/dev/null 2>&1 || true
        adb -s "$serial" install -g "$APK" >"$LOGS/install-$name.log" 2>&1 ||
          die "Installing the APK on $name failed: $(tail -n 2 "$LOGS/install-$name.log")"
      fi
      echo "$sha" >"$STATE/installed-$name.sha256"
      ok "Installed TỚI on $name ($label) with location + notification permissions granted"
    else
      ok "TỚI on $name ($label) is already the latest build"
    fi
    if [[ $name == TOI_Driver ]]; then
      # Background offers and the location foreground service must not be
      # deferred by battery optimisation.
      adb -s "$serial" shell dumpsys deviceidle whitelist "+$APP_ID" >/dev/null 2>&1 || true
    fi
    adb -s "$serial" shell am start -n "$APP_ID/$APP_ACTIVITY" >/dev/null 2>&1 || true
    ok "$name: GPS $lat,$lon · adb reverse tcp:$GATEWAY_PORT · app opened"
  done
}

field() { # LABEL VALUE: pad the label to 12 characters
  printf '  %s%*s %s\n' "$1" $((12 - ${#1})) '' "$2"
}

summary() {
  printf '\n%s━━ DEMO READY %s%s\n' "$CB$CG" "$(rule 64)" "$C0"
  field "Gateway" "$GATEWAY (the emulators use http://127.0.0.1:$GATEWAY_PORT/ through adb reverse)"
  field "Rider" "$CB$RIDER_ID$C0 / $RIDER_PW   (emulator TOI_Rider)"
  field "Driver" "$CB$DRIVER_ID$C0 / $DRIVER_PW   (emulator TOI_Driver)"
  field "GPS" "$DEMO_PLACE"
  field "Start" "on TOI_Driver tap \"Bắt đầu nhận chuyến\" (Start receiving trips) if it is offline, before the Rider books"
  field "Promo codes" "TOI20, XEMAY15"
  field "Demo script" "docs/demo-runbook.md (section 5)"
  field "Commands" "toi-demo.sh status | logs | reset | stop"
}

# ---------------------------------------------------------------------------
# Flow monitor

monitor() {
  exec python3 "$SCRIPT_DIR/flow-monitor.py" --project "$PROJECT" --driver "$DRIVER_ID" \
    --trip-db "$(env_get POSTGRES_DB_TRIP trip_db)" --driver-db "$(env_get POSTGRES_DB_DRIVER driver_db)" \
    --matching-db "$(env_get POSTGRES_DB_MATCHING matching_db)" --payment-db "$(env_get POSTGRES_DB_PAYMENT payment_db)"
}

# ---------------------------------------------------------------------------
# Commands

# A second `start` (e.g. a double-click on the launcher) must not race the first
# one over .env, the APK build or the emulators. mkdir is atomic; a lock left by
# a run that no longer exists is taken over. An inherited flock descriptor would
# be held by the detached emulators, so a lock directory is used instead.
acquire_start_lock() {
  local lock=$STATE/start.lock owner
  if ! mkdir "$lock" 2>/dev/null; then
    owner=$(cat "$lock/pid" 2>/dev/null || true)
    if [[ -n $owner ]] && kill -0 "$owner" 2>/dev/null; then
      die "Another 'toi-demo.sh start' is running (PID $owner); wait for it to finish and try again."
    fi
    rm -rf "$lock"
    mkdir "$lock"
  fi
  echo $$ >"$lock/pid"
  START_LOCK=$lock
  trap release_start_lock EXIT
}

release_start_lock() {
  [[ -n $START_LOCK ]] && rm -rf "$START_LOCK"
  START_LOCK=
}

# niri lays new windows out as columns of a strip wider than the screen, so the
# two emulators would open off-screen. Put Rider, this terminal (the flow log)
# and Driver side by side on one screen (scripts/demo/arrange-windows.py).
on_niri() { [[ -n ${NIRI_SOCKET:-} ]] && command -v niri >/dev/null && niri msg version >/dev/null 2>&1; }

arrange_windows() {
  if ! on_niri; then
    info "Not running under niri: leaving the emulator windows where they are"
    return 0
  fi
  local out
  if out=$(python3 "$SCRIPT_DIR/arrange-windows.py" arrange --state "$STATE/window-layout.json" \
    --xdotool "$TOOLCHAIN/xdotool/bin/xdotool" 2>&1); then
    ok "Arranged the windows on one screen: $out"
  else
    warn "Could not arrange the windows: $out (try again: toi-demo.sh layout)"
  fi
}

restore_window_width() {
  if [[ ! -f $STATE/window-layout.json ]] || ! on_niri; then return 0; fi
  local out
  if out=$(python3 "$SCRIPT_DIR/arrange-windows.py" restore --state "$STATE/window-layout.json" 2>&1); then
    [[ -z $out ]] || ok "Restored the window width: $out"
  else
    warn "Could not restore the window width: $out"
  fi
}

cmd_start() {
  local started=$SECONDS
  acquire_start_lock
  # The window title lets the layout step find this terminal among others.
  [[ -t 1 ]] && printf '\033]2;TỚI Demo\007'
  printf '%sTỚI · one-click demo on %s%s\n' "$CB" "$(hostname)" "$C0"
  preflight
  toolchain
  start_emulators
  prepare_env
  backend
  seed
  build_apk
  prepare_devices
  arrange_windows
  summary
  ok "Total setup time: $(((SECONDS - started) / 60)) min $(((SECONDS - started) % 60)) s"
  release_start_lock
  if ((MONITOR == 1)); then
    printf '\n%sFollowing the live business flow (Ctrl+C to leave, the demo keeps running)…%s\n' "$CD" "$C0"
    monitor
  fi
}

cmd_status() {
  local bad=0 entry name port lat lon label serial code
  printf '%sPre-demo check%s\n' "$CB" "$C0"
  "${COMPOSE[@]}" ps --format '{{.Service}}|{{.State}}|{{.Health}}' 2>/dev/null |
    while IFS='|' read -r svc state health; do
      if [[ $state == running && ($health == healthy || -z $health) ]]; then
        ok "container $svc: $state${health:+ ($health)}"
      else
        warn "container $svc: $state${health:+ ($health)}"
      fi
    done || { warn "Cannot read the container status (is Docker running?)" && bad=1; }
  code=$(http_code "$GATEWAY/health/ready")
  if [[ $code == 200 ]]; then ok "Gateway /health/ready 200"; else warn "Gateway /health/ready: ${code:-no response}" && bad=1; fi
  if [[ $(http_code http://127.0.0.1:8002/status) == 200 ]]; then ok "Valhalla :8002 OK"; else warn "Valhalla is not running" && bad=1; fi
  if login_ok "$RIDER_ID" "$RIDER_PW"; then ok "Rider sign-in OK"; else warn "Rider sign-in failed (HTTP $API_STATUS)" && bad=1; fi
  if login_ok "$DRIVER_ID" "$DRIVER_PW"; then ok "Driver sign-in OK"; else warn "Driver sign-in failed (HTTP $API_STATUS)" && bad=1; fi
  # Services keep the token they started with; report only the hours left.
  local token_hours
  token_hours=$(for var in INTEGRATION_TRIP_SERVICE_TOKEN INTEGRATION_DRIVER_SERVICE_TOKEN INTEGRATION_MATCHING_SERVICE_TOKEN; do
    printf '%s\n' "$(env_get "$var")"
  done | python3 -c '
import base64, json, sys, time
left = []
for token in sys.stdin.read().split():
    try:
        payload = token.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        left.append((claims["exp"] - time.time()) / 3600)
    except Exception:
        left.append(-1)
print(int(min(left)) if len(left) == 3 else -1)')
  if ((token_hours >= 12)); then
    ok "Service tokens valid for ${token_hours} more hours"
  else
    warn "Service tokens are about to expire or missing (${token_hours} hours); run toi-demo.sh start again to mint new ones" && bad=1
  fi
  if [[ -n $(pg_container) ]]; then
    local active driver_row
    active=$(psql_db "$(env_get POSTGRES_DB_TRIP trip_db)" <<<"SELECT count(*) FROM trips WHERE (rider_id = $(sql_literal "$RIDER_ID") OR assigned_driver_id = $(sql_literal "$DRIVER_ID")) AND state NOT IN ('COMPLETED','CANCELLED','MATCH_FAILED');")
    driver_row=$(psql_db "$(env_get POSTGRES_DB_DRIVER driver_db)" <<<"SELECT status || ' · ' || coalesce(vehicle_plate, '-') FROM drivers WHERE driver_id = $(sql_literal "$DRIVER_ID");")
    if [[ $active == 0 ]]; then ok "No unfinished demo trips"; else warn "Unfinished demo trips: $active (run: toi-demo.sh reset)"; fi
    if [[ -n $driver_row ]]; then ok "Demo driver in driver_db: $driver_row"; else warn "The demo driver row is missing in driver_db" && bad=1; fi
    # Matching skips a driver whose last location is older than 60 s.
    local location_age
    location_age=$(psql_db "$(env_get POSTGRES_DB_DRIVER driver_db)" <<<"SELECT CASE WHEN status <> 'AVAILABLE' THEN 'offline' WHEN location_captured_at IS NULL THEN 'none' ELSE extract(epoch FROM now() - location_captured_at)::int::text END FROM drivers WHERE driver_id = $(sql_literal "$DRIVER_ID");")
    case $location_age in
      '' | offline) info "The demo driver is not online (tap \"Bắt đầu nhận chuyến\" (Start receiving trips) on TOI_Driver)" ;;
      none) warn "The demo driver is online but has sent no location; Matching will not offer trips" ;;
      *) if ((location_age <= 60)); then ok "Driver location is ${location_age}s old (Matching needs less than 60s)"; else warn "Driver location is ${location_age}s old; open the driver app to send it again"; fi ;;
    esac
  fi
  if have_toolchain; then
    use_toolchain
    for entry in "${EMULATORS[@]}"; do
      IFS='|' read -r name port lat lon label <<<"$entry"
      serial=$(emulator_serial "$port")
      if ! emulator_is "$port" "$name"; then
        warn "$name ($label) is not running" && bad=1
        continue
      fi
      if adb -s "$serial" reverse --list 2>/dev/null | grep -q "tcp:$GATEWAY_PORT"; then
        ok "$name: adb reverse tcp:$GATEWAY_PORT"
      else
        warn "$name: adb reverse is lost (run: adb -s $serial reverse tcp:$GATEWAY_PORT tcp:$GATEWAY_PORT)" && bad=1
      fi
      if [[ -n $(adb -s "$serial" shell pm path "$APP_ID" 2>/dev/null) ]]; then ok "$name: $APP_ID installed"; else warn "$name: the app is not installed" && bad=1; fi
    done
  else
    warn "The Android SDK is missing (run: toi-demo.sh start)" && bad=1
  fi
  ((bad == 0)) && ok "Everything is ready" || warn "Some items above need attention"
  return "$bad"
}

cmd_stop() {
  local wipe=0 entry name port lat lon label running=()
  [[ ${1:-} == --wipe ]] && wipe=1
  for entry in "${EMULATORS[@]}"; do
    IFS='|' read -r name port lat lon label <<<"$entry"
    pgrep -f -- "-avd $name( |$)" >/dev/null && running+=("$name")
  done
  if have_toolchain; then
    use_toolchain
    for entry in "${EMULATORS[@]}"; do
      IFS='|' read -r name port lat lon label <<<"$entry"
      if emulator_is "$port" "$name"; then
        adb -s "$(emulator_serial "$port")" emu kill >/dev/null 2>&1 || true
      fi
    done
  fi
  # An emulator whose console no longer answers is stopped by its process,
  # matched by the demo AVD name only.
  local deadline
  for name in "${running[@]}"; do
    deadline=$((SECONDS + 15))
    while pgrep -f -- "-avd $name( |$)" >/dev/null && ((SECONDS < deadline)); do sleep 1; done
    if pgrep -f -- "-avd $name( |$)" >/dev/null; then
      pkill -TERM -f -- "-avd $name( |$)" || true
      sleep 3
    fi
    ok "Stopped $name"
  done
  if docker container inspect "$VALHALLA_CONTAINER" >/dev/null 2>&1; then
    docker network disconnect "$NETWORK" "$VALHALLA_CONTAINER" >/dev/null 2>&1 || true
    docker stop "$VALHALLA_CONTAINER" >/dev/null && ok "Stopped Valhalla"
  fi
  if ((wipe == 1)); then
    run "Delete the demo containers and data volumes (Valhalla tiles, SDK and emulators stay)" teardown \
      bash "$REPO/scripts/local-integration/teardown.sh" --volumes
    # The app keeps its sign-in and Driver session grant on each emulator. Those
    # now name sessions the new database never issued, and the Driver app does
    # not bootstrap a grant while it still holds one, so it cannot go online.
    # The next start reinstalls the app with empty data on both emulators.
    for entry in "${EMULATORS[@]}"; do
      IFS='|' read -r name port lat lon label <<<"$entry"
      touch "$STATE/clear-app-$name"
    done
    info "The next 'start' reinstalls the app with empty data on both emulators"
  else
    if "${COMPOSE[@]}" stop >/dev/null 2>&1; then
      ok "Stopped the backend (data is kept)"
    else
      warn "Could not stop the backend with docker compose (is Docker running?)"
    fi
  fi
  restore_window_width
}

cmd_studio() {
  have_toolchain || die "The Android SDK is missing; run 'toi-demo.sh start' first."
  use_toolchain
  # Studio reads the SDK path from local.properties (git-ignored).
  [[ -f $REPO/android/local.properties ]] || echo "sdk.dir=$ANDROID_HOME" >"$REPO/android/local.properties"
  info "Opening Android Studio (nixpkgs, first download ~1.5 GB). The SDK in /nix/store is read-only: do not install packages from the SDK Manager."
  (NIXPKGS_ALLOW_UNFREE=1 setsid nohup "${NIX[@]}" run --impure nixpkgs#android-studio -- "$REPO/android" \
    >"$LOGS/android-studio.log" 2>&1 </dev/null &)
  ok "Android Studio is opening (log: $LOGS/android-studio.log); the two TOI_* emulators are in the Device Manager"
}

cmd_install_launcher() {
  local term='' exec_line file=${XDG_DATA_HOME:-$HOME/.local/share}/applications/toi-demo.desktop
  local candidate
  for candidate in ${TERMINAL:-} ghostty kitty alacritty foot wezterm konsole gnome-terminal xterm; do
    command -v "$candidate" >/dev/null && term=$candidate && break
  done
  [[ -n $term ]] || die "No terminal found (ghostty, kitty, alacritty, foot, …)."
  # Desktop Exec values quote with double quotes only; keep the path plain.
  [[ $SCRIPT_DIR != *[[:space:]\"\'\\\$\`]* ]] ||
    die "The repository path contains spaces/special characters; move it to a plain path."
  local inner="$SCRIPT_DIR/toi-demo.sh start; exec bash"
  case $term in
    gnome-terminal) exec_line="gnome-terminal -- bash -lc \"$inner\"" ;;
    wezterm) exec_line="wezterm start -- bash -lc \"$inner\"" ;;
    *) exec_line="$term -e bash -lc \"$inner\"" ;;
  esac
  mkdir -p "$(dirname "$file")"
  cat >"$file" <<DESKTOP
[Desktop Entry]
Type=Application
Name=TỚI Demo
Comment=Start the whole TỚI demo: backend, two Android emulators and the live log
Exec=$exec_line
Icon=applications-development
Terminal=false
Categories=Development;
DESKTOP
  ok "Created $file (open it from the launcher: type \"TỚI Demo\"; terminal: $term)"
}

usage() { sed -n '2,/^# LOCAL DEMO ONLY/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; }

main() {
  mkdir -p "$LOGS"
  cd "$REPO"
  local cmd=start
  if [[ $# -gt 0 && $1 != -* ]]; then
    cmd=$1
    shift
  fi
  case $cmd in
    start)
      while [[ $# -gt 0 ]]; do
        case $1 in
          -v | --verbose) VERBOSE=1 ;;
          --rebuild-apk) REBUILD_APK=1 ;;
          --no-monitor) MONITOR=0 ;;
          *) die "Invalid option: $1 (see: toi-demo.sh help)" ;;
        esac
        shift
      done
      cmd_start
      ;;
    monitor) monitor ;;
    logs)
      (($# > 0)) || set -- "${BACKEND_SERVICES[@]}"
      exec "${COMPOSE[@]}" logs -f --tail 50 "$@"
      ;;
    status) cmd_status ;;
    reset) reset_demo ;;
    layout) arrange_windows ;;
    gps) cmd_gps "$@" ;;
    stop) cmd_stop "$@" ;;
    studio) cmd_studio ;;
    install-launcher) cmd_install_launcher ;;
    help | -h | --help) usage ;;
    *) die "Invalid command: $cmd (see: toi-demo.sh help)" ;;
  esac
}

# `exit` on the same line: edits to this file during a long run are never read.
main "$@"; exit
