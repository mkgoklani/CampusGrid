#!/bin/bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

echo "==================================================="
echo "  Compiling CampusGrid (Common, Agent, Master)"
echo "==================================================="

mkdir -p bin

echo "[1/4] Compiling Common Library DTOs and Core Tasks..."
javac -d bin -cp "bin:master-node/lib/*" common-lib/src/com/campusgrid/core/*.java

echo "[2/4] Compiling Agent Node..."
javac -d bin -cp "bin:master-node/lib/*:common-lib/src:agent-node/src" agent-node/src/com/campusgrid/agent/*.java agent-node/src/com/campusgrid/agent/network/*.java agent-node/src/com/campusgrid/agent/blender/*.java agent-node/src/com/campusgrid/agent/os/*.java agent-node/src/com/campusgrid/agent/util/*.java

echo "[3/4] Compiling Master Node and Web Services..."
javac -d bin -cp "bin:common-lib/src" master-node/*.java

echo "[3.5/4] Syncing compiled classes to out/..."
mkdir -p out
rsync -a bin/ out/

echo "[4/4] Packaging Standalone Runnable agent.jar & agent.bat..."
java -cp "bin:master-node/lib/*:common-lib/src" AgentVersionManager


echo "==================================================="
echo "  ✔ BUILD SUCCESSFUL! All classes compiled to /bin"
echo "  ✔ Packaged bin/agent.jar ready for distribution"
echo "==================================================="
