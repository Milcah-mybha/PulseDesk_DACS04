#!/usr/bin/env bash
set -euo pipefail

# Khởi chạy PulseDesk Backend Server độc lập (SQLite phía Server + TCP/UDP) để các máy khách kết nối qua LAN / IP.
# Cách dùng:
#   ./run-server.sh
# Tùy chọn chạy kèm microservice Python ML ở terminal riêng:
#   ./run-ml.sh

cd "$(dirname "$0")"

if [[ -z "${JAVA_HOME:-}" && -d "/home/my/.jdks/jbr-17.0.14" ]]; then
    export JAVA_HOME="/home/my/.jdks/jbr-17.0.14"
fi

if [[ ! -f ".env" ]]; then
    echo "Lưu ý: Chưa tìm thấy file .env ở thư mục gốc (sẽ dùng mặc định SQLite: pulsedesk_server.db)."
    echo "       Để cấu hình Gemini AI / đường dẫn SQLite / ML URL: cp .env.example .env"
fi

echo "============================================================="
echo "Khởi chạy PulseDesk Standalone Server (0.0.0.0 • SQLite WAL)"
if command -v hostname >/dev/null 2>&1; then
    echo "   LAN IP gợi ý : $(hostname -I 2>/dev/null | xargs || echo 'Xem ip a / ifconfig')"
fi
echo "   Mở tường lửa nếu máy khách không kết nối được:"
echo "     - 8080/tcp (HTTP REST API)"
echo "     - 8888/tcp (TCP Chat & Đồng bộ khóa ca trực)"
echo "     - 8889/udp (UDP Presence Heartbeat)"
echo "     - 8890/tcp (TCP Truyền tệp SHA-256 & Hóa đơn PDF)"
echo "     - 8891/udp (UDP Tự động tìm máy chủ trong LAN)"
echo "   Dịch vụ ML tùy chọn: chạy ./run-ml.sh (127.0.0.1:5001)"
echo "============================================================="

export SERVER_ADDRESS="${SERVER_ADDRESS:-0.0.0.0}"
export PULSEDESK_DISCOVERY_ENABLED="${PULSEDESK_DISCOVERY_ENABLED:-true}"

exec ./gradlew :server:bootRun --console=plain
