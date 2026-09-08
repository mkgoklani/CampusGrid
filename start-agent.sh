#!/bin/bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

MASTER_IP="$1"

if [ -z "$MASTER_IP" ] && [ -f "master_ip.txt" ]; then
    MASTER_IP="$(cat master_ip.txt | tr -d '[:space:]')"
fi

if [ -z "$MASTER_IP" ]; then
    echo "==================================================="
    echo "  CampusGrid Distributed Worker Node Setup (macOS)"
    echo "==================================================="
    echo "Enter Master Node IP (e.g. Tailscale IP 100.x.y.z)"
    echo "Or press ENTER to scan via LAN Auto-Discovery:"
    echo
    read -r -p "Master IP (optional): " USER_INPUT
    if [ -n "$USER_INPUT" ]; then
        MASTER_IP="$USER_INPUT"
        echo "$USER_INPUT" > master_ip.txt
        echo "[SAVED] Master IP saved to master_ip.txt"
    fi
else
    echo "$MASTER_IP" > master_ip.txt
fi

if [ ! -f "bin/com/campusgrid/agent/Agent.class" ]; then
    echo "[BUILD] Agent classes missing. Running build.sh first..."
    ./build.sh
fi

if [ -z "$MASTER_IP" ]; then
    echo "[NETWORK] Mode: Zero-Config LAN Auto-Discovery [UDP Broadcast]"
    java -Xmx1024m -cp "bin:bin/agent.jar" com.campusgrid.agent.Agent
else
    echo "[NETWORK] Mode: Direct Master Connection to: $MASTER_IP"
    java -Xmx1024m -cp "bin:bin/agent.jar" com.campusgrid.agent.Agent "$MASTER_IP"
fi
