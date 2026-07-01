#!/bin/bash
# sync-platform Windows installer build script
# Usage: bash build-win.sh
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"

echo "=== 1. Build frontend ==="
cd "$ROOT/sync-frontend"
npx vite build

echo "=== 2. Prepare backend ==="
mkdir -p "$SCRIPT_DIR/build-resources/backend/BOOT-INF"
# Copy backend JAR contents (extracted classes + lib)
if [ -d "/tmp/jar-fix/BOOT-INF/classes" ]; then
  cp -r /tmp/jar-fix/BOOT-INF/classes "$SCRIPT_DIR/build-resources/backend/BOOT-INF/"
fi
if [ -d "/tmp/jar-fix/BOOT-INF/lib" ]; then
  cp -r /tmp/jar-fix/BOOT-INF/lib "$SCRIPT_DIR/build-resources/backend/BOOT-INF/"
fi

echo "=== 3. Copy minimal JRE ==="
rsync -a "$ROOT/jre-minimal/" "$SCRIPT_DIR/build-resources/jre-minimal/" --delete

echo "=== 4. Copy frontend dist ==="
rm -rf "$SCRIPT_DIR/build-resources/frontend"
cp -r "$ROOT/sync-frontend/dist" "$SCRIPT_DIR/build-resources/frontend"

echo "=== 5. Build Windows installer ==="
cd "$SCRIPT_DIR"
npx electron-builder --win --config package.json

echo "=== Done! Check release/ directory ==="
