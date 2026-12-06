#!/usr/bin/env bash
# Offline SDK build. See python3 build_apk.py --help for portable tool overrides.
set -euo pipefail
FOLDTONE_PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
exec python3 "$FOLDTONE_PROJECT_DIR/build_apk.py" "$@"
