#!/usr/bin/env bash
# Deterministic first-boot cluster join for the disposable 3-node profile.
# The official image entrypoint remains the owner of Erlang cookie setup,
# permissions and server start. Restarts with a retained volume and the same
# seed skip the destructive reset/join step and let RabbitMQ recover its
# existing cluster membership from disk.
set -euo pipefail

seed_host="${RABBITMQ_HA_SEED_HOST:?RABBITMQ_HA_SEED_HOST is required}"
seed="rabbit@${seed_host}"
marker="/var/lib/rabbitmq/.ha-cluster-joined"

if [ -f "${marker}" ] && [ "$(cat "${marker}")" = "${seed}" ]; then
  exec /usr/local/bin/docker-entrypoint.sh rabbitmq-server
fi

/usr/local/bin/docker-entrypoint.sh rabbitmq-server &
server_pid=$!
cleanup() {
  kill -TERM "${server_pid}" 2>/dev/null || true
  wait "${server_pid}" 2>/dev/null || true
}
trap cleanup TERM INT

for _ in $(seq 1 90); do
  if gosu rabbitmq rabbitmq-diagnostics -q ping >/dev/null 2>&1; then
    break
  fi
  if ! kill -0 "${server_pid}" 2>/dev/null; then
    wait "${server_pid}" || true
    echo "RabbitMQ server exited before cluster join." >&2
    exit 1
  fi
  sleep 2
done

gosu rabbitmq rabbitmqctl -q stop_app
gosu rabbitmq rabbitmqctl -q reset

attempt=0
until gosu rabbitmq rabbitmqctl -q join_cluster "${seed}"; do
  attempt=$((attempt + 1))
  if [ "${attempt}" -ge 120 ]; then
    echo "Could not join ${seed} after ${attempt} attempts." >&2
    exit 1
  fi
  gosu rabbitmq rabbitmqctl -q stop_app >/dev/null 2>&1 || true
  sleep 2
done

gosu rabbitmq rabbitmqctl -q start_app
printf '%s' "${seed}" > "${marker}"
chown rabbitmq:rabbitmq "${marker}" 2>/dev/null || true

wait "${server_pid}"
