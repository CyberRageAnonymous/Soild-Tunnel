#!/usr/bin/env bash
#
# Builds Xray-core for the build host and lets it read the config shapes the
# app writes (scripts/xray-configs/*.json). `run -test` parses the file and
# constructs the server without dialling anywhere, so a field this Xray
# version refuses — or a schema change after an XRAY_REF bump — fails here
# instead of on a phone.
#
# Usage:  check-xray-config.sh          (run scripts/fetch-natives.sh first)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NATIVE_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)/.native"
XRAY_SRC="${NATIVE_DIR}/xray-core"
HOST_BIN="${NATIVE_DIR}/xray-host"
CONFIG_DIR="${SCRIPT_DIR}/xray-configs"

if [ ! -f "${XRAY_SRC}/go.mod" ]; then
  echo "ERROR: Xray-core sources missing at ${XRAY_SRC} — run scripts/fetch-natives.sh first." >&2
  exit 1
fi

echo "==> [xray] building the host binary for the config check"
( cd "${XRAY_SRC}" && CGO_ENABLED=0 \
    go build -trimpath -buildvcs=false -ldflags="-s -w" -o "${HOST_BIN}" ./main )

shopt -s nullglob
configs=("${CONFIG_DIR}"/*.json)
if [ "${#configs[@]}" -eq 0 ]; then
  echo "ERROR: no sample configs in ${CONFIG_DIR}" >&2
  exit 1
fi

status=0
for cfg in "${configs[@]}"; do
  if out="$("${HOST_BIN}" run -test -c "${cfg}" 2>&1)"; then
    echo "    ok   $(basename "${cfg}")"
  else
    echo "    FAIL $(basename "${cfg}")"
    printf '%s\n' "${out}" | sed 's/^/         /'
    status=1
  fi
done

if [ "${status}" -ne 0 ]; then
  echo "ERROR: this Xray-core build rejects a config the app generates." >&2
fi
exit "${status}"
