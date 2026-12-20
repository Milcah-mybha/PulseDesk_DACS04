#!/usr/bin/env bash
set -euo pipefail

# Script khởi chạy nhiều cửa sổ PulseDesk JavaFX cùng lúc trên 1 máy để test đa vai trò (Customer / Staff / Admin)
# Mỗi hồ sơ chỉ lưu file cấu hình cục bộ nhẹ (pulsedesk_client_<profile>.properties); CSDL SQLite chỉ nằm phía Server.
# Cách dùng:
#   ./run-multi-role.sh                 -> Mở đồng thời 3 cửa sổ: Admin + Staff + Customer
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

launch_profile() {
    local profile="$1"
    echo "Đang mở cửa sổ PulseDesk [hồ sơ: $profile] (cấu hình: pulsedesk_client_${profile}.properties)..."
    PULSEDESK_PROFILE="$profile" ./gradlew run --console=plain >/tmp/pulsedesk_"$profile".log 2>&1 &
}

if [[ $# -eq 1 ]]; then
    PULSEDESK_PROFILE="$1" ./gradlew run --console=plain
else
    # Biên dịch trước 1 lần để cả 3 cửa sổ khởi động nhanh và không tranh chấp build cache
    ./gradlew compileJava :server:jar --console=plain
    launch_profile "admin"
    echo "Chờ 4 giây để cửa sổ đầu tiên khởi chạy Backend Server (8080/8888/SQLite)..."
    sleep 4
    launch_profile "staff"
    sleep 1
    launch_profile "customer"
    echo "Đã khởi chạy 3 cửa sổ (admin, staff, customer). Log tại /tmp/pulsedesk_*.log"
    echo "Nhấn Ctrl+C để dừng hoặc đóng từng cửa sổ ứng dụng."
    wait
fi
