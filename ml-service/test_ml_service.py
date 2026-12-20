import json
import threading
import unittest
import urllib.request

from app import create_server
from dataset import SPAM_DATASET, TOPIC_DATASET, TOXIC_DATASET
from model import PulseMlModels


class TestPulseMlService(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.models = PulseMlModels()
        cls.server = create_server(host="127.0.0.1", port=0, models=cls.models)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def _get(self, path: str) -> dict:
        with urllib.request.urlopen(f"http://127.0.0.1:{self.port}{path}", timeout=3) as res:
            return json.loads(res.read().decode("utf-8"))

    def _post(self, path: str, payload: dict) -> dict:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.port}{path}",
            data=raw,
            headers={"Content-Type": "application/json; charset=utf-8"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=3) as res:
            return json.loads(res.read().decode("utf-8"))

    def test_datasets_are_balanced_and_deduplicated(self):
        self.assertGreaterEqual(len(SPAM_DATASET), 100)
        self.assertGreaterEqual(len(TOPIC_DATASET), 100)
        self.assertGreaterEqual(len(TOXIC_DATASET), 90)
        self.assertEqual(len({t.lower() for t, _ in SPAM_DATASET}), len(SPAM_DATASET))
        self.assertEqual(len({t.lower() for t, _ in TOPIC_DATASET}), len(TOPIC_DATASET))
        self.assertEqual(len({t.lower() for t, _ in TOXIC_DATASET}), len(TOXIC_DATASET))

    def test_model_metrics_and_health_endpoint(self):
        health = self._get("/health")
        self.assertEqual(health["status"], "UP")
        self.assertGreaterEqual(health["spamMetrics"]["f1"], 0.80)
        self.assertGreaterEqual(health["toxicMetrics"]["f1"], 0.75)
        self.assertGreaterEqual(health["topicMetrics"]["f1Macro"], 0.70)

    def test_predict_spam_endpoint(self):
        spam = self._post("/predict-spam", {"text": "Nạp đầu thưởng 200% chơi tài xỉu nổ hũ nhận code miễn phí"})
        self.assertTrue(spam["isSpam"])
        self.assertGreater(spam["confidence"], 0.55)

        clean = self._post("/predict-spam", {"text": "Nhờ shop kiểm tra trạng thái đơn hàng DH2026 và xuất hóa đơn VAT"})
        self.assertFalse(clean["isSpam"])

    def test_classify_topic_endpoint(self):
        vat = self._post("/classify-topic", {"text": "Xuất giúp em hóa đơn điện tử VAT 8% theo mã số thuế công ty"})
        self.assertEqual(vat["topic"], "Hóa đơn VAT")

        warranty = self._post("/classify-topic", {"text": "Laptop mới mua bị sọc màn hình cần đổi mới bảo hành"})
        self.assertEqual(warranty["topic"], "Bảo hành & Kỹ thuật")

        shipping = self._post("/classify-topic", {"text": "Mã vận đơn giao thất bại em muốn hẹn giao hàng lại chiều mai"})
        self.assertEqual(shipping["topic"], "Giao nhận")

    def test_predict_toxic_endpoint(self):
        toxic = self._post("/predict-toxic", {"text": "Nhân viên bên này ngu dốt mất dạy toàn đồ lừa đảo"})
        self.assertTrue(toxic["isToxic"])
        self.assertEqual(toxic["label"], "OFFENSIVE")
        self.assertGreaterEqual(toxic["toxicProbability"], 0.58)
        self.assertIn("xác suất", toxic["disclaimer"])

        polite_complaint = self._post(
            "/predict-toxic",
            {"text": "Tôi chưa hài lòng vì đơn hàng giao trễ 2 ngày nhờ anh chị kiểm tra hỗ trợ giúp"},
        )
        self.assertFalse(polite_complaint["isToxic"])
        self.assertEqual(polite_complaint["label"], "CLEAN")


if __name__ == "__main__":
    unittest.main()
