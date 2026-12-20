#!/usr/bin/env bash
set -euo pipefail

# Đóng gói bộ cài PulseDesk Client (độc lập, KHÔNG kèm Server/Spring/SQLite) cho Fedora / Linux bằng JDK 17 jpackage.
# Tự động nhúng IP LAN của máy chủ (ưu tiên --server <IP> -> RMI_HOSTNAME trong .env -> tự dò IPv4 LAN đang chạy)
# để các máy khác cài đặt xong sẽ tự động kết nối vào mạng LAN này.
#
# Cách dùng:
#   ./package-linux.sh                         -> Tạo file .rpm (hoặc app-image nếu thiếu rpm-build), tự gắn IP Server LAN
#   ./package-linux.sh --app-image             -> Luôn tạo thư mục app-image độc lập tại build/dist/PulseDesk
#   ./package-linux.sh --server 192.168.2.121  -> Chỉ định rõ IP máy chủ LAN nhúng vào bộ cài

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

MODE="auto"
SERVER_HOST="${PULSEDESK_SERVER_HOST:-}"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --app-image)
            MODE="app-image"
            shift
            ;;
        --server)
            SERVER_HOST="${2:-}"
            shift 2
            ;;
        --server=*)
            SERVER_HOST="${1#*=}"
            shift
            ;;
        *)
            echo "Tham số không hợp lệ: $1"
            exit 1
            ;;
    esac
done

if [[ -z "$SERVER_HOST" && -f ".env" ]]; then
    ENV_HOST="$(grep -E '^RMI_HOSTNAME=' .env | tail -n 1 | cut -d= -f2- | tr -d '[:space:]' || true)"
    if [[ -n "$ENV_HOST" && "$ENV_HOST" != \<* ]]; then
        SERVER_HOST="$ENV_HOST"
    fi
fi

if [[ -z "$SERVER_HOST" ]] && command -v hostname >/dev/null 2>&1; then
    for ip in $(hostname -I 2>/dev/null || true); do
        if [[ "$ip" =~ ^192\.168\.|^10\.|^172\.(1[6-9]|2[0-9]|3[0-1])\. ]]; then
            SERVER_HOST="$ip"
            break
        fi
    done
    if [[ -z "$SERVER_HOST" ]]; then
        SERVER_HOST="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"
    fi
fi

GRADLE_PROPS=()
if [[ -n "$SERVER_HOST" ]]; then
    echo "Địa chỉ máy chủ mặc định nhúng vào bộ cài: $SERVER_HOST"
    GRADLE_PROPS+=("-PpulsedeskServerHost=${SERVER_HOST}")
else
    echo "Không phát hiện IP LAN cố định -> bộ cài sẽ tự quét LAN qua UDP 8891."
fi

if [[ "$MODE" == "app-image" ]]; then
    echo "Đang đóng gói PulseDesk Client (độc lập, không kèm Server) -> build/dist/PulseDesk..."
    ./gradlew packageAppImage "${GRADLE_PROPS[@]}" --console=plain
    echo "Hoàn tất! Chạy thử bằng: build/dist/PulseDesk/bin/PulseDesk"
    exit 0
fi

if command -v rpmbuild >/dev/null 2>&1; then
    echo "Đang đóng gói bộ cài PulseDesk Client (.rpm, không kèm Server)..."
    ./gradlew packageRpm "${GRADLE_PROPS[@]}" --console=plain
    echo "Hoàn tất! Các file trong build/dist/:"
    ls -lh build/dist/*.rpm
    echo "Cài đặt trên máy khác cùng mạng LAN bằng: sudo dnf install -y ./build/dist/pulsedesk-*.rpm"
else
    echo "Lưu ý: Chưa cài 'rpmbuild' nên chưa xuất được file .rpm."
    echo "       Để xuất file .rpm trên Fedora, chạy: sudo dnf install -y rpm-build"
    echo "Đang đóng gói PulseDesk Client độc lập (app-image, không kèm Server) tại build/dist/PulseDesk..."
    ./gradlew packageAppImage "${GRADLE_PROPS[@]}" --console=plain
    echo "Hoàn tất! Chạy thử bằng: build/dist/PulseDesk/bin/PulseDesk"
fi
