#!/usr/bin/env bash
set -euo pipefail

# Khởi chạy microservice Python phân loại Spam & Chủ đề CSKH (TF-IDF + Logistic Regression).
# Mặc định lắng nghe tại http://127.0.0.1:5001 (Spring Boot gọi nội bộ, tự fallback về Java nếu tắt).
# Cách dùng:
#   ./run-ml.sh

cd "$(dirname "$0")"

if ! command -v python3 >/dev/null 2>&1; then
    echo "Lỗi: Không tìm thấy python3 trên hệ thống."
    exit 1
fi

VENV_DIR="ml-service/.venv"
if [[ ! -x "$VENV_DIR/bin/python" ]]; then
    echo "Đang tạo môi trường ảo Python tại $VENV_DIR..."
    python3 -m venv "$VENV_DIR"
    "$VENV_DIR/bin/pip" install -r ml-service/requirements.txt
fi

export ML_HOST="${ML_HOST:-127.0.0.1}"
export ML_PORT="${ML_PORT:-5001}"

echo "============================================================="
echo "Khởi chạy PulseDesk ML Service (TF-IDF + LogisticRegression)"
echo "  Endpoint : http://${ML_HOST}:${ML_PORT}"
echo "  Routes   : GET /health | POST /predict-spam | POST /classify-topic"
echo "============================================================="

exec "$VENV_DIR/bin/python" ml-service/app.py
