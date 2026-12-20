#!/usr/bin/env bash
set -euo pipefail

# Đóng gói bộ cài PulseDesk Client (độc lập, KHÔNG kèm Server/Spring/SQLite) cho Fedora / Linux bằng JDK 17 jpackage.
# Cách dùng:
#   ./package-linux.sh              -> Tạo file .rpm (nếu đã cài rpm-build), nếu chưa sẽ tạo app-image độc lập
#   ./package-linux.sh --app-image  -> Luôn tạo thư mục app-image độc lập tại build/dist/PulseDesk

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

if [[ "${1:-}" == "--app-image" ]]; then
    echo "Đang đóng gói PulseDesk Client (độc lập, không kèm Server) -> build/dist/PulseDesk..."
    ./gradlew packageAppImage --console=plain
    echo "Hoàn tất! Chạy thử bằng: build/dist/PulseDesk/bin/PulseDesk"
    exit 0
fi

if command -v rpmbuild >/dev/null 2>&1; then
    echo "Đang đóng gói bộ cài PulseDesk Client (.rpm, không kèm Server)..."
    ./gradlew packageRpm --console=plain
    echo "Hoàn tất! Các file trong build/dist/:"
    ls -lh build/dist/*.rpm
    echo "Cài đặt bằng lệnh: sudo dnf install -y ./build/dist/pulsedesk-*.rpm"
else
    echo "Lưu ý: Chưa cài 'rpmbuild' nên chưa xuất được file .rpm."
    echo "       Để xuất file .rpm trên Fedora, chạy: sudo dnf install -y rpm-build"
    echo "Đang đóng gói PulseDesk Client độc lập (app-image, không kèm Server) tại build/dist/PulseDesk..."
    ./gradlew packageAppImage --console=plain
    echo "Hoàn tất! Chạy thử bằng: build/dist/PulseDesk/bin/PulseDesk"
fi
