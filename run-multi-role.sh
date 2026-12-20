#!/usr/bin/env bash
set -euo pipefail

# Script khởi chạy nhiều cửa sổ PulseDesk Client cùng lúc trên 1 máy để test đa vai trò (Customer / Staff / Admin).
# Tự động bật Backend Server độc lập (8080/8888/SQLite) nếu chưa chạy, sau đó mở các cửa sổ Client riêng biệt.
# Cách dùng:
#   ./run-multi-role.sh                 -> Tự bật Server (nếu chưa có) + mở 3 cửa sổ: Admin + Staff + Customer
#   ./run-multi-role.sh customer        -> Mở riêng cửa sổ hồ sơ Customer (pulsedesk_client_customer.properties)
#   ./run-multi-role.sh staff           -> Mở riêng cửa sổ hồ sơ Staff (pulsedesk_client_staff.properties)
#   ./run-multi-role.sh admin           -> Mở riêng cửa sổ hồ sơ Admin (pulsedesk_client_admin.properties)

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

export GTK_IM_MODULE="${GTK_IM_MODULE:-ibus}"
export QT_IM_MODULE="${QT_IM_MODULE:-ibus}"
export XMODIFIERS="${XMODIFIERS:-@im=ibus}"
export LC_ALL="${LC_ALL:-en_US.UTF-8}"

SERVER_PID=""
cleanup() {
    if [[ -n "$SERVER_PID" ]]; then
        kill "$SERVER_PID" 2>/dev/null || true
        wait "$SERVER_PID" 2>/dev/null || true
    fi
}
trap cleanup EXIT INT TERM

launch_profile() {
    local profile="$1"
    echo "Đang mở cửa sổ PulseDesk Client [hồ sơ: $profile] (cấu hình: pulsedesk_client_${profile}.properties)..."
    PULSEDESK_PROFILE="$profile" ./gradlew run --console=plain >/tmp/pulsedesk_"$profile".log 2>&1 &
}

if [[ $# -eq 1 ]]; then
    PULSEDESK_PROFILE="$1" ./gradlew run --console=plain
else
    ./gradlew compileJava :server:jar --console=plain

    if ! curl -sf http://127.0.0.1:8080/api/health/server >/dev/null 2>&1; then
        echo "Đang khởi chạy Backend Server độc lập (8080/8888/SQLite)..."
        ./gradlew :server:bootRun --console=plain >/tmp/pulsedesk_server.log 2>&1 &
        SERVER_PID=$!
        for i in $(seq 1 40); do
            if curl -sf http://127.0.0.1:8080/api/health/server >/dev/null 2>&1; then
                echo "Backend Server đã sẵn sàng!"
                break
            fi
            sleep 0.5
        done
    else
        echo "Phát hiện Backend Server đã chạy sẵn trên cổng 8080."
    fi

    launch_profile "admin"
    sleep 1
    launch_profile "staff"
    sleep 1
    launch_profile "customer"
    echo "Đã khởi chạy 3 cửa sổ Client (admin, staff, customer). Log tại /tmp/pulsedesk_*.log"
    echo "Nhấn Ctrl+C để dừng tất cả."
    wait
fi
