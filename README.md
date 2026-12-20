# PulseDesk — Hệ thống Chăm sóc Khách hàng & Tư vấn Nội bộ đa giao thức cho Doanh nghiệp SME

**PulseDesk** là nền tảng ứng dụng Desktop (Client–Server) hợp nhất **Chăm sóc khách hàng (CSKH)**, **Trao đổi nội bộ**, **Quản trị tri thức AI (RAG)** và **Truyền thông mạng bảo mật đa giao thức**, được xây dựng cho doanh nghiệp vừa và nhỏ (SME).

- **Đơn vị:** Khoa Khoa học Máy tính — Trường Đại học Công nghệ Thông tin và Truyền thông Việt – Hàn (VKU), Đại học Đà Nẵng
- **Học phần:** Đồ án Cơ sở 4
- **Sinh viên thực hiện:** Bùi Hà My (`24IT165`) · Nguyễn Văn Vũ (`24IT313`) — Lớp `24JIT`
- **Giảng viên hướng dẫn:** PGS.TS. Huỳnh Công Pháp

---

## Mục lục

1. [Kiến trúc & Công nghệ thực tế](#1-kiến-trúc--công-nghệ-thực-tế)
2. [Các tính năng chính](#2-các-tính-năng-chính)
3. [Cấu trúc thư mục dự án](#3-cấu-trúc-thư-mục-dự-án)
4. [Bảng cổng mạng & Cấu hình Tường lửa](#4-bảng-cổng-mạng--cấu-hình-tường-lửa)
5. [Yêu cầu môi trường & Cấu hình (.env / Client IP & Port)](#5-yêu-cầu-môi-trường--cấu-hình-env--client-ip--port)
6. [Hướng dẫn khởi chạy](#6-hướng-dẫn-khởi-chạy)
7. [Kịch bản chạy Demo tối thiểu 3 Client trên mạng LAN](#7-kịch-bản-chạy-demo-tối-thiểu-3-client-trên-mạng-lan)
8. [Đóng gói bộ cài đặt Client độc lập (jpackage)](#8-đóng-gói-bộ-cài-đặt-client-độc-lập-jpackage)
9. [Kiểm thử tự động](#9-kiểm-thử-tự-động)
10. [Khắc phục sự cố thường gặp](#10-khắc-phục-sự-cố-thường-gặp)

---

## 1. Kiến trúc & Công nghệ thực tế

PulseDesk sử dụng kiến trúc **Client–Server 3 tầng** tách biệt rõ từng kênh giao tiếp theo đặc thù truyền tải:

```text
+-------------------------------------------------------------------+
|                   JavaFX 17 Desktop Clients (3+ máy LAN)          |
|  Customer / Staff / Admin UI  |  VietnameseTelexIme  | .properties |
+----+------------+-------------+------------+--------------+-------+
     |            |             |            |              |
     | HTTP 8080  | TCP 8888    | UDP 8889   | TCP 8890     | RMI-SSL 1099
     | (Filter +  | (Real-time) | (Presence) | (File SHA256)| (+ UDP 8891 Discovery
     |  HEAD/ETag)|             |            |              |  + UDP 8892 Multicast)
     v            v             v            v              v
+-------------------------------------------------------------------+
|                Spring Boot 3.2.5 Backend Server (:server)         |
|  ApiRateLimitServletFilter -> PulseDeskApiController              |
|  PulseTcpSocketServer | PulseUdpPresenceServer | FileTransferSrv  |
|  PulseLanDiscoveryServer | PulseMulticastService | RMI Registry   |
+----------------------+-----------------------------+--------------+
                       |                             |
                       v                             v HTTP (127.0.0.1:5001)
     +-----------------------------------+  +-----------------------+
     |  SQLite Server DB (WAL Mode)      |  | Python ML Service     |
     |  pulsedesk_server.db (10 bảng)    |  | (TF-IDF + LogReg)     |
     +-----------------------------------+  +-----------------------+
                       |
                       v HTTPS (tùy chọn khi có GEMINI_API_KEY)
             Google Gemini REST API
```

### Ngăn xếp công nghệ (Tech Stack)

| Thành phần | Công nghệ / Thư viện | Phiên bản | Vai trò |
| :--- | :--- | :--- | :--- |
| **Desktop Client** | Java + JavaFX (`org.openjfx.javafxplugin`) | JDK 17 / JavaFX `17.0.12` | Giao diện Desktop (MVC), không phụ thuộc Spring/SQLite phía Client |
| **Backend Server** | Java + Spring Boot (`spring-boot-starter-web`, `actuator`, `validation`) | Java 17 / Spring Boot `3.2.5` | Máy chủ trung tâm điều phối REST, TCP, UDP, File Transfer và RMI |
| **Cơ sở dữ liệu** | SQLite JDBC (`org.xerial:sqlite-jdbc`) chế độ `WAL` | `3.45.1.0` | Lưu trữ tập trung phía Server (`pulsedesk_server.db`) với `foreign_keys=ON` |
| **RMI Contract (`:rmi-api`)** | Java RMI over SSL/TLS (`javax.rmi.ssl`, PKCS12) | JDK 17 | Giao tiếp từ xa xác thực Nonce, tra cứu Tri thức và ghi/đọc Audit Log |
| **Python ML Service** | Python + `scikit-learn` (TF-IDF Word/Char N-gram + Logistic Regression) | `scikit-learn >= 1.5.0` | Phân loại Spam (`110` mẫu) & phân loại Chủ đề CSKH (`180` mẫu, 5 lớp) |
| **AI Tổng hợp (RAG)** | Google Gemini REST API (`gemini-3.5-flash-lite`, `gemini-embedding-001`) | Tùy chọn | Trợ lý AI 24/7, AI Copilot gợi ý câu trả lời, AI viết lại lịch sự (có fallback cục bộ) |
| **Bảo mật & Mật mã** | BCrypt (cost 12), RSA-2048 (`SHA256withRSA`), AES-256-GCM, HMAC-SHA256, SHA-256, CRC32, Servlet Filter | Spring Security Crypto + JCA + `OncePerRequestFilter` | Băm mật khẩu, Nonce AP 4.0, ký số phản hồi AI & Hóa đơn VAT PDF, kiểm soát tốc độ HTTP & TCP |

### Lược đồ SQLite Server (`pulsedesk_server.db` — 10 bảng)

1. `users` — Tài khoản, mật khẩu BCrypt, `username`, `staff_id`, vai trò RBAC (`CUSTOMER`, `STAFF`, `ADMIN`)
2. `conversations` — Hội thoại CSKH (`support_*`), nhắn tin nội bộ 1-1 (`dm_*`), nhóm (`grp_*`), trạng thái khóa ca trực và cờ Spam
3. `conversation_members` — Danh sách thành viên tham gia từng hội thoại
4. `messages` — Tin nhắn văn bản, đính kèm, trích dẫn (`reply_to_*`), chuyển tiếp, chỉnh sửa, thu hồi và ghim
5. `attachments` — Siêu dữ liệu tệp đính kèm và mã băm đối soát `sha256_hash`
6. `consultation_memories` — Tri thức kinh nghiệm trích xuất từ hội thoại (đã ẩn danh PII) và trạng thái phê duyệt
7. `knowledge_base` — Tài liệu chính sách SME chuẩn (phân phạm vi công khai / nội bộ)
8. `chatbot_query_logs` — Nhật ký truy vấn AI RAG, điểm tin cậy và phản hồi hữu ích
9. `invoice_requests` — Yêu cầu xuất hóa đơn điện tử PDF (bóc tách AI → chờ Admin duyệt → phát hành kèm `digital_signature` & `signer_key_fingerprint` RSA-2048)
10. `moderation_reviews` — Bảng lưu dữ liệu rà soát kiểm duyệt nội dung

---

## 2. Các tính năng chính

- **Xác thực & Phân quyền RBAC 3 vai trò (`CUSTOMER`, `STAFF`, `ADMIN`):**
  - Không tạo sẵn tài khoản mẫu hardcode. Khi cơ sở dữ liệu chưa có Quản trị viên nào, màn hình đăng ký tự động mở chế độ **"Khởi tạo Admin đầu tiên"** (Admin Bootstrap), sau đó tự khóa lại.
  - Mật khẩu băm BCrypt (work-factor 12), xác thực Bearer Token cho REST và `AUTH_TOKEN` / `AUTH_LOGIN` (Nonce AP 4.0) cho TCP Socket.
- **Nhắn tin thời gian thực & Trải nghiệm nhóm kiểu Zalo:**
  - Tách biệt kênh hỗ trợ khách hàng (`support_*`), chat nội bộ 1-1 (`dm_*`) và nhóm nội bộ (`grp_*`).
  - Hỗ trợ trả lời (reply), chuyển tiếp (forward), chỉnh sửa, thu hồi, ghim tin nhắn, đặt biệt danh thành viên, phân quyền trưởng/phó nhóm, tắt tiếng thành viên và gọi `@AI` công khai trong nhóm.
- **Quản lý ca trực & Khóa độc quyền hội thoại:**
  - Nhân viên CSKH bật trạng thái trực ca (`ON_DUTY`, `BUSY`, `OFF_DUTY`), tiếp nhận (Claim), nhả khóa (Release), chuyển giao (Transfer) hoặc hoàn tất (Resolve) hội thoại để tránh nhiều người cùng trả lời chồng chéo một khách hàng.
- **Truyền tệp nhị phân TCP riêng, HTTP `HEAD`/`ETag` & Hóa đơn VAT PDF ký số RSA-2048:**
  - Kênh TCP cổng `8890` truyền từng chunk 8 KB, tự động tính và đối soát **SHA-256** cả hai đầu, hỗ trợ tối đa 25 MB, tự dọn tệp `.part` khi đứt kết nối.
  - Endpoint `HEAD /api/files/{fileId}` hỗ trợ kiểm tra metadata tệp đính kèm qua `ETag` (`"<sha256>"`) và header `If-None-Match` (`304 Not Modified`) trước khi tải lại.
  - Quy trình hóa đơn điện tử PDF: Nhân viên dùng AI bóc tách thông tin từ chat để gửi yêu cầu (`PENDING_ADMIN`) → Quản trị viên duyệt, xuất tệp PDF chuẩn 1.4, ký số **RSA-2048 (`SHA256withRSA`)** qua `RsaKeyManager` và gửi thẳng vào hội thoại khách hàng. Phía Client (`CustomerInvoicesView` và `AdminDashboardView`) có nút **Xác thực chữ ký số** dùng `ClientDigitalSignatureVerifier` đối chiếu trực tiếp bằng khóa công khai `/api/security/public-key` và SHA-256 tệp cục bộ.
- **Bảo vệ HTTP REST bằng Servlet Filter (`ApiRateLimitServletFilter`):**
  - Kế thừa `OncePerRequestFilter`, gắn các header bảo mật (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `X-PulseDesk-Filter`, `X-Request-Id`) cho toàn bộ `/api/**` và áp dụng giới hạn tần suất IP (`429 RATE_LIMIT_EXCEEDED`, `Retry-After`) đồng bộ cho cả REST API lẫn TCP Socket.
- **Thông báo LAN thời gian thực qua UDP Multicast (`MulticastSocket`, cổng `8892`):**
  - Sử dụng địa chỉ IP lớp D tách theo vai trò: `239.255.10.1` (`ALL`), `239.255.10.2` (`STAFF`), `239.255.10.3` (`ADMIN`), mỗi gói tin có chữ ký `HMAC-SHA256`.
  - Quản trị viên phát thông báo từ tab **Thông báo Multicast LAN** trong `AdminDashboardView` (hoặc `POST /api/multicast/announce`); toàn bộ Client đã `joinGroup()` theo vai trò nhận tức thời trên banner đầu cửa sổ `MainWorkspaceView`.
- **Trung tâm Tri thức AI RAG & Ẩn danh PII:**
  - `PiiRedactor` tự động che thông tin nhạy cảm (SĐT, CCCD, email, mã thẻ...) trước khi lưu kinh nghiệm vào kho tri thức.
  - Hỗ trợ chắt lọc tri thức từ hội thoại, phê duyệt, kiểm thử mô phỏng AI, chèn nhanh tài liệu vào khung chat và AI Copilot gợi ý câu trả lời cho nhân viên.
- **Kiểm duyệt ngôn từ & Chống Spam kết hợp Machine Learning:**
  - Chặn từ ngữ thiếu chuẩn mực ở cả Client và Server, kèm gợi ý **AI viết lại lịch sự**.
  - Tự động phát hiện spam (flood/lặp nội dung/mô hình TF-IDF + Logistic Regression từ Python ML Service) và chuyển hội thoại vào tab **Spam** theo thời gian thực.
- **3 dịch vụ Java RMI over SSL/TLS (cổng `1099`):**
  - `PulseDeskSecurityAuthService` — Cấp Nonce, xác thực đăng nhập & kiểm tra phiên token.
  - `PulseDeskKnowledgeBaseService` — Đếm tài liệu hợp lệ và truy vấn ngữ cảnh RAG từ SQLite theo quyền.
  - `PulseDeskSecurityAuditService` — Ghi nhận và truy vấn nhật ký kiểm toán bảo mật.
  - Tích hợp sẵn công cụ **"Kiểm thử RMI-SSL ngay"** trong màn hình **Cài đặt hệ thống → Kết nối & Máy chủ** (`SettingsView`) để đo độ trễ TLS và kiểm tra trực tiếp cả 3 dịch vụ.
- **Tự động dò tìm Server trong mạng LAN & Bộ gõ tiếng Việt tích hợp:**
  - Client tự phát gói UDP Broadcast `PULSEDESK_DISCOVER_V1` đến cổng `8891` để nhận cấu hình cổng từ Server.
  - Tích hợp `VietnameseTelexIme` trực tiếp trên các ô nhập liệu JavaFX giúp gõ tiếng Việt ổn định trên cả Linux và Windows.

---

## 3. Cấu trúc thư mục dự án

```text
PulseDesk_DACS04/
├── src/                               # JavaFX 17 Desktop Client (không chứa Spring/SQLite)
│   └── main/java/com/pulsedesk/client/
│       ├── PulseDeskApp.java          # Điểm vào JavaFX UI & điều phối kết nối
│       ├── PulseDeskLauncher.java     # Main class khởi chạy JavaFX tương thích jpackage
│       ├── model/                     # DTO Client (UserSession, ServerEndpoint, HealthStatusDto...)
│       ├── service/                   # PulseApiClient, PulseTcpClient, UdpHeartbeatClient,
│       │                              # UdpMulticastClient, FileTransferClient, PulseRmiClient,
│       │                              # ClientDigitalSignatureVerifier, ServerEndpointConfig
│       └── ui/                        # AuthView, MainWorkspaceView, ChatPaneView, AdminDashboardView,
│                                      # KnowledgeHubView, AiAssistantView, CustomerPoliciesView,
│                                      # CustomerInvoicesView, SettingsView, UiKit
├── server/                            # Spring Boot 3.2.5 Standalone Backend Server
│   └── src/main/
│       ├── java/com/pulsedesk/server/
│       │   ├── ai/                    # GeminiAiService, SecureAiRagEngine, PiiRedactor, MlClassifierClient...
│       │   ├── config/                # SqliteDatabaseManager (WAL, schema 10 bảng)
│       │   ├── controller/            # PulseDeskApiController (HTTP REST /api/*)
│       │   ├── net/file/              # PulseFileTransferServer & FileTransferHandler (TCP 8890)
│       │   ├── rmi/                   # PulseRmiServerRegistry & 3 dịch vụ RMI-SSL (TCP 1099)
│       │   ├── security/              # RsaKeyManager, SecurityCryptoUtils, NonceChallengeManager,
│       │   │                          # MessageModerationService, SpamDetectionService,
│       │   │                          # RateLimiterFilter, ApiRateLimitServletFilter
│       │   ├── socket/                # PulseTcpSocketServer (TCP 8888)
│       │   └── udp/                   # PulseUdpPresenceServer (8889), PulseLanDiscoveryServer (8891),
│       │                              # PulseMulticastAnnouncementService (8892)
│       └── resources/
│           ├── application.yml        # Cấu hình cổng, SQLite, RMI, ML, Gemini
│           └── certs/                 # pulsedesk-rmi.p12 & pulsedesk-rmi.cer cho RMI SSL/TLS
├── rmi-api/                           # Module Java Library dùng chung interface RMI & RmiSslManager
├── ml-service/                        # Microservice Python HTTP (TF-IDF + Logistic Regression)
│   ├── app.py                         # HTTP server cổng 5001 (/health, /predict-spam, /classify-topic)
│   ├── dataset.py                     # 110 mẫu Spam & 180 mẫu Chủ đề CSKH tiếng Việt
│   ├── model.py                       # Pipeline TF-IDF + LogisticRegression & đánh giá metrics
│   ├── requirements.txt               # scikit-learn>=1.5.0
│   └── test_ml_service.py             # Bộ unittest cho ML service
├── .env.example                       # Mẫu biến môi trường cho Server
├── build.gradle / settings.gradle     # Cấu hình đa module Gradle (root client + :rmi-api + :server)
├── run-server.sh                      # Chạy Backend Server độc lập (bind 0.0.0.0)
├── run-ml.sh                          # Chạy Python ML microservice (tự tạo venv nếu cần)
├── run-client.sh                      # Chạy JavaFX Client độc lập (tự dò LAN hoặc nhận IP)
├── run-multi-role.sh                  # Bật Server + 3 cửa sổ Client (admin, staff, customer) trên 1 máy
├── package-linux.sh                   # Đóng gói .rpm hoặc app-image cho Linux bằng jpackage
└── package-windows.bat                # Đóng gói .exe cho Windows bằng jpackage + WiX 3.x
```

---

## 4. Bảng cổng mạng & Cấu hình Tường lửa

Khi triển khai mô hình **1 Server + nhiều Client qua mạng LAN**, máy chạy Backend Server cần lắng nghe trên `0.0.0.0` và mở các cổng sau:

| Cổng / Giao thức | Dịch vụ | Phạm vi truy cập | Ghi chú |
| :--- | :--- | :--- | :--- |
| **`8080 / TCP`** | HTTP REST API (`/api/*`) + Servlet Filter | Client trong LAN → Server | Đăng nhập, tải hội thoại/tin nhắn, tri thức, hóa đơn, `HEAD /api/files/{id}` (`ETag`), rate limit |
| **`8888 / TCP`** | TCP Socket Server | Client trong LAN → Server | Chat thời gian thực, đồng bộ nhóm, ca trực, khóa hội thoại & cảnh báo |
| **`8889 / UDP`** | UDP Presence Heartbeat | Client trong LAN → Server | Gói nhị phân 91 byte (`CRC32` + `HMAC-SHA256`), gửi mỗi 5 giây |
| **`8890 / TCP`** | TCP File Transfer Server | Client trong LAN → Server | Truyền/tải tệp đính kèm & hóa đơn PDF (chunk 8 KB, kiểm tra SHA-256) |
| **`8891 / UDP`** | UDP LAN Discovery | Broadcast LAN ↔ Server | Nhận gói `PULSEDESK_DISCOVER_V1` để Client tự tìm IP & cổng Server |
| **`8892 / UDP`** | UDP Multicast Announcements | Server → Nhóm LAN (`239.255.10.1-3`) | Phát thông báo nhóm `ALL`/`STAFF`/`ADMIN` ký `HMAC-SHA256` qua `MulticastSocket` |
| **`1099 / TCP`** | Java RMI Registry (SSL/TLS) | Client trong LAN → Server | Phục vụ 3 dịch vụ RMI-SSL (`Auth`, `KnowledgeBase`, `SecurityAudit`) |
| **`5001 / TCP`** | Python ML Microservice | Nội bộ trên máy Server (`127.0.0.1`) | Tùy chọn; Spring Boot tự fallback sang rule Java nếu dịch vụ ML tắt |

### Mở tường lửa trên máy Server

**Linux — Fedora / RHEL (`firewalld`):**
```bash
sudo firewall-cmd --add-port=8080/tcp --add-port=8888/tcp --add-port=8889/udp \
  --add-port=8890/tcp --add-port=8891/udp --add-port=8892/udp --add-port=1099/tcp --permanent
sudo firewall-cmd --reload
```

**Linux — Ubuntu / Debian (`ufw`):**
```bash
sudo ufw allow 8080/tcp
sudo ufw allow 8888/tcp
sudo ufw allow 8889/udp
sudo ufw allow 8890/tcp
sudo ufw allow 8891/udp
sudo ufw allow 8892/udp
sudo ufw allow 1099/tcp
```

**Windows (PowerShell chạy với quyền Administrator):**
```powershell
New-NetFirewallRule -DisplayName "PulseDesk TCP Ports" -Direction Inbound -Protocol TCP -LocalPort 8080,8888,8890,1099 -Action Allow
New-NetFirewallRule -DisplayName "PulseDesk UDP Ports" -Direction Inbound -Protocol UDP -LocalPort 8889,8891,8892 -Action Allow
```

> Lưu ý: Nếu mạng LAN (ví dụ Wi-Fi công cộng/trường học) bật **AP Isolation** hoặc chặn gói UDP Broadcast, tính năng tự dò LAN ở cổng `8891` có thể không tới được Server; khi đó chỉ cần truyền trực tiếp IP của Server (`./run-client.sh <IP_SERVER>` hoặc nhập IP trong giao diện **Đổi máy chủ**).

---

## 5. Yêu cầu môi trường & Cấu hình (`.env` / Client IP & Port)

### Yêu cầu phần mềm
- **Java Development Kit (JDK) 17** (khuyến nghị Eclipse Temurin 17 hoặc JetBrains Runtime 17; các script `.sh` tự dò thêm trong `$HOME/.jdks/` và `/usr/lib/jvm/java-17-*`).
- **Python 3.10+** (tùy chọn, dùng cho `ml-service` với `scikit-learn >= 1.5.0`).
- **Git** và quyền truy cập mạng tải Gradle dependencies ở lần build đầu tiên.

### Cấu hình Server qua `.env`

Tạo tệp `.env` từ mẫu có sẵn ở thư mục gốc:
```bash
cp .env.example .env
```

`server/src/main/resources/application.yml` tự nạp `.env` (hoặc `../.env`). Danh sách biến cấu hình phía Server:

| Biến môi trường | Mặc định | Ý nghĩa |
| :--- | :--- | :--- |
| `SERVER_ADDRESS` | `0.0.0.0` | Địa chỉ bind HTTP REST API (`0.0.0.0` để nhận kết nối LAN) |
| `SERVER_PORT` | `8080` | Cổng HTTP REST API |
| `TCP_SERVER_PORT` | `8888` | Cổng TCP Socket Server thời gian thực |
| `TCP_WORKER_THREADS` | `16` | Số luồng worker cấu hình cho TCP Socket |
| `UDP_SERVER_PORT` | `8889` | Cổng UDP Presence Heartbeat |
| `FILE_SERVER_PORT` | `8890` | Cổng TCP truyền tệp nhị phân SHA-256 |
| `FILE_STORAGE_DIR` | `build/pulsedesk-storage` | Thư mục lưu tệp đính kèm & hóa đơn PDF trên Server |
| `FILE_MAX_SIZE_BYTES` | `26214400` | Dung lượng tệp tối đa (`25 MB`) |
| `PULSEDESK_DISCOVERY_ENABLED` | `true` | Bật/tắt responder UDP LAN Discovery |
| `PULSEDESK_DISCOVERY_PORT` | `8891` | Cổng UDP LAN Discovery |
| `PULSEDESK_SERVER_NAME` | `PulseDesk-Server` | Tên định danh Server trả về khi dò tìm LAN |
| `MULTICAST_ENABLED` | `true` | Bật/tắt phát thông báo UDP Multicast LAN |
| `MULTICAST_PORT` | `8892` | Cổng UDP Multicast (`239.255.10.1-3`) |
| `MULTICAST_TTL` | `2` | Giá trị Time-To-Live của gói tin Multicast |
| `PULSEDESK_MULTICAST_SECRET` | `PulseDesk-Multicast-Key-2026!` | Khóa bí mật ký HMAC-SHA256 cho gói Multicast |
| `HTTP_RATE_LIMIT_ENABLED` | `true` | Bật/tắt `ApiRateLimitServletFilter` bảo vệ `/api/**` |
| `RMI_ENABLED` | `true` | Bật/tắt Java RMI Registry |
| `RMI_SERVER_PORT` | `1099` | Cổng Java RMI over SSL/TLS |
| `RMI_HOSTNAME` | *(trống)* | **Quan trọng khi demo LAN:** đặt thành IP LAN của máy Server (vd. `192.168.1.50`) để stub RMI trả đúng IP cho các máy Client khác |
| `SQLITE_DB_PATH` | `pulsedesk_server.db` | Đường dẫn tệp CSDL SQLite WAL của Server |
| `ML_SERVICE_ENABLED` | `true` | Bật/tắt gọi microservice Python ML |
| `ML_SERVICE_URL` | `http://127.0.0.1:5001` | URL của `ml-service` |
| `ML_SERVICE_TIMEOUT_MS` | `1500` | Timeout mỗi request sang `ml-service` (ms) |
| `GEMINI_API_KEY` | *(trống)* | API key Google Gemini (để trống nếu chạy offline/fallback cục bộ) |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` | Model Gemini dùng cho RAG, Copilot và viết lại lịch sự |
| `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-001` | Model tạo vector embedding |

> Lưu ý bảo mật RMI trên LAN: Mặc định `RmiSslManager` sử dụng keystore tích hợp (`server/src/main/resources/certs/pulsedesk-rmi.p12`, có thể ghi đè mật khẩu qua biến `PULSEDESK_RMI_STORE_PASSWORD` hoặc `-Dpulsedesk.rmi.storePassword=...`). Khi demo **Java RMI-SSL giữa nhiều máy khác nhau**, hãy đặt `RMI_HOSTNAME=<IP_LAN_CUA_MAY_SERVER>` trong `.env` trước khi chạy `./run-server.sh` (tránh trường hợp JVM stub gắn địa chỉ `127.0.0.1`).

### Cấu hình IP & Cổng phía Client (`ServerEndpointConfig`)

Phía Client giải quyết endpoint Server theo thứ tự ưu tiên sau:

1. **Biến môi trường / JVM System Property:**
   - `PULSEDESK_SERVER_HOST` (`-Dpulsedesk.server.host=...`)
   - `PULSEDESK_HTTP_PORT`, `PULSEDESK_TCP_PORT`, `PULSEDESK_UDP_PORT`, `PULSEDESK_FILE_PORT`, `PULSEDESK_RMI_PORT`
   - `PULSEDESK_MULTICAST_PORT` (`-Dpulsedesk.multicast.port=...`, mặc định `8892`) và `PULSEDESK_MULTICAST_SECRET` (`-Dpulsedesk.multicast.secret=...`)
2. **Tệp `pulsedesk-client.properties`** ở thư mục chạy ứng dụng (các khóa: `server.host`, `server.httpPort`, `server.tcpPort`, `server.udpPort`, `server.filePort`, `server.rmiPort`, `server.name`).
3. **Cấu hình đã lưu cục bộ theo hồ sơ (`pulsedesk_client_<profile>.properties`):**
   - Chọn hồ sơ thông qua `PULSEDESK_PROFILE` (mặc định `default`; nếu đóng gói `jpackage`, tệp được lưu tại `~/.pulsedesk/`).
   - Lưu tự động khi người dùng nhập IP/cổng trong màn hình **Đăng nhập → Đổi máy chủ** hoặc **Cài đặt → Kết nối & Máy chủ**.
4. **Tự động dò tìm Server trong LAN (`UDP 8891`):** Khi chưa cấu hình IP từ xa, `ServerBootstrapManager` tự broadcast `PULSEDESK_DISCOVER_V1` để nhận địa chỉ Server.
5. **Fallback cục bộ:** `127.0.0.1` với bộ cổng mặc định (`8080`, `8888`, `8889`, `8890`, `1099`).

---

## 6. Hướng dẫn khởi chạy

### Cách 1: Chạy nhanh 1 máy đa vai trò (Khuyên dùng khi kiểm thử cục bộ)

Lệnh dưới đây tự động kiểm tra/khởi chạy Backend Server (cổng `8080/8888/8889/8890/8891/1099`) và mở đồng thời **3 cửa sổ JavaFX Client** với 3 hồ sơ tách biệt (`admin`, `staff`, `customer`):

```bash
./run-multi-role.sh
```

Nếu muốn chạy kèm **Python ML Service**, mở một terminal khác chạy trước:
```bash
./run-ml.sh
```

Có thể mở lại riêng từng cửa sổ theo hồ sơ:
```bash
./run-multi-role.sh admin
./run-multi-role.sh staff
./run-multi-role.sh customer
```

### Cách 2: Chạy tách biệt Server, ML Service và Client (Triển khai thực tế / LAN)

**Trên máy Server (Linux/macOS):**
```bash
# Terminal 1 (tùy chọn): Khởi chạy Python ML Service (tự tạo ml-service/.venv và cài scikit-learn)
./run-ml.sh

# Terminal 2: Khởi chạy Standalone Spring Boot Server (SQLite WAL + đa giao thức)
./run-server.sh
```

**Trên từng máy Client (Linux/macOS):**
```bash
# Tự động tìm Server trong mạng LAN qua UDP 8891
./run-client.sh

# Hoặc chỉ định trực tiếp IP LAN của máy Server
./run-client.sh 192.168.1.50
```

**Trên Windows (Command Prompt / PowerShell):**
```bat
REM Khởi chạy Backend Server trên máy Server
set SERVER_ADDRESS=0.0.0.0
set PULSEDESK_DISCOVERY_ENABLED=true
gradlew.bat :server:bootRun --console=plain

REM Khởi chạy Python ML Service (tùy chọn)
python -m pip install -r ml-service\requirements.txt
python ml-service\app.py

REM Khởi chạy Client trên máy khách (tự dò LAN hoặc chỉ định IP)
set PULSEDESK_CLIENT_ONLY=true
set PULSEDESK_SERVER_HOST=192.168.1.50
gradlew.bat run --console=plain
```

---

## 7. Kịch bản chạy Demo tối thiểu 3 Client trên mạng LAN

Kịch bản chuẩn bị cho buổi trình diễn/bảo vệ đồ án với **1 máy Server** (giả sử IP LAN là `192.168.1.50`) và **tối thiểu 3 máy Client** (hoặc 3 tiến trình Client tách biệt) đóng 3 vai trò: **`ADMIN`**, **`STAFF`**, **`CUSTOMER`**.

### Bước 1: Chuẩn bị Server & kiểm tra trạng thái
1. Trên máy Server (`192.168.1.50`), tạo `.env` từ `.env.example`:
   - Đặt `RMI_HOSTNAME=192.168.1.50` (bắt buộc để 3 máy Client gọi RMI-SSL qua LAN thành công).
   - *(Tùy chọn)* điền `GEMINI_API_KEY` để bật AI Gemini thật (nếu không có mạng/key, hệ thống vẫn chạy bằng bộ máy fallback cục bộ).
2. Mở các cổng firewall `8080/tcp`, `8888/tcp`, `8889/udp`, `8890/tcp`, `8891/udp`, `8892/udp`, `1099/tcp`.
3. Chạy `./run-ml.sh` (Terminal 1) và `./run-server.sh` (Terminal 2).
4. Kiểm tra log Server hiển thị đầy đủ các cổng `8080`, `8888`, `8889`, `8890`, `8891`, `8892`, `1099` và `mlServiceOnline: true` tại `http://192.168.1.50:8080/api/health/server`.

### Bước 2: Kết nối 3 Client vào Server
1. Khởi chạy Client trên **3 máy** bằng `./run-client.sh` (hoặc truyền IP `./run-client.sh 192.168.1.50`, hoặc mở bộ cài đã đóng gói bằng `jpackage`).
2. Quan sát màn hình **Đăng nhập**: banner kết nối tự dò LAN qua UDP `8891` và chuyển sang trạng thái sẵn sàng kết nối tới `192.168.1.50:8080`.

### Bước 3: Thiết lập 3 tài khoản theo 3 vai trò
1. **Client 1 (`ADMIN`):** Ở lần chạy đầu tiên khi DB chưa có Admin, vào tab **Đăng ký tài khoản** → chọn **"Khởi tạo Admin đầu tiên"** để tạo tài khoản Quản trị viên → đăng nhập.
2. **Client 2 (`STAFF`):** Vào tab **Đăng ký tài khoản** tạo tài khoản thứ hai (mặc định là `CUSTOMER`). Sau đó tại **Client 1 (`ADMIN`)**, mở **Cài đặt hệ thống → Quản trị hệ thống → Tài khoản & Phân quyền**, nâng cấp tài khoản này thành **`STAFF`** (Nhân viên CSKH) → Client 2 đăng xuất và đăng nhập lại với quyền `STAFF`.
3. **Client 3 (`CUSTOMER`):** Đăng ký và đăng nhập tài khoản Khách hàng thứ ba.

### Bước 4: Trình diễn các luồng nghiệp vụ & công nghệ mạng

| STT | Nội dung demo | Thao tác thực hiện trên 3 Client | Kết quả kiểm chứng |
| :-: | :--- | :--- | :--- |
| **1** | **Chat thời gian thực TCP (8888) & Khóa ca trực CSKH** | **Client 2 (Staff)** bật trạng thái trực ca (`ON_DUTY`). **Client 3 (Customer)** gửi tin nhắn hỏi bảo hành/đổi trả trên kênh hỗ trợ. **Client 2** bấm tiếp nhận (Claim) hội thoại và trả lời. | Tin nhắn đến tức thì qua TCP `8888`; khách hàng thấy tên định danh ẩn danh chuẩn của CSKH; hội thoại đổi trạng thái `ASSIGNED`, tránh nhân viên khác trả lời trùng. |
| **2** | **Truyền tệp SHA-256 (8890), Hóa đơn PDF ký số RSA-2048 & HTTP `HEAD`/`ETag`** | **Client 3** gửi tệp ảnh/PDF hoặc yêu cầu xuất hóa đơn VAT. **Client 2 (Staff)** dùng công cụ **Xuất hóa đơn** gửi yêu cầu (`PENDING_ADMIN`). **Client 1 (Admin)** vào tab **Duyệt Hóa đơn PDF** phê duyệt. Sau đó **Client 3** vào mục **Hóa đơn của tôi**, bấm **Tải & Mở PDF** rồi bấm **Xác thực chữ ký số**. | Tệp truyền qua TCP `8890` đối soát SHA-256 (`HEAD /api/files/{id}` trả `ETag` / `304 Not Modified` khi khớp cache). Server sinh PDF 1.4 kèm chữ ký số **RSA-2048 (`SHA256withRSA`)**; Client xác thực chữ ký hợp lệ bằng khóa công khai `/api/security/public-key` và kiểm tra SHA-256 tệp cục bộ. |
| **3** | **Nhóm chat nội bộ & `@AI` công khai** | **Client 1** và **Client 2** tạo nhóm nội bộ, thử đổi biệt danh, trả lời/ghim tin nhắn và nhắn `@AI tóm tắt tình huống`. | Các thay đổi đồng bộ `GROUP_SYNC` tức thời qua TCP `8888`; `@AI` phản hồi công khai cho toàn bộ thành viên nhóm. |
| **4** | **Kiểm duyệt ngôn từ & Chống Spam (ML TF-IDF + Logistic Regression)** | Thử gửi tin nhắn thiếu chuẩn mực từ **Staff** (bị chặn + hiện nút **AI viết lại lịch sự**) và gửi tin rác quảng cáo cờ bạc từ **Customer** (hoặc spam dồn dập). | Ngôn từ vi phạm bị chặn ngay; tin rác được `ml-service` (`/predict-spam`) phát hiện và tự chuyển hội thoại vào tab **Spam** theo thời gian thực. |
| **5** | **Trung tâm Tri thức AI RAG & Ẩn danh PII** | **Client 2 (Staff)** chắt lọc kinh nghiệm từ hội thoại vừa xử lý (chứa thử SĐT/email), **Client 1 (Admin)** duyệt trong **Trung tâm Tri thức AI**, sau đó **Client 3** hỏi **Trợ lý AI 24/7**. | PII được tự động che trước khi lưu; Trợ lý AI trả lời dựa trên tri thức đã duyệt kèm trích dẫn và chữ ký số RSA; tài liệu `INTERNAL_ONLY` bị cô lập khỏi Khách hàng. |
| **6** | **Kiểm thử Java RMI over SSL/TLS (1099)** | Tại **Cài đặt hệ thống → Kết nối & Máy chủ** trên bất kỳ Client nào (đặc biệt trên **Client 1 Admin**), nhập từ khóa (vd. `bảo hành`) và bấm **"Kiểm thử RMI-SSL ngay"**. | Hiển thị banner Server, độ trễ bắt tay TLS (ms), xác nhận phiên hợp lệ, số tài liệu phù hợp truy vấn từ SQLite qua `KnowledgeBaseRemoteService` và log `SecurityAuditRemoteService`. |
| **7** | **Thông báo LAN qua UDP Multicast (`8892`) & Servlet Rate-Limit** | Tại **Client 1 (Admin)** → **Cài đặt hệ thống → Quản trị hệ thống → Thông báo Multicast LAN**, chọn nhóm `ALL (239.255.10.1)` và phát thông báo thử; thử phát thêm nhóm `STAFF (239.255.10.2)`. | Toàn bộ Client trong nhóm nhận banner `[UDP Multicast ...]` tức thì trên đầu màn hình; gói gửi tới `STAFF` chỉ hiện ở **Admin** & **Staff**, không làm phiền **Customer**. Có thể kiểm tra thống kê Servlet Filter (`httpFilterTotalRequests` / `httpFilterBlockedRequests`) tại `/api/health/server`. |

---

## 8. Đóng gói bộ cài đặt Client độc lập (jpackage)

Bộ cài đặt đóng gói **chỉ chứa JavaFX Client + JRE 17 thu gọn**, không đính kèm Spring Boot hay SQLite Server, phù hợp phát cho các máy trạm kết nối vào Server qua LAN.

- **Trên Linux (Fedora / RHEL):**
  ```bash
  # Tạo gói .rpm (nếu có rpmbuild) hoặc app-image tại build/dist/PulseDesk
  ./package-linux.sh

  # Luôn tạo thư mục app-image độc lập (không cần rpmbuild)
  ./package-linux.sh --app-image
  ```
  Chạy thử app-image: `build/dist/PulseDesk/bin/PulseDesk`

- **Trên Windows (cài sẵn JDK 17 + WiX Toolset 3.11+):**
  ```bat
  package-windows.bat
  ```
  Hoặc chỉ tạo thư mục chạy trực tiếp không cần WiX:
  ```bat
  gradlew.bat packageAppImage --console=plain
  ```

---

## 9. Kiểm thử tự động

Chạy toàn bộ bộ kiểm thử Java (JUnit 5 — bao gồm RMI-SSL qua `PulseRmiSslIntegrationTest`, Servlet Rate-Limit Filter qua `ApiRateLimitServletFilterTest`, Chữ ký số Hóa đơn & HTTP `HEAD` qua `InvoiceDigitalSignatureAndHeadTest`, UDP Multicast qua `PulseMulticastAnnouncementServiceTest`, Client RSA verifier qua `ClientDigitalSignatureVerifierTest`, TCP/UDP Security, RBAC, File Transfer SHA-256, Moderation, Spam, SQLite WAL) và Python ML:

```bash
# Kiểm thử Backend (:server, bao gồm tích hợp :rmi-api) và JavaFX Client (root :test)
./gradlew :server:test :test --console=plain

# Kiểm thử Python ML microservice
python3 -m unittest discover -s ml-service -v
```

> Lưu ý: Gradle sẽ tự biên dịch `:rmi-api` và `:server` trước khi chạy hai bộ kiểm thử `:server:test` và `:test`.

---

## 10. Khắc phục sự cố thường gặp

| Triệu chứng | Nguyên nhân & Cách xử lý |
| :--- | :--- |
| **Client báo *"Chưa tìm thấy PulseDesk Server"* dù Server đã bật** | Kiểm tra tường lửa trên máy Server đã mở `8080/tcp`, `8888/tcp`, `8889/udp`, `8890/tcp`, `8891/udp`, `8892/udp`, `1099/tcp` chưa; hoặc mạng Wi-Fi chặn broadcast UDP `8891` → chạy `./run-client.sh <IP_SERVER>` hoặc nhập IP trực tiếp ở nút **Đổi máy chủ**. |
| **REST/TCP hoạt động qua LAN nhưng *Kiểm thử RMI-SSL* báo lỗi `Connection refused to host: 127.0.0.1`** | Do Java RMI server chưa biết IP LAN của chính mình. Đặt `RMI_HOSTNAME=<IP_LAN_SERVER>` trong `.env` rồi khởi động lại `./run-server.sh`. |
| **Lỗi không tìm thấy JDK 17 hoặc thiếu JavaFX** | Cài JDK 17 (Temurin 17 / JBR 17) và trỏ `JAVA_HOME` tới đúng thư mục JDK 17. Gradle tự tải các module JavaFX `17.0.12` phù hợp hệ điều hành. |
| **Không gõ được tiếng Việt trên Linux (IBus / Wayland)** | Hệ thống đã tích hợp sẵn `VietnameseTelexIme` trong các ô nhập liệu JavaFX (tự động bật mặc định trên Linux, bật/tắt nhanh bằng nút **VI/EN** hoặc phím tắt `Alt+V`), đồng thời script `run-client.sh` / `run-multi-role.sh` cấu hình sẵn `GTK_IM_MODULE=ibus`. |
| **Chưa có `GEMINI_API_KEY` hoặc mất Internet khi demo** | Bỏ trống `GEMINI_API_KEY` trong `.env`. `SecureAiRagEngine` và gợi ý viết lại lịch sự (`MessageModerationService`) sẽ tự chuyển sang chế độ suy luận cục bộ từ SQLite và từ điển chuẩn hóa. |
| **Python ML Service báo lỗi thiếu `scikit-learn`** | Chạy `./run-ml.sh` (script tự tạo `ml-service/.venv` và cài `ml-service/requirements.txt`). Nếu máy không có Python, Server vẫn tự động fallback sang rule Java bình thường. |
