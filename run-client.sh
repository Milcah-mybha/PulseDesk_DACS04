#!/usr/bin/env bash
set -euo pipefail

# Khởi chạy PulseDesk JavaFX Client (không tự bật Backend Server cục bộ).
# Cách dùng:
#   ./run-client.sh                 -> Tự động dò tìm PulseDesk Server trong mạng LAN
#   ./run-client.sh 192.168.1.50    -> Kết nối trực tiếp tới IP / tên miền máy chủ chỉ định

cd "$(dirname "$0")"

if [[ -z "${JAVA_HOME:-}" && -d "/home/my/.jdks/jbr-17.0.14" ]]; then
    export JAVA_HOME="/home/my/.jdks/jbr-17.0.14"
fi

export PULSEDESK_CLIENT_ONLY=true

if [[ $# -ge 1 && -n "$1" ]]; then
    export PULSEDESK_SERVER_HOST="$1"
    echo "Khởi chạy PulseDesk JavaFX Client -> kết nối máy chủ: $PULSEDESK_SERVER_HOST"
else
    echo "Khởi chạy PulseDesk JavaFX Client -> tự động tìm PulseDesk Server trong mạng LAN..."
fi

exec ./gradlew run --console=plain
