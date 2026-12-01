#!/usr/bin/env bash
set -euo pipefail

# Script khởi chạy nhiều cửa sổ PulseDesk cùng lúc trên 1 máy để test đa vai trò (Customer / Staff / Admin)
# Cách dùng:
#   ./run-multi-role.sh                 -> Mở đồng thời 3 cửa sổ: Admin + Staff + Customer
#   ./run-multi-role.sh customer        -> Mở riêng cửa sổ hồ sơ Customer (dùng pulsedesk_customer.db)
#   ./run-multi-role.sh staff           -> Mở riêng cửa sổ hồ sơ Staff (dùng pulsedesk_staff.db)
#   ./run-multi-role.sh admin           -> Mở riêng cửa sổ hồ sơ Admin (dùng pulsedesk_admin.db)

cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/home/my/.jdks/jbr-17.0.14}"

launch_profile() {
    local profile="$1"
    echo "🚀 Đang mở cửa sổ PulseDesk [hồ sơ: $profile] (SQLite riêng: pulsedesk_${profile}.db)..."
    PULSEDESK_PROFILE="$profile" ./gradlew run --console=plain >/tmp/pulsedesk_"$profile".log 2>&1 &
}

if [[ $# -eq 1 ]]; then
    PULSEDESK_PROFILE="$1" ./gradlew run --console=plain
else
    # Biên dịch trước 1 lần để cả 3 cửa sổ khởi động nhanh và không tranh chấp build cache
    ./gradlew compileKotlin :server:jar --console=plain
    launch_profile "admin"
    echo "⏳ Chờ 4 giây để cửa sổ đầu tiên khởi chạy Backend Server (8080/8888)..."
    sleep 4
    launch_profile "staff"
    sleep 1
    launch_profile "customer"
    echo "✅ Đã khởi chạy 3 cửa sổ (admin, staff, customer). Log tại /tmp/pulsedesk_*.log"
    echo "   Nhấn Ctrl+C để dừng hoặc đóng từng cửa sổ ứng dụng."
    wait
fi
