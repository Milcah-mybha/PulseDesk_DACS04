#!/usr/bin/env bash
set -euo pipefail

# Khởi chạy PulseDesk Backend Server độc lập để các máy khách khác kết nối qua mạng LAN / IP.
# Cách dùng:
#   ./run-server.sh

cd "$(dirname "$0")"

if [[ -z "${JAVA_HOME:-}" && -d "/home/my/.jdks/jbr-17.0.14" ]]; then
    export JAVA_HOME="/home/my/.jdks/jbr-17.0.14"
fi

if [[ ! -f ".env" ]]; then
    echo "⚠️  Chưa tìm thấy file .env ở thư mục gốc!"
    echo "   Hãy copy .env.example thành .env và điền MONGODB_URI / GEMINI_API_KEY trước khi chạy thực tế."
    echo "   Ví dụ: cp .env.example .env"
fi

echo "============================================================="
echo "🚀 Khởi chạy PulseDesk Standalone Server (0.0.0.0)"
if command -v hostname >/dev/null 2>&1; then
    echo "   LAN IP gợi ý : $(hostname -I 2>/dev/null | xargs || echo 'Xem ip a / ifconfig')"
fi
echo "   Mở tường lửa nếu máy khách không kết nối được:"
echo "     - 8080/tcp (HTTP REST API)"
echo "     - 8888/tcp (TCP Chat & Đồng bộ khóa ca trực)"
echo "     - 8889/udp (UDP Presence Heartbeat)"
echo "     - 8890/tcp (TCP Truyền tệp SHA-256 & Hóa đơn PDF)"
echo "     - 8891/udp (UDP Tự động tìm máy chủ trong LAN)"
echo "============================================================="

export SERVER_ADDRESS="${SERVER_ADDRESS:-0.0.0.0}"
export PULSEDESK_DISCOVERY_ENABLED="${PULSEDESK_DISCOVERY_ENABLED:-true}"

exec ./gradlew :server:bootRun --console=plain
