#!/bin/sh
set -eu

LOG_DIR="${LOG_PATH:-/app/logs}"
mkdir -p "${LOG_DIR}/archive"
chown -R spring:spring "${LOG_DIR}" 2>/dev/null || chmod -R u+rwX,g+rwX "${LOG_DIR}" 2>/dev/null || true

exec gosu spring "$@"
