#!/usr/bin/env bash
set -euo pipefail

# Khởi chạy PulseDesk JavaFX Client (không tự bật Backend Server cục bộ).
# Cách dùng:
#   ./run-client.sh                 -> Tự động dò tìm PulseDesk Server trong mạng LAN
#   ./run-client.sh 192.168.1.50    -> Kết nối trực tiếp tới IP / tên miền máy chủ chỉ định

cd "$(dirname "$0")"

is_java17() {
    [[ -n "${1:-}" && -x "$1/bin/java" ]] && "$1/bin/java" -version 2>&1 | grep -q 'version "17\.'
}
if ! is_java17 "${JAVA_HOME:-}"; then
    for candidate in \
        "$HOME/.jdks/temurin-17" \
        "$HOME/.jdks/jbr-17.0.14" \
        "/home/my/.jdks/jbr-17.0.14" \
        /usr/lib/jvm/java-17-* \
        "$HOME"/.jdks/*17*; do
        if is_java17 "$candidate"; then
            export JAVA_HOME="$candidate"
            break
        fi
    done
fi

export PULSEDESK_CLIENT_ONLY=true
export GTK_IM_MODULE="${GTK_IM_MODULE:-ibus}"
export QT_IM_MODULE="${QT_IM_MODULE:-ibus}"
export XMODIFIERS="${XMODIFIERS:-@im=ibus}"
export LC_ALL="${LC_ALL:-en_US.UTF-8}"

if [[ $# -ge 1 && -n "$1" ]]; then
    export PULSEDESK_SERVER_HOST="$1"
    echo "Khởi chạy PulseDesk JavaFX Client -> kết nối máy chủ: $PULSEDESK_SERVER_HOST"
else
    echo "Khởi chạy PulseDesk JavaFX Client -> tự động tìm PulseDesk Server trong mạng LAN..."
fi

exec ./gradlew run --console=plain
