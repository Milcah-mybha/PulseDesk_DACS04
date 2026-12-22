from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import confusion_matrix, f1_score, precision_score, recall_score
from sklearn.model_selection import train_test_split
from sklearn.pipeline import FeatureUnion, Pipeline

from dataset import SPAM_DATASET, TOPIC_DATASET, TOXIC_DATASET


# Pipeline học máy chung: ghép TF-IDF từ (1-2 từ) và cụm ký tự (3-5 ký tự) rồi phân loại bằng LogisticRegression
def _build_pipeline() -> Pipeline:
    return Pipeline([
        ("features", FeatureUnion([
            ("word", TfidfVectorizer(ngram_range=(1, 2), sublinear_tf=True, lowercase=True)),
            ("char", TfidfVectorizer(analyzer="char_wb", ngram_range=(3, 5), sublinear_tf=True, lowercase=True)),
        ])),
        ("clf", LogisticRegression(max_iter=1000, C=4.0, class_weight="balanced", random_state=42)),
    ])


class PulseMlModels:
    def __init__(self):
        self.spam_metrics = self._evaluate_binary(SPAM_DATASET)
        self.topic_metrics = self._evaluate_multiclass(TOPIC_DATASET)
        self.toxic_metrics = self._evaluate_binary(TOXIC_DATASET)

        self.spam_pipeline = _build_pipeline()
        spam_texts = [t for t, _ in SPAM_DATASET]
        spam_labels = [y for _, y in SPAM_DATASET]
        self.spam_pipeline.fit(spam_texts, spam_labels)

        self.topic_pipeline = _build_pipeline()
        topic_texts = [t for t, _ in TOPIC_DATASET]
        topic_labels = [y for _, y in TOPIC_DATASET]
        self.topic_pipeline.fit(topic_texts, topic_labels)

        self.toxic_pipeline = _build_pipeline()
        toxic_texts = [t for t, _ in TOXIC_DATASET]
        toxic_labels = [y for _, y in TOXIC_DATASET]
        self.toxic_pipeline.fit(toxic_texts, toxic_labels)

    def _evaluate_binary(self, dataset):
        texts = [t for t, _ in dataset]
        labels = [y for _, y in dataset]
        x_train, x_test, y_train, y_test = train_test_split(
            texts, labels, test_size=0.25, random_state=42, stratify=labels
        )
        pipe = _build_pipeline()
        pipe.fit(x_train, y_train)
        preds = pipe.predict(x_test)
        return {
            "precision": round(float(precision_score(y_test, preds, zero_division=0)), 4),
            "recall": round(float(recall_score(y_test, preds, zero_division=0)), 4),
            "f1": round(float(f1_score(y_test, preds, zero_division=0)), 4),
            "confusionMatrix": confusion_matrix(y_test, preds).tolist(),
            "trainSize": len(x_train),
            "testSize": len(x_test),
        }

    def _evaluate_multiclass(self, dataset):
        texts = [t for t, _ in dataset]
        labels = [y for _, y in dataset]
        x_train, x_test, y_train, y_test = train_test_split(
            texts, labels, test_size=0.25, random_state=42, stratify=labels
        )
        pipe = _build_pipeline()
        pipe.fit(x_train, y_train)
        preds = pipe.predict(x_test)
        return {
            "precisionMacro": round(float(precision_score(y_test, preds, average="macro", zero_division=0)), 4),
            "recallMacro": round(float(recall_score(y_test, preds, average="macro", zero_division=0)), 4),
            "f1Macro": round(float(f1_score(y_test, preds, average="macro", zero_division=0)), 4),
            "classes": sorted(list(set(labels))),
            "trainSize": len(x_train),
            "testSize": len(x_test),
        }

    # Dự đoán tin nhắn rác/spam dựa trên ngưỡng xác suất >= 0.55
    def predict_spam(self, text: str) -> dict:
        clean = (text or "").strip()
        if not clean:
            return {"isSpam": False, "confidence": 0.0, "reason": "Nội dung trống"}
        probs = self.spam_pipeline.predict_proba([clean])[0]
        spam_prob = float(probs[1])
        is_spam = spam_prob >= 0.55
        if is_spam:
            reason = f"TF-IDF + LogisticRegression dự đoán tin rác ({round(spam_prob * 100)}%)"
        else:
            reason = "Tin nhắn CSKH hợp lệ"
        return {
            "isSpam": is_spam,
            "confidence": round(spam_prob if is_spam else float(probs[0]), 4),
            "spamProbability": round(spam_prob, 4),
            "reason": reason,
        }

    # Phân loại tin nhắn vào 1 trong 5 nhóm chủ đề CSKH kèm điểm tự tin từng lớp
    def classify_topic(self, text: str) -> dict:
        clean = (text or "").strip()
        if not clean:
            return {"topic": "Tư vấn chung", "confidence": 0.0, "scores": {}}
        probs = self.topic_pipeline.predict_proba([clean])[0]
        classes = list(self.topic_pipeline.classes_)
        best_idx = max(range(len(probs)), key=lambda i: probs[i])
        scores = {str(c): round(float(p), 4) for c, p in zip(classes, probs)}
        return {
            "topic": str(classes[best_idx]),
            "confidence": round(float(probs[best_idx]), 4),
            "scores": scores,
        }

    # Dự đoán dấu hiệu ngôn từ xúc phạm (ngưỡng >= 0.58) và luôn gắn cảnh báo để kiểm duyệt viên xác nhận
    def predict_toxic(self, text: str) -> dict:
        disclaimer = "Kết quả dự đoán xác suất từ mô hình TF-IDF + LogisticRegression, cần kiểm duyệt viên xác nhận."
        clean = (text or "").strip()
        if not clean:
            return {
                "isToxic": False,
                "confidence": 0.0,
                "toxicProbability": 0.0,
                "label": "CLEAN",
                "disclaimer": disclaimer,
                "reason": "Nội dung trống",
            }
        probs = self.toxic_pipeline.predict_proba([clean])[0]
        toxic_prob = float(probs[1])
        is_toxic = toxic_prob >= 0.58
        if is_toxic:
            reason = f"Mô hình dự đoán có dấu hiệu ngôn từ xúc phạm/thiếu chuẩn mực ({round(toxic_prob * 100)}%)"
        else:
            reason = "Chưa ghi nhận dấu hiệu xúc phạm rõ rệt"
        return {
            "isToxic": is_toxic,
            "confidence": round(toxic_prob if is_toxic else float(probs[0]), 4),
            "toxicProbability": round(toxic_prob, 4),
            "label": "OFFENSIVE" if is_toxic else "CLEAN",
            "disclaimer": disclaimer,
            "reason": reason,
        }
