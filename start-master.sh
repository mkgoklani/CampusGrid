#!/bin/bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

echo "==================================================="
echo "  Starting CampusGrid Master Node Center (macOS)"
echo "==================================================="

if [ ! -f "bin/MasterNodeApplication.class" ]; then
    echo "[BUILD] Classes missing in bin. Running build.sh first..."
    ./build.sh
fi

java -Xmx2048m -cp "bin:master-node/lib/*" MasterNodeApplication
