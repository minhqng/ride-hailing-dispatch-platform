#!/usr/bin/env bash
# Scoped teardown for the local integration/demo overlay.
#
# This script never runs a global prune and never targets the normal local
# project. It verifies the exact Compose project labels and resource names
# before stopping anything, preserves the normal project's containers/volumes,
# and destroys integration volumes only when --volumes is passed explicitly.
set -euo pipefail

cd "$(dirname "$0")/../.."

INTEGRATION_PROJECT_NAME="ride-hailing-mobile-integration"
NORMAL_PROJECT_NAME="ride-hailing-mobile"
REMOVE_VOLUMES=0
for argument in "$@"; do
  case "${argument}" in
    --volumes) REMOVE_VOLUMES=1 ;;
    *) printf 'Usage: %s [--volumes]\n' "$0" >&2; exit 2 ;;
  esac
done

if [ -n "${COMPOSE_ENV_FILE:-}" ] && [ -f "${COMPOSE_ENV_FILE}" ]; then
  set -a
  # shellcheck disable=SC1090
  . "${COMPOSE_ENV_FILE}"
  set +a
elif [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
say() { printf '%s\n' "$*"; }

if [ -n "${COMPOSE_PROJECT_NAME:-}" ] && [ "${COMPOSE_PROJECT_NAME}" != "${INTEGRATION_PROJECT_NAME}" ]; then
  fail "COMPOSE_PROJECT_NAME='${COMPOSE_PROJECT_NAME}' conflicts with the isolated integration project '${INTEGRATION_PROJECT_NAME}'. Refusing teardown."
fi
COMPOSE=(docker compose -p "${INTEGRATION_PROJECT_NAME}")
if [ -n "${COMPOSE_ENV_FILE:-}" ]; then COMPOSE+=(--env-file "${COMPOSE_ENV_FILE}"); fi
COMPOSE+=(-f compose.yaml -f compose.integration.yaml -f compose.demo.yaml)

configured_project="$("${COMPOSE[@]}" config --format json |
  python3 -c 'import json,sys; print(json.load(sys.stdin).get("name", ""))')"
[ "${configured_project}" = "${INTEGRATION_PROJECT_NAME}" ] ||
  fail "effective Compose project '${configured_project}' is not '${INTEGRATION_PROJECT_NAME}'"
[ "${configured_project}" != "${NORMAL_PROJECT_NAME}" ] ||
  fail "refusing to tear down the normal local project '${NORMAL_PROJECT_NAME}'"

normal_containers_before="$(docker ps -aq --filter "label=com.docker.compose.project=${NORMAL_PROJECT_NAME}" | sort)"
normal_volumes_before="$(docker volume ls -q --filter "label=com.docker.compose.project=${NORMAL_PROJECT_NAME}" | sort)"

integration_containers="$(docker ps -aq --filter "label=com.docker.compose.project=${INTEGRATION_PROJECT_NAME}")"
integration_volumes="$(docker volume ls -q --filter "label=com.docker.compose.project=${INTEGRATION_PROJECT_NAME}")"

expected_services="postgres redis rabbitmq trip payment driver gateway identity matching notification"
for container in ${integration_containers}; do
  service="$(docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}}' "${container}")"
  printf '%s\n' ${expected_services} | grep -qx "${service}" ||
    fail "container ${container} belongs to project ${INTEGRATION_PROJECT_NAME} but has unexpected service '${service}'; inspect it manually"
done
expected_volumes="${INTEGRATION_PROJECT_NAME}_pgdata ${INTEGRATION_PROJECT_NAME}_redisdata ${INTEGRATION_PROJECT_NAME}_rabbitdata"
for volume in ${integration_volumes}; do
  printf '%s\n' ${expected_volumes} | grep -qx "${volume}" ||
    fail "volume ${volume} carries project label ${INTEGRATION_PROJECT_NAME} but is not an expected project-scoped volume; inspect it manually"
done

say "PROJECT ${INTEGRATION_PROJECT_NAME}"
say "CONTAINERS ${integration_containers:-<none>}"
say "VOLUMES ${integration_volumes:-<none>}"
say "NORMAL_PROJECT ${NORMAL_PROJECT_NAME} containers=${normal_containers_before:-<none>} volumes=${normal_volumes_before:-<none>}"

if [ "${REMOVE_VOLUMES}" = "1" ]; then
  "${COMPOSE[@]}" down --remove-orphans --volumes
else
  "${COMPOSE[@]}" down --remove-orphans
fi

remaining_containers="$(docker ps -aq --filter "label=com.docker.compose.project=${INTEGRATION_PROJECT_NAME}")"
[ -z "${remaining_containers}" ] ||
  fail "containers still carry project label ${INTEGRATION_PROJECT_NAME}: ${remaining_containers}"

if [ "${REMOVE_VOLUMES}" = "1" ]; then
  remaining_volumes="$(docker volume ls -q --filter "label=com.docker.compose.project=${INTEGRATION_PROJECT_NAME}")"
  [ -z "${remaining_volumes}" ] ||
    fail "volumes still carry project label ${INTEGRATION_PROJECT_NAME}: ${remaining_volumes}"
fi

normal_containers_after="$(docker ps -aq --filter "label=com.docker.compose.project=${NORMAL_PROJECT_NAME}" | sort)"
normal_volumes_after="$(docker volume ls -q --filter "label=com.docker.compose.project=${NORMAL_PROJECT_NAME}" | sort)"
[ "${normal_containers_before}" = "${normal_containers_after}" ] ||
  fail "normal project containers changed during integration teardown: before='${normal_containers_before}' after='${normal_containers_after}'"
[ "${normal_volumes_before}" = "${normal_volumes_after}" ] ||
  fail "normal project volumes changed during integration teardown: before='${normal_volumes_before}' after='${normal_volumes_after}'"

say "TEARDOWN_SCOPED ${INTEGRATION_PROJECT_NAME} (volumes=${REMOVE_VOLUMES})"
say "NORMAL_PROJECT_PRESERVED ${NORMAL_PROJECT_NAME}"
