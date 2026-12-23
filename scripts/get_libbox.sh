#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${SCRIPT_DIR}/../app/libs"
mkdir -p "${OUT_DIR}"

echo "Building libbox.aar from official SagerNet/sing-box with gomobile..."
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

git clone --depth 1 https://github.com/SagerNet/sing-box.git "${TMP_DIR}/sing-box"
cd "${TMP_DIR}/sing-box"
go install github.com/sagernet/gomobile/cmd/gomobile@latest
go install github.com/sagernet/gomobile/cmd/gobind@latest
gomobile init
go run ./cmd/internal/build_libbox -target android
cp -v libbox.aar "${OUT_DIR}/libbox.aar"
