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
if [[ -x "$VENV_DIR/bin/python" ]] && "$VENV_DIR/bin/python" -c "import sklearn" >/dev/null 2>&1; then
    PYTHON_BIN="$VENV_DIR/bin/python"
elif python3 -c "import sklearn" >/dev/null 2>&1; then
    PYTHON_BIN="python3"
else
    echo "Đang tạo môi trường ảo Python tại $VENV_DIR..."
    python3 -m venv --system-site-packages "$VENV_DIR"
    "$VENV_DIR/bin/pip" install -r ml-service/requirements.txt
    PYTHON_BIN="$VENV_DIR/bin/python"
fi

export ML_HOST="${ML_HOST:-127.0.0.1}"
export ML_PORT="${ML_PORT:-5001}"

echo "============================================================="
echo "Khởi chạy PulseDesk ML Service (TF-IDF + LogisticRegression)"
echo "  Python   : $PYTHON_BIN"
echo "  Endpoint : http://${ML_HOST}:${ML_PORT}"
echo "  Routes   : GET /health | POST /predict-spam | POST /classify-topic"
echo "============================================================="

exec "$PYTHON_BIN" -u ml-service/app.py
