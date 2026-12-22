"""
Dịch vụ HTTP nội bộ Python (TF-IDF + Logistic Regression) cho PulseDesk.
Mặc định lắng nghe tại http://127.0.0.1:5001

Endpoints:
  GET  /health
  POST /predict-spam   {"text": "..."} -> {"isSpam": bool, "confidence": float, "reason": str}
  POST /predict-toxic  {"text": "..."} -> {"isToxic": bool, "confidence": float, "toxicProbability": float, "label": str, "disclaimer": str, "reason": str}
  POST /classify-topic {"text": "..."} -> {"topic": str, "confidence": float, "scores": {...}}
"""

import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from model import PulseMlModels


def create_server(host: str = "127.0.0.1", port: int = 5001, models: PulseMlModels | None = None):
    ml_models = models or PulseMlModels()

    class MlRequestHandler(BaseHTTPRequestHandler):
        def _send_json(self, status_code: int, payload: dict):
            raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status_code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> dict:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0:
                return {}
            body = self.rfile.read(length).decode("utf-8")
            return json.loads(body)

        def do_GET(self):
            if self.path.split("?", 1)[0] == "/health":
                self._send_json(200, {
                    "status": "UP",
                    "model": "TF-IDF + LogisticRegression",
                    "spamMetrics": ml_models.spam_metrics,
                    "toxicMetrics": ml_models.toxic_metrics,
                    "topicMetrics": ml_models.topic_metrics,
                })
            else:
                self._send_json(404, {"error": "Not found"})

        # Định tuyến 3 endpoint dự đoán học máy: /predict-spam, /predict-toxic và /classify-topic
        def do_POST(self):
            route = self.path.split("?", 1)[0]
            try:
                data = self._read_json()
                text = str(data.get("text", ""))
            except Exception as ex:
                self._send_json(400, {"error": f"JSON không hợp lệ: {ex}"})
                return

            if route == "/predict-spam":
                self._send_json(200, ml_models.predict_spam(text))
            elif route == "/predict-toxic":
                self._send_json(200, ml_models.predict_toxic(text))
            elif route == "/classify-topic":
                self._send_json(200, ml_models.classify_topic(text))
            else:
                self._send_json(404, {"error": "Not found"})

        def log_message(self, format, *args):
            # Giữ log gọn gàng
            pass

    return ThreadingHTTPServer((host, port), MlRequestHandler)


def main():
    host = os.environ.get("ML_HOST", "127.0.0.1")
    port = int(os.environ.get("ML_PORT", "5001"))
    models = PulseMlModels()
    print(f"PulseDesk ML Service đang chạy tại http://{host}:{port}")
    print(f"  - Spam F1      : {models.spam_metrics['f1']} (precision={models.spam_metrics['precision']}, recall={models.spam_metrics['recall']})")
    print(f"  - Toxic F1     : {models.toxic_metrics['f1']} (precision={models.toxic_metrics['precision']}, recall={models.toxic_metrics['recall']})")
    print(f"  - Topic F1Macro: {models.topic_metrics['f1Macro']}")
    server = create_server(host=host, port=port, models=models)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
