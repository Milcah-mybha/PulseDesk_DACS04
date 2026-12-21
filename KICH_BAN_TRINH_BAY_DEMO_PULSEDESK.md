# Kịch bản Thuyết trình & Live Demo Bảo vệ Đồ án Cơ sở 4 — PulseDesk SME

> **Đề tài:** Xây dựng hệ thống hỗ trợ khách hàng & cộng tác nội bộ cho doanh nghiệp vừa và nhỏ (**PulseDesk SME**) tích hợp AI RAG, Học máy phát hiện Spam/Xúc phạm & Truyền thông đa giao thức bảo mật  
> **Học phần:** Đồ án Cơ sở 4 (*Foundation Project 4*) — Khoa Khoa học Máy tính, Trường ĐH CNTT & TT Việt – Hàn (**VKU**)  
> **Nhóm sinh viên thực hiện:** **Bùi Hà My** (`24IT165`) & **Nguyễn Văn Vũ** (`24IT313`) — Lớp **24JIT**  
> **Giảng viên hướng dẫn:** **PGS.TS. Huỳnh Công Pháp**  
> **Đồng bộ phiên bản mã nguồn:** Nhánh `main` (bao gồm kiến trúc hợp nhất tài khoản `USER`, Tri thức 4 tầng & Hồ sơ thói quen cá nhân, 12 bảng SQLite WAL, 19 slide `SLIDE_BAO_CAO_PULSEDESK.pptx`).

---

## 1. Bố cục buổi bảo vệ, Phân công 2 thành viên & Khớp Slide (Tổng ~12–15 phút)

| Thời lượng | Phần trình bày | Slide đồng bộ | Người trình bày gợi ý | Trọng tâm thể hiện trước Hội đồng |
| :-: | :--- | :---: | :--- | :--- |
| **~3 phút** | **Phần 1:** Mở đầu, Bài toán SME & Kiến trúc tổng quan | **Slide 1 – 10** | **Thành viên 1** *(My)* | Đặt vấn đề SME, chuyển từ phân quyền cứng 3 vai trò sang **tài khoản hợp nhất `USER` + phân quyền theo Nhóm**, 8 cổng mạng & 12 bảng SQLite WAL. |
| **~4 phút** | **Phần 2A (Màn 1 – 4):** Show App: LAN Discovery, Chat bảo mật `AES-256-GCM`, File `SHA-256`, Phân quyền Nhóm, Lọc thô tục `0ms` & Python ML | **Slide 11 – 14, 16** | **Thành viên 2** *(Vũ — cầm chuột App 1)* + **Thành viên 1** *(nhắn đối ứng App 2)* | Chứng minh thực tế đa giao thức (`UDP 8891`, `HTTP 8080`, `TCP 8888`, `UDP 8889`, `TCP 8890`, ML `:5001`), cô lập `Spam (N)` từng user. |
| **~3.5 phút** | **Phần 2B (Màn 5 – 7):** Show App: Trợ lý AI RAG, Tri thức 4 tầng, Học thói quen, Cài đặt Liquid Glass, Demo **Java RMI-SSL (`1099`)**, Ký số PDF & Kết quả ML/Test | **Slide 13, 15, 16, 17, 18, 19** | **Thành viên 1** & **Thành viên 2** *(luân phiên)* | Chứng minh AI RAG (`PiiRedactor`), học thói quen nhẹ **0 LLM calls**, bấm nút **Kiểm thử RMI-SSL ngay**, metric 3 mô hình ML & 119 bài test. |
| **~2–3 phút** | **Phần 3:** Trả lời phản biện (Q&A) | **Slide 10, 17, 18** | **Cả 2 thành viên** | Trả lời thẳng trọng tâm bằng thông số, class và luồng kỹ thuật có thật trong mã nguồn. |

---

## 2. Bảng tra nhanh 8 cổng dịch vụ & Công nghệ cốt lõi (Cheat-sheet cầm tay)

| Cổng / Giao thức | Lớp / Thành phần mã nguồn | Nhiệm vụ chính | Bảo mật & Toàn vẹn |
| :---: | :--- | :--- | :--- |
| **`8080 / TCP`** | `Spring Boot 3.2.5` (`PulseDeskApiController`, `ApiRateLimitServletFilter`) | HTTP REST API (`/api/*`), Đăng nhập/Đăng ký, Tri thức, Thói quen, File metadata & Cache | Mật khẩu `BCrypt`, `Bearer Token`, chống brute-force trả HTTP `429 Retry-After`, `HEAD /api/files/{id}` (`ETag` / `304 Not Modified`) |
| **`8888 / TCP`** | `PulseTcpSocketServer` ↔ `PulseTcpClient` | Chat thời gian thực, `GROUP_SYNC`, Sửa/Thu hồi/Ghim/Reply, `@AI` trong nhóm, đồng bộ Spam | Bắt tay `RSA-2048` (`SYSTEM` → `EXCHANGE_SESSION_KEY` → `SESSION_KEY_ACK`) → mã hóa 2 chiều **AES-256-GCM** (`SECURE_PAYLOAD`) + **Nonce AP 4.0** |
| **`8889 / UDP`** | `PulseUdpPresenceServer` ↔ `UdpHeartbeatClient` | Heartbeat trạng thái **Trực tuyến** (`Online/Offline`) gửi mỗi **5 giây** (timeout **15 giây**) | Gói nhị phân **91 bytes** có `CRC32` (8B) + chữ ký **HMAC-SHA256** (32B) + `sequenceNumber` chống Replay & UDP Spoofing |
| **`8890 / TCP`** | `PulseFileTransferServer` ↔ `FileTransferClient` | Truyền/tải tệp đính kèm nhị phân & PDF hóa đơn (chunk **8 KB**, tối đa **25 MB**) | Đối soát băm **SHA-256** đầu–cuối; ngắt kết nối giữa chừng tự xóa tệp `.part` |
| **`8891 / UDP`** | `PulseLanDiscoveryServer` ↔ `ServerBootstrapManager` | Tự động dò IP & bộ cổng của Máy chủ trong mạng LAN qua gói Broadcast `PULSEDESK_DISCOVER_V1` | Có cơ chế fallback nhập IP thủ công (`pulsedesk-client.properties` / nút `Đổi máy chủ / Tìm LAN`) nếu Wi-Fi chặn Broadcast |
| **`8892 / UDP`** | `PulseMulticastAnnouncementService` ↔ `UdpMulticastClient` | Phát thông báo khẩn trong LAN tới các nhóm IP lớp D `239.255.10.1` (`ALL`), `.2` (`STAFF`), `.3` (`ADMIN`), TTL=2, tối đa 1350B | Ký **HMAC-SHA256** chống giả mạo gói tin Multicast trong LAN |
| **`1099 / TCP`** | `PulseRmiServerRegistry` (`:rmi-api`) ↔ `PulseRmiClient` | **Java RMI over SSL/TLS** cung cấp 3 dịch vụ từ xa: `SecurityAuthRemoteService`, `KnowledgeBaseRemoteService`, `SecurityAuditRemoteService` | Chứng chỉ số `pulsedesk-rmi.p12` qua `RmiSslManager` & `PulseRmiSslClientSocketFactory` |
| **`5001 / TCP`** | `ml-service/app.py` (`Python 3 ThreadingHTTPServer` + `scikit-learn`) | 3 mô hình `FeatureUnion` (Word 1–2 + Char_wb 3–5) + `LogisticRegression`: `/predict-spam`, `/predict-toxic`, `/classify-topic` | Chạy nội bộ `127.0.0.1:5001` trên Server (timeout `1500ms`); tự **fallback sang rule Java** nếu tắt ML service |

**Cơ sở dữ liệu & Client:**
- **CSDL tập trung phía Server (`pulsedesk_server.db`):** **SQLite 3 WAL** (`journal_mode=WAL`, `foreign_keys=ON`, `busy_timeout=5000ms`, đồng bộ ghi qua `WriteLock` trong `SqliteDatabaseManager`) gồm đúng **12 bảng**: `users`, `conversations`, `conversation_members`, `user_spam_conversations`, `messages`, `attachments`, `consultation_memories`, `user_habit_profiles`, `knowledge_base`, `chatbot_query_logs`, `invoice_requests`, `moderation_reviews`. **Máy trạm hoàn toàn không lưu SQLite cục bộ.**
- **Desktop Client:** **Java 17** + **JavaFX 17.0.12** thiết kế **Liquid Glass**, Floating Dock 4 mục (`Chat | AI | Tri thức | Cài đặt`), nút cầu `AI Orb` (`Alt+A`), 6 nền cực quang Sáng/Tối + ảnh nền tùy chọn, thu phóng `80%–140%` (`Ctrl +`/`Ctrl -`/`Ctrl 0`), bộ gõ `VietnameseTelexIme` tích hợp (`VI/EN` hoặc `Alt+V`), đóng gói độc lập bằng `jpackage` (`package-linux.sh` / `package-windows.bat`).

---

## Phần 0 — Checklist chuẩn bị 3 phút trước giờ bảo vệ

### Bước 1: Khởi chạy hệ thống trên máy Server (hoặc chạy 1 máy demo)

1. *(Tùy chọn nếu muốn AI Gemini thật)* Tạo `.env` từ `.env.example`:
   - Điền `GEMINI_API_KEY=...` (nếu hội trường không có mạng, để trống — hệ thống vẫn trả lời RAG nội bộ qua `VietnameseSemanticScorer`).
   - Nếu demo qua **LAN nhiều máy**, bắt buộc đặt `RMI_HOSTNAME=<IP_LAN_MAY_SERVER>` (ví dụ `192.168.1.50`) và mở các cổng tường lửa `8080, 8888, 8890, 1099 (TCP)` và `8889, 8891, 8892 (UDP)`.
2. **Terminal 1 — Bật Python ML Service (`127.0.0.1:5001`):**
   ```bash
   ./run-ml.sh
   ```
   *(Chờ log hiện đủ 3 dòng metrics: `Spam F1`, `Toxic F1`, `Topic F1Macro`.)*
3. **Terminal 2 — Bật Backend Server đa giao thức (`0.0.0.0`):**
   ```bash
   ./run-server.sh
   ```
   *(Chờ Server bind đủ `8080`, `8888`, `8889`, `8890`, `8891`, `8892`, `1099`.)*
4. **Kiểm tra sức khỏe nhanh trước khi bước lên bục:**
   ```bash
   curl -s http://127.0.0.1:5001/health && echo ""
   curl -s http://127.0.0.1:8080/api/health/server && echo ""
   ```
5. **Bật 2–3 cửa sổ Client:**
   - **Nếu demo nhiều máy qua LAN:** trên mỗi laptop Client chạy `./run-client.sh` (tự dò LAN `UDP 8891`) hoặc mở bản cài `jpackage` (`build/dist/PulseDesk/bin/PulseDesk`).
   - **Nếu demo trên 1 máy (chia đôi màn hình / Alt+Tab):**
     ```bash
     ./run-multi-role.sh
     ```
     *(Script mở sẵn 3 cửa sổ Client với 3 hồ sơ cấu hình tách biệt `admin`, `staff`, `customer` để đóng vai 2–3 người dùng `USER` khác nhau nhắn tin qua lại.)*

### Bước 2: Chuẩn bị sẵn "dữ liệu mồi" & Phương án dự phòng (Plan B)

- **Tài khoản mẫu:** chuẩn bị 3 tài khoản `USER` đã đăng ký sẵn (ví dụ `@minh_quan`, `@ha_my`, `@van_vu`) hoặc đăng ký live 1 tài khoản mới nếu cần.
- **Nhóm chat mẫu:** 1 nhóm chat (ví dụ *"Team Dự án PulseDesk"*) có sẵn 2–3 thành viên để thao tác phân quyền `OWNER / ADMIN / MEMBER` nhanh.
- **Tin nhắn mồi copy-paste sẵn (ghi chú nhỏ):**
  - Câu thô tục test lọc `0ms`: một câu có từ thô tục (hoặc cố tình viết lách có dấu chấm/ký tự xen giữa) để kích hoạt `ClientSafetyFilter` + nút `AI viết lại lịch sự`.
  - Câu Spam mẫu test ML `/predict-spam`: `"Nạp đầu thưởng 200% chơi tài xỉu nổ hũ nhận code miễn phí tại bit.ly/km"`
  - Câu Tri thức test `PiiRedactor`: `"Khách hàng 0912345678 email test@gmail.com hỏi đơn DH2026 bảo hành bao lâu"` → `"Sản phẩm bảo hành 12 tháng đổi mới trong 30 ngày đầu."`
- **Tệp đính kèm mẫu:** 1 ảnh `.png`/`.jpg` nhỏ và 1 file `.pdf` nhỏ (< 5 MB) trên Desktop để demo truyền file `TCP 8890` + `SHA-256`.
- **Plan B khi phòng bảo vệ gặp sự cố:**
  - *Wi-Fi trường chặn UDP Broadcast `8891`:* bấm nút **`Đổi máy chủ / Tìm LAN`** ngay trên `AuthView` (hoặc chạy `./run-client.sh <IP_LAN>`) để nhập IP trực tiếp, không bị đứng demo.
  - *Phòng bảo vệ mất Internet / hết quota Gemini:* không sao — `SecureAiRagEngine` tự chuyển sang bộ suy luận cục bộ `VietnameseSemanticScorer` + trích xuất nguồn SQLite WAL.
  - *RMI-SSL trên LAN báo `127.0.0.1`:* đặt `RMI_HOSTNAME=<IP_LAN_SERVER>` trước khi chạy `./run-server.sh`.

---

## Phần 1 — Mở đầu, Bài toán & Kiến trúc tổng quan (Slide 1 – 10 | ~3 phút)

### Slide 1 – 4: Giới thiệu nhóm & Bài toán SME
- **Thao tác:** Đứng trình bày trên **Slide 1 → Slide 4** (chưa cần thao tác app nhiều, có thể để sẵn màn hình `AuthView` ở cửa sổ nền).
- **Lời thuyết trình mẫu:**
  > *"Kính thưa Quý thầy cô trong Hội đồng, em là [Tên], cùng bạn [Tên bạn], lớp 24JIT. Hôm nay nhóm xin trình bày Đồ án Cơ sở 4: **PulseDesk SME** — nền tảng desktop hỗ trợ chăm sóc khách hàng và cộng tác nội bộ cho doanh nghiệp vừa và nhỏ, xây dựng trên mô hình Client–Server đa giao thức có tích hợp AI RAG và Machine Learning."*
  >
  > *"Thực tế tại các doanh nghiệp SME, nhân viên thường dùng lẫn lộn các app chat cá nhân để xử lý công việc: dữ liệu phân tán ở nhiều máy trạm, tin rác/spam lẫn vào luồng hỗ trợ, tin nhắn thiếu chuẩn mực dễ gửi nhầm sang khách hàng, và mỗi nhân sự mới lại phải hỏi lại những quy trình cũ. Từ bài toán đó, PulseDesk giải quyết 3 trụ cột:*
  > *1. **Tập trung dữ liệu & truyền thông bảo mật qua LAN/Client-Server**: toàn bộ dữ liệu nằm tại **12 bảng SQLite WAL** trên máy chủ, Client đóng gói `jpackage` gọn nhẹ không lưu DB cục bộ.*
  > *2. **Kiến trúc linh hoạt theo Nhóm chat**: hợp nhất tài khoản hệ thống thành **`USER`** đồng nhất, bỏ phân quyền cứng nhắc theo 3 vai trò hệ thống rời rạc; mọi phân quyền quản trị (`OWNER / ADMIN / MEMBER`) nằm ngay trong từng **Nhóm chat**.*
  > *3. **AI thực dụng & an toàn**: kiểm duyệt ngôn từ `0ms` + AI viết lại lịch sự, 3 mô hình **Python ML (`TF-IDF + Logistic Regression`)** phân loại Spam/Xúc phạm/Chủ đề, **AI RAG 4 tầng phạm vi** tự ẩn danh PII, và **Hồ sơ thói quen tự học** không tốn chi phí gọi LLM."*

### Slide 5 – 10: Công nghệ cốt lõi & Thiết kế hệ thống
- **Thao tác:** Lướt qua **Slide 5** (Stack công nghệ), **Slide 7** (Use Case 3 nhóm tác nhân: *Người dùng PulseDesk (`USER`)*, *Trưởng nhóm / Quản trị nhóm (`OWNER/ADMIN`)*, *Dịch vụ AI/ML & RMI-SSL*), **Slide 8** (Class Diagram) và dừng 20 giây ở **Slide 10** (Sơ đồ ERD **12 bảng SQLite WAL**).
- **Lời thuyết trình mẫu:**
  > *"Về công nghệ (Slide 5): Client viết bằng **Java 17 & JavaFX 17.0.12** theo ngôn ngữ thiết kế **Liquid Glass**; Backend sử dụng **Spring Boot 3.2.5** kết hợp đa giao thức mạng (**HTTP REST 8080**, **TCP Socket AES-256-GCM 8888**, **UDP Heartbeat 8889**, **TCP File SHA-256 8890**, **UDP LAN Discovery 8891**, **UDP Multicast 8892** và **Java RMI over SSL/TLS 1099** thông qua module dùng chung `:rmi-api`); dịch vụ **Python ML** chạy nội bộ ở cổng **5001**."*
  >
  > *"Trên Slide 10 là CSDL quan hệ **SQLite 3 chế độ WAL** gồm **12 bảng** tập trung tại Server — bật `foreign_keys=ON`, `busy_timeout=5000ms` và đồng bộ ghi bằng `WriteLock`. Sau đây nhóm xin **Demo trực tiếp ứng dụng** đi qua 7 kịch bản từ kết nối mạng, nhắn tin bảo mật đến AI, Machine Learning và Java RMI-SSL."*

---

## Phần 2 — Kịch bản Live Demo 7 Màn (Show App + Tính năng + Công nghệ + Luồng xử lý)

---

### MÀN 1: Tự dò Server LAN, Đăng nhập hợp nhất (`USER`), Bắt tay `RSA-2048 → AES-256-GCM` & `UDP Heartbeat` *(Slide 12)*

#### 🎬 Thao tác Show App
1. Mở **Cửa sổ Client 1** đang ở màn hình `AuthView`.
2. Chỉ vào banner trạng thái ở đầu form (hệ thống tự dò LAN) → bấm nút **`Đổi máy chủ / Tìm LAN`** rồi bấm **`Tự tìm trong LAN`** để Hội đồng thấy IP & cổng được tự động điền.
3. Chuyển qua lại giữa tab **`Đăng nhập`** và **`Đăng ký tài khoản`** (cho thấy chế độ đăng ký hợp nhất chỉ cần Tên, Email/`@username`, Mật khẩu — không còn chọn vai trò hệ thống).
4. Thực hiện **Đăng nhập** trên Client 1 (tài khoản A) và Client 2 (tài khoản B).
5. Khi vào `MainWorkspaceView`: chỉ vào chấm xanh **`Trực tuyến`** ở cột trái trên cùng và **chấm xanh trên avatar** của tài khoản B ở danh sách hội thoại.

#### 🗣️ Lời thuyết trình mẫu
> *"Đầu tiên, khi mở ứng dụng Client trên một máy trạm bất kỳ trong mạng LAN, máy trạm không cần cấu hình tay địa chỉ máy chủ. Nhấn **Tự tìm trong LAN**, Client phát gói Broadcast qua **UDP cổng 8891** để nhận về IP và đủ bộ cổng dịch vụ của Server.*
>
> *Khi nhấn **Đăng nhập**, mật khẩu được kiểm tra bằng **BCrypt** trên bảng `users` qua REST API **8080** có bộ lọc chống dò mật khẩu `ApiRateLimitServletFilter`. Ngay lúc chuyển vào không gian chính, 2 kênh chạy ngầm đồng thời được thiết lập: kênh **TCP 8888** bắt tay trao đổi khóa **RSA-2048 → AES-256-GCM** cho toàn bộ gói chat, và kênh **UDP 8889** gửi gói tin nhịp tim **91 byte** mỗi 5 giây nên Hội đồng thấy chấm xanh **Trực tuyến** sáng lên theo thời gian thực."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **UI:** `AuthView` (`Đổi máy chủ / Tìm LAN`, `Tự tìm trong LAN`, `Đăng nhập`, `Đăng ký tài khoản`) → `MainWorkspaceView`.
- **Client Services:** `ServerBootstrapManager`, `ServerEndpointConfig`, `PulseApiClient`, `PulseTcpClient`, `UdpHeartbeatClient`, `UdpMulticastClient`.
- **Server & Security:** `PulseLanDiscoveryServer` (`8891/UDP`), `ApiRateLimitServletFilter` (`8080/TCP`), `SecurityCryptoUtils` (`BCrypt`), `RsaKeyManager`, `NonceChallengeManager`, `PulseTcpSocketServer` (`8888/TCP`), `PulseUdpPresenceServer` + `PresencePacket` + `UserPresenceRegistry` (`8889/UDP`).
- **Database:** Bảng `users` (`SQLite WAL`).

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
[1. Tự dò LAN]
AuthView ("Tự tìm trong LAN")
  └─> UDP Broadcast "PULSEDESK_DISCOVER_V1" (:8891) ──> PulseLanDiscoveryServer
  <── Trả về Server IP + các cổng (8080, 8888, 8889, 8890, 1099)

[2. Đăng nhập & Chống brute-force]
AuthView ("Đăng nhập")
  └─> POST :8080/api/auth/login ──> ApiRateLimitServletFilter (vượt ngưỡng -> HTTP 429 Retry-After)
  ──> Controller đối chiếu BCrypt trong bảng users ──> Cấp Bearer Token + Nonce AP 4.0

[3. Bắt tay mã hóa TCP Socket 2 chiều]
PulseTcpClient kết nối TCP :8888 <── Server gửi gói SYSTEM (chứa serverRsaPublicKey 2048-bit)
  └─> Client sinh khóa phiên AES-256 ngẫu nhiên, mã hóa bằng RSA-2048 Public Key
  └─> Gửi EXCHANGE_SESSION_KEY ──> Server giải mã bằng RSA Private Key ──> Trả SESSION_KEY_ACK
  ──> Client gửi AUTH_TOKEN (hoặc REQUEST_NONCE -> AUTH_LOGIN) bọc trong SECURE_PAYLOAD (AES-256-GCM)
  ==> Từ đây 100% gói chat đi & về đều nằm trong SECURE_PAYLOAD (AES-256-GCM)

[4. Trạng thái Online UDP Heartbeat]
UdpHeartbeatClient (mỗi 5s) ──> Đóng gói Binary 91 bytes [Header + Payload + CRC32 (8B) + HMAC-SHA256 (32B)]
  ──> UDP :8889 ──> PresencePacket kiểm tra CRC32 & HMAC (Constant-Time) + sequenceNumber chống Replay
  ──> Cập nhật UserPresenceRegistry (quá 15s không thấy gói -> tự chuyển Offline)
```

---

### MÀN 2: Chat 1-1 thời gian thực, Menu 3 chấm In-Scene Glass, Bộ gõ Telex & Truyền tệp `SHA-256` + `ETag` *(Slide 13)*

#### 🎬 Thao tác Show App
1. Trên **Client 1**, gõ tên hoặc `@username` của **Client 2** ở ô tìm kiếm góc trái trên để mở cuộc trò chuyện 1-1.
2. Cho thấy nút **`VI`** (hoặc bấm phím tắt **`Alt+V`**) để chứng minh bộ gõ tiếng Việt `VietnameseTelexIme` hoạt động mượt trên JavaFX (ngay cả trên Linux IBus/Wayland). Gửi một tin nhắn sang Client 2.
3. Di chuột vào tin nhắn vừa gửi: chỉ vào **thanh tác vụ nổi gọn** bên cạnh tin nhắn, bấm nút **`⋯`** để bung **Menu ngữ cảnh In-Scene Glass** → bấm **`Trả lời`** (gửi phản hồi, rồi bấm vào đoạn trích dẫn trả lời để thấy hiệu ứng **cuộn nhảy tới tin gốc**), bấm tiếp **`Ghim tin nhắn`**, rồi thử **`Sửa`** / **`Thu hồi`**.
4. Bấm icon **kẹp giấy** cạnh khung nhập tin → chọn 1 ảnh hoặc PDF mẫu (< 25 MB) → gửi sang Client 2. Trên Client 2, bấm tải tệp về và mở xem.

#### 🗣️ Lời thuyết trình mẫu
> *"Sau khi bắt tay khóa phiên xong, mọi tin nhắn 1-1 giữa hai máy trạm được gửi tức thời qua **TCP 8888** dưới dạng gói `SECURE_PAYLOAD` mã hóa **AES-256-GCM** — nghĩa là nếu bắt gói tin mạng trên cổng 8888 bằng Wireshark, nội dung chat hoàn toàn bị mã hóa, không thể đọc dạng văn bản thuần.*
>
> *Về trải nghiệm người dùng, đội ngũ đã tối ưu giao diện **Liquid Glass** với thanh tác vụ nổi khi di chuột và menu **`⋯`** kính mờ nằm ngay trong Scene: hỗ trợ **Trả lời** kèm nhảy nhanh về tin gốc, **Chuyển tiếp...**, **Ghim/Bỏ ghim tin nhắn**, **Sửa**, **Thu hồi** và **Lưu vào Trí nhớ AI...**. Ngoài ra, bộ gõ `VietnameseTelexIme` được tích hợp trực tiếp ở tầng JavaFX để gõ tiếng Việt ổn định trên cả Windows lẫn Linux.*
>
> *Riêng tệp đính kèm không đi chung luồng chat để tránh nghẽn tin nhắn, mà đi qua kênh **TCP nhị phân cổng 8890**: cắt từng mảnh **8 KB** (tối đa **25 MB**), băm **SHA-256** đầu–cuối để kiểm tra toàn vẹn và hỗ trợ `HEAD /api/files/{id}` với `ETag` trả mã **`304 Not Modified`** khi máy khách đã có cache."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **UI & IME:** `ChatPaneView` (compact hover action bar, In-Scene Glass 3-dot menu, reply jump-to-original), `VietnameseTelexIme` (`Alt+V`).
- **TCP Chat & File:** `PulseTcpClient` / `PulseTcpSocketServer` (`8888/TCP`, `AES-256-GCM` + `Nonce AP 4.0`), `FileTransferClient` / `PulseFileTransferServer` (`8890/TCP`, `8 KB chunk`, `SHA-256`), `PulseDeskApiController` (`HEAD /api/files/{fileId}`, `ETag` / `304`).
- **Database:** Bảng `conversations`, `messages`, `attachments` (`SQLite WAL`, `WriteLock`).

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
[Luồng A: Tin nhắn & Tác vụ ngữ cảnh (Trả lời / Ghim / Sửa / Thu hồi)]
Client 1 (ChatPaneView)
  ──> Gói JSON hành động (MESSAGE / EDIT / RECALL / PIN) bọc AES-256-GCM
  ──> TCP :8888 (PulseTcpSocketServer) ──> Kiểm tra quyền thành viên & Nonce chống phát lại
  ──> Ghi SQLite WAL (bảng messages, qua WriteLock đảm bảo không xung đột ghi)
  ──> Đóng gói SECURE_PAYLOAD broadcast tức thì tới các thành viên đang Online -> UI Client 2 cập nhật ngay

[Luồng B: Truyền tệp toàn vẹn SHA-256 & Cache HTTP ETag]
Client 1 chọn file (<= 25 MB) ──> Tính SHA-256 cục bộ ──> Mở TCP :8890 (FileTransferClient)
  ──> Gửi Binary Header [fileId + tên + kích thước + SHA-256] + luồng chunk 8 KB
  ──> PulseFileTransferServer ghi tệp tạm .part -> kiểm tra đủ byte & khớp SHA-256 -> chốt tệp + lưu bảng attachments
  ──> (Nếu đứt kết nối giữa chừng: Server tự xóa tệp .part tránh rác ổ đĩa)
Client 2 nhấn tải ──> Gọi HTTP HEAD :8080/api/files/{fileId} kèm ETag
  ├── Khớp cache cục bộ -> Server trả HTTP 304 Not Modified (dùng file sẵn có)
  └── Chưa có/lệch -> Tải từ :8890 và đối chiếu lại SHA-256 trước khi mở
```

---

### MÀN 3: Nhóm chat mã phòng 6 số & Phân quyền cấp nhóm (`OWNER / ADMIN / MEMBER`) *(Slide 14)*

#### 🎬 Thao tác Show App
1. Ở cột trái (`MainWorkspaceView`), bấm nút **Tạo nhóm** (hoặc chuyển tab **`Nhóm`**) → tạo nhóm mới hoặc mở nhóm mẫu đã tạo (chỉ vào chip **Mã phòng 6 số** dưới tiêu đề nhóm — ví dụ bấm để tham gia nhóm bằng mã phòng trên Client khác).
2. Bấm icon **`⋯`** ở góc phải header của đoạn chat nhóm để mở ngăn **`Thông tin nhóm`** bên phải.
3. Trong ngăn `Thông tin nhóm`:
   - Thử đổi **biệt danh thành viên** và xem danh sách thành viên kèm badge vai trò **`OWNER`**, **`ADMIN`**, **`MEMBER`**.
   - Bật tùy chọn **chỉ Quản trị viên được gửi tin nhắn** (`onlyAdminsCanSend`) hoặc **chỉ Quản trị viên sửa thông tin / thêm thành viên**.
   - Chuyển nhanh sang **Client 2** (đang là `MEMBER` thường trong nhóm): chỉ cho Hội đồng thấy **khung soạn tin của Client 2 lập tức bị khóa** (hoặc bị từ chối khi gọi API `403 Forbidden`) nhờ đồng bộ tức thời `GROUP_SYNC`, sau đó mở khóa lại.

#### 🗣️ Lời thuyết trình mẫu
> *"Thay vì chia ứng dụng thành nhiều giao diện cứng nhắc theo vai trò toàn hệ thống, PulseDesk hợp nhất tất cả tài khoản thành `USER` và đưa phân quyền về đúng ngữ cảnh hợp tác thực tế là **từng Nhóm chat**. Mỗi nhóm có **Mã phòng 6 số** để tham gia nhanh và 3 cấp quyền trong bảng `conversation_members`: **`OWNER` (Trưởng nhóm)**, **`ADMIN` (Phó nhóm)** và **`MEMBER` (Thành viên)**.*
>
> *Trong ngăn **Thông tin nhóm**, Trưởng hoặc Phó nhóm có thể đặt biệt danh, tắt thông báo, thăng/giáng cấp thành viên, chuyển quyền trưởng nhóm, giải tán nhóm và bật khóa chính sách như chỉ Quản trị được gửi tin, sửa thông tin hay thêm người. Ngay khi Trưởng nhóm tích chọn khóa gửi tin, Server phát sự kiện `GROUP_SYNC` qua **TCP 8888**, lập tức khóa ô nhập tin bên phía thành viên mà không cần tải lại màn hình."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **UI:** `MainWorkspaceView` (tab `Nhóm`, dialog Tạo/Vào nhóm bằng mã 6 số), `ChatPaneView` (ngăn `Thông tin nhóm`, checkbox `onlyAdminsCanSend`, `onlyAdminsCanEditInfo`, `onlyAdminsCanAddMembers`, quản lý thành viên & biệt danh).
- **Backend & Sync:** `PulseDeskApiController` (kiểm tra quyền nhóm trên Server, trả HTTP `403` nếu `MEMBER` cố vượt quyền), `PulseTcpSocketServer` (`GROUP_SYNC` broadcast AES-256-GCM).
- **Database:** `conversations`, `conversation_members` (`member_role`, `nickname`, `muted`).

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
Client 1 (OWNER) bật "Chỉ quản trị viên được gửi tin" trong Thông tin nhóm
  ──> Gửi yêu cầu cập nhật tới Server (kèm Bearer Token)
  ──> Backend kiểm tra member_role trong bảng conversation_members == OWNER/ADMIN
  ──> Cập nhật cột only_admins_can_send trong SQLite WAL (bảng conversations)
  ──> PulseTcpSocketServer đóng gói sự kiện GROUP_SYNC -> AES-256-GCM -> TCP :8888
  ──> Client 2 (MEMBER) nhận GROUP_SYNC -> ChatPaneView tự khóa ô nhập liệu theo thời gian thực
      (Đồng thời phía Server cũng chặn mọi gói MESSAGE/API từ MEMBER bằng mã 403)
```

---

### MÀN 4: Kiểm duyệt ngôn từ `0ms`, `AI viết lại lịch sự`, Python ML (`:5001`) & Cô lập `Spam (N)` riêng từng user *(Slide 14, 16, 17)*

#### 🎬 Thao tác Show App
1. **Demo Lọc ngôn từ `0ms` & AI viết lại lịch sự:**
   - Tại khung chat của Client 1, gõ một câu có từ thô tục tiếng Việt (hoặc cố ý viết lách như có dấu chấm/ký tự chèn giữa) rồi bấm **Gửi**.
   - Chỉ cho Hội đồng thấy: tin nhắn **bị chặn ngay lập tức (`0ms`) ngay tại Client** không phát tán ra mạng, hiện cảnh báo kèm nút **`AI viết lại lịch sự`**.
   - Bấm **`AI viết lại lịch sự`** → nội dung trong ô nhập lập tức được chuyển hóa thành câu giao tiếp nhã nhặn, chuyên nghiệp → bấm Gửi sang Client 2.
2. **Demo Python ML phát hiện Spam & Cô lập `Spam (N)` theo từng người dùng:**
   - Từ **Client 2**, gửi sang Client 1 một tin nhắn rác mẫu (ví dụ: *"Nạp đầu thưởng 200% chơi tài xỉu nổ hũ nhận code miễn phí tại..."*) hoặc spam lặp liên tiếp.
   - Chỉ sang **Client 1**: cuộc hội thoại đó bị chuyển sang tab **`Spam (N)`** riêng của Client 1; nhấn vào hội thoại trong tab `Spam`, thử bấm nút khôi phục **Bỏ đánh dấu Spam** (Unspam) để đưa về `Tất cả`. Nhấn mạnh việc **cô lập từng người dùng** (người này đánh dấu Spam không làm hỏng danh sách của người khác).

#### 🗣️ Lời thuyết trình mẫu
> *"Ở lớp bảo vệ giao tiếp, PulseDesk áp dụng **Kiểm duyệt 2 tầng** cùng **Cô lập Spam theo từng cá nhân**:*
> *- **Tầng 1 (0ms tại Client — `ClientSafetyFilter`)**: tự động chuẩn hóa chuỗi Unicode, tách dấu và phát hiện cả từ thô tục cố tình viết lách. Tin vi phạm bị chặn ngay lập tức trước khi rời máy trạm, đồng thời cung cấp nút **AI viết lại lịch sự** (gọi `/api/ai/rewrite-polite`) để người dùng sửa câu văn lịch sự chỉ với một lần bấm.*
> *- **Tầng 2 (Server + Python ML `:5001`)**: dịch vụ `ml-service` dùng **`FeatureUnion` (Word 1–2 gram + Char_wb 3–5 gram) + `LogisticRegression`** chạy 3 mô hình: `/predict-spam` (ngưỡng `0.55`, **F1 = 0.9655**, **Recall = 1.0000**), `/predict-toxic` (ngưỡng `0.58`, **F1 = 0.9565**, **Precision = 1.0000**) và `/classify-topic` (5 chủ đề, **Macro F1 = 0.9331**). Điểm đặc biệt là khi phát hiện dấu hiệu xúc phạm, hệ thống ghi bản ghi trạng thái `PENDING` vào bảng **`moderation_reviews`** kèm ghi chú rõ ràng **đây chỉ là dự đoán xác suất để kiểm duyệt viên xem xét**, tránh máy móc khóa oan người dùng. Và khi đánh dấu Spam, dữ liệu lưu theo cặp `(user_id, conversation_id)` trong bảng **`user_spam_conversations`** nên mỗi người dùng có tab **Spam (N)** hoàn toàn độc lập."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **Client:** `ClientSafetyFilter` (0ms normalization/obfuscation detection), `ChatPaneView` (nút `AI viết lại lịch sự`, tab `Spam (N)` & khôi phục).
- **Server & ML:** `MessageModerationService`, `SpamDetectionService`, `MlClassifierClient` (timeout `1500ms`, fallback rule Java nếu tắt ML), `PulseDeskApiController` (`/api/ai/rewrite-polite`, `/api/conversations/{id}/spam`, `/unspam`, `/api/moderation/*`).
- **Python Microservice (`ml-service/`):** `app.py` (`ThreadingHTTPServer :5001`), `model.py` (`TfidfVectorizer` word+char_wb + `LogisticRegression(C=4.0, class_weight="balanced")`), `dataset.py` (110 Spam, 100 Toxic, 180 Topic).
- **Database:** `user_spam_conversations`, `moderation_reviews` (`PENDING` / xác nhận / bỏ qua).

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
[Luồng A: Lọc 0ms & AI viết lại lịch sự]
Người dùng bấm Gửi ──> ClientSafetyFilter (0ms, trước khi chạm socket TCP)
  ├── Vi phạm (kể cả viết lách) ──> Chặn tại chỗ + hiện nút "AI viết lại lịch sự"
  │     └── Bấm nút ──> POST :8080/api/ai/rewrite-polite ──> Gemini (hoặc fallback Java) ──> Điền câu lịch sự vào ô chat
  └── Hợp lệ ──> Đóng gói AES-256-GCM gửi lên TCP :8888

[Luồng B: Server + Python ML (:5001) -> Cô lập Spam & Hàng đợi kiểm duyệt]
Server nhận tin nhắn ──> MlClassifierClient gọi nội bộ http://127.0.0.1:5001 (timeout 1500ms; lỗi -> fallback Java rule)
  ├── POST /predict-spam (prob >= 0.55) hoặc SpamDetectionService phát hiện flood
  │     └── Ghi bảng user_spam_conversations (cô lập riêng từng user_id) ──> Đồng bộ sang tab "Spam (N)"
  ├── POST /predict-toxic (prob >= 0.58)
  │     └── Ghi bản ghi vào bảng moderation_reviews (source = ML_TFIDF/RULE, status = PENDING, kèm disclaimer xác suất)
  └── POST /classify-topic ──> Gắn nhãn 1 trong 5 chủ đề CSKH (Bảo hành & Kỹ thuật, Giao nhận, Hóa đơn VAT, Khiếu nại, Tư vấn chung)
```

---

### MÀN 5: Trợ lý AI RAG, `AI Orb`, `@AI`, **Tri thức phân tầng 4 cấp** & **Hồ sơ thói quen tự học** *(Slide 13, 15)*

#### 🎬 Thao tác Show App
1. **Trong giao diện Chat:**
   - Chỉ vào thanh **`Đề xuất theo Trí nhớ AI`** ngay phía trên ô nhập tin (bấm **`Chèn`** để đưa gợi ý vào ô chat, hoặc bấm **`Yêu cầu AI`** để xin gợi ý mới).
   - Bấm nút **`Trợ lý AI`** ở góc phải header của cuộc trò chuyện để mở **Chatbox AI** ngay bên cạnh đoạn chat (hoặc bấm nút cầu tím **`AI Orb`** ở góc dưới phải / phím tắt **`Alt+A`** để chuyển sang tab **`AI`** toàn màn hình).
   - Thử gõ **`@AI tóm tắt giúp mình câu hỏi bảo hành`** ngay trong nhóm chat để tất cả thành viên cùng thấy phản hồi công khai của AI.
   - Mở menu **`⋯`** trên một tin nhắn hữu ích → chọn **`Lưu vào Trí nhớ AI...`** (hoặc chuyển sang tab **`Tri thức`** ở Floating Dock).
2. **Tại tab `Tri thức` (`KnowledgeHubView` — 6 tab):**
   - Lần lượt chỉ vào **6 tab**: **`Của tôi & Thói quen`**, **`Theo nhóm chat`**, **`Đang hoạt động`**, **`Chờ duyệt`**, **`Tài liệu chuẩn`**, **`Hiệu quả & Lỗ hổng`**.
   - Bấm **`+ Dạy AI mới`** → nhập thử câu hỏi chứa **SĐT / email / mã đơn** (ví dụ `0912345678`, `test@gmail.com`, `DH2026`), bấm **`AI Chuẩn hóa`** → chỉ cho Hội đồng thấy hệ thống **tự động ẩn danh** thành `<SĐT>`, `<EMAIL>`, `<MÃ_ĐƠN>`, cho phép chọn **4 tầng phạm vi** (`PERSONAL` / `GROUP` / `INTERNAL_ONLY` / `PUBLIC_CUSTOMER`) và **`Mô phỏng trả lời`** trước khi lưu.
   - Quay lại tab **`Của tôi & Thói quen`**: chỉ vào thẻ **`Hồ sơ thói quen tự học (chỉ riêng bạn)`** — cho thấy số tin đã học, khung giờ hoạt động chính, **`Xưng hô quen thuộc`**, **`Chủ đề bạn hay hỏi / tư vấn`**, **`Câu mẫu / cụm từ bạn hay dùng (đã ẩn danh PII)`** cùng nút **`Chèn`**, nút xóa **`×`** từng mục và checkbox **`Bật tự động học thói quen`** / **`Xóa toàn bộ`**.

#### 🗣️ Lời thuyết trình mẫu
> *"Điểm nhấn AI của PulseDesk là sự kết hợp giữa **RAG có trích dẫn nguồn** và **bảo mật dữ liệu phân tầng 4 cấp**, thay vì gửi toàn bộ lịch sử chat bừa bãi lên LLM:*
> *- Trong lúc chat, người dùng có **3 điểm chạm AI liền mạch**: thanh **Đề xuất theo Trí nhớ AI**, **Chatbox Trợ lý AI** mở ngay cạnh hội thoại (hoặc **AI Orb `Alt+A`**), và lệnh **`@AI`** trả lời công khai trong nhóm.*
> *- Tại **Trung tâm Tri thức AI**, mọi kinh nghiệm trước khi lưu vào bảng `consultation_memories` đều đi qua `PiiRedactor` tự động che SĐT, email, CCCD, mã đơn thành `<SĐT>`, `<EMAIL>`, `<MÃ_ĐƠN>`. Kiến trúc mới chia **4 tầng cô lập cứng** trong `OrgKnowledgeInheritanceService`: **Cá nhân (`PERSONAL`)** — chỉ mình chủ sở hữu thấy; **Nhóm chat (`GROUP`)** — gắn `target_conversation_id`, người ngoài nhóm không bao giờ đọc lọt; **Nội bộ (`INTERNAL_ONLY`)**; và **Công khai (`PUBLIC_CUSTOMER`)**.*
> *- Đặc biệt, ở tab **Của tôi & Thói quen**, dịch vụ **`UserHabitLearningService`** tự học xưng hô quen thuộc, chủ đề hay quan tâm, câu mẫu hay dùng và khung giờ hoạt động `0–23h` lưu vào bảng **`user_habit_profiles`** **hoàn toàn bằng thống kê cục bộ phía Server — 0 lần gọi LLM, không tốn token**. Người dùng toàn quyền bật/tắt việc học, xóa từng thói quen hoặc **Xóa toàn bộ** bất kỳ lúc nào."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **Client:** `AiAssistantView`, `ChatPaneView` (`Đề xuất theo Trí nhớ AI`, `Chatbox AI`, `@AI`), `MainWorkspaceView` (`AI Orb` `Alt+A`, dock `AI` & `Tri thức`), `KnowledgeHubView` (6 tabs).
- **Server AI & RAG:** `SecureAiRagEngine`, `GeminiAiService` (Google Gemini API + `gemini-embedding-001` khi có key), `VietnameseSemanticScorer` (tính tương đồng ngữ nghĩa tiếng Việt offline fallback), `PiiRedactor`, `OrgKnowledgeInheritanceService` (4-tier scope filtering), `UserHabitLearningService` (lightweight statistical habit profiler, 0 LLM calls).
- **Database:** `consultation_memories` (`scope`, `owner_user_id`, `target_conversation_id`, `pii_redacted`), `user_habit_profiles`, `knowledge_base`, `chatbot_query_logs`.

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
[Luồng A: RAG 4 tầng & Ẩn danh PII]
Người dùng hỏi AI (Chatbox AI / @AI / Tab AI)
  ──> PiiRedactor che dữ liệu nhạy cảm trong câu hỏi nếu cần
  ──> OrgKnowledgeInheritanceService lọc tri thức theo đúng quyền ngữ cảnh:
        PERSONAL (owner_user_id == me) + GROUP (target_conversation_id == nhóm hiện tại)
        + INTERNAL_ONLY + PUBLIC_CUSTOMER (cộng bảng knowledge_base)
  ──> UserHabitLearningService nạp PersonalizationHint nhẹ (xưng hô, chủ đề quen)
  ──> SecureAiRagEngine truy hồi ngữ nghĩa:
        ├── Có GEMINI_API_KEY & mạng -> Gọi Google Gemini API kèm ngữ cảnh chuẩn + trích dẫn
        └── Offline / không key -> VietnameseSemanticScorer trả lời từ tri thức nội bộ + trích dẫn & RSA signature
  ──> Ghi thống kê vào chatbot_query_logs (phục vụ tab "Hiệu quả & Lỗ hổng")

[Luồng B: Học thói quen cá nhân (0 LLM calls)]
Mỗi tin nhắn hợp lệ của user ──> UserHabitLearningService.recordMessageAsync(userId, text)
  ──> Kiểm tra cờ learning_enabled (nếu tắt -> bỏ qua ngay)
  ──> PiiRedactor ẩn danh PII trước ──> Thống kê tần suất xưng hô, từ khóa chủ đề, cụm từ hay dùng, giờ gửi (0..23)
  ──> Lưu bảng user_habit_profiles (chỉ riêng userId đó đọc/sửa/xóa qua GET/POST /api/habits/me*)
```

---

### MÀN 6: Giao diện Liquid Glass (3 tab `Cài đặt`), Demo trực tiếp **Java RMI over SSL/TLS (`1099`)** & **UDP Multicast (`8892`)** *(Slide 16)*

#### 🎬 Thao tác Show App
1. Trên Floating Dock, bấm **`Cài đặt`** (`SettingsView`) — giới thiệu gọn **3 tab thống nhất**:
   - Tab **`Tài khoản & Bảo mật`**: sửa họ tên/`@username`, đổi mật khẩu, xem Chính sách & Hướng dẫn, Đăng xuất.
   - Tab **`Giao diện & Tin nhắn`**: bấm thử đổi **1–2 chủ đề cực quang Sáng/Tối** (6 Aurora themes), kéo thanh **Cỡ chữ giao diện** (`80%–140%` hoặc thử `Ctrl +`/`Ctrl 0`) để cho thấy hiệu ứng Liquid Glass co giãn mượt toàn màn hình.
2. Chuyển sang tab **`Kết nối & Máy chủ`** (đây là điểm "ăn tiền" nhất phần mạng):
   - Chỉ vào **5 thẻ sức khỏe thời gian thực** ở trên cùng: `Máy chủ chính`, `Kênh nhắn tin TCP`, `CSDL SQLite`, `Dịch vụ phân loại ML`, `Java RMI-SSL`.
   - Kéo xuống thẻ **`Kiểm thử dịch vụ từ xa Java RMI over SSL/TLS (1099)`** → nhập từ khóa (ví dụ `bảo hành` hoặc `hóa đơn`) → bấm nút **`Kiểm thử RMI-SSL ngay`**.
   - Đọc kết quả hiện trực tiếp ngay dưới nút: **banner Server**, **độ trễ bắt tay TLS (`ms`)**, **xác nhận phiên**, **số tài liệu SQLite truy vấn được qua RMI** và **dòng audit log đã ghi**.

#### 🗣️ Lời thuyết trình mẫu
> *"Tại màn hình **Cài đặt** hợp nhất 3 tab, nhóm áp dụng giao diện **Liquid Glass** với 6 nền cực quang Sáng/Tối, tùy chỉnh hình nền và phóng to/thu nhỏ toàn bộ UI từ `80%` đến `140%`.*
>
> *Đặc biệt ở tab **Kết nối & Máy chủ**, bên cạnh 5 thẻ giám sát sức khỏe hệ thống, nhóm tích hợp công cụ **Kiểm thử trực tiếp Java RMI over SSL/TLS trên cổng 1099** để trình diễn chuẩn Chương 10 lập trình mạng Java. Khi bấm **Kiểm thử RMI-SSL ngay**, Client dùng module dùng chung `:rmi-api` và keystore `pulsedesk-rmi.p12` để mở kết nối **SSLSocketFactory**, gọi tuần tự cả 3 Remote Object trên Server: `SecurityAuthRemoteService`, `KnowledgeBaseRemoteService` truy vấn thẳng vào SQLite WAL và `SecurityAuditRemoteService` ghi nhật ký chẩn đoán `RMI_CLIENT_DIAGNOSTIC` — tất cả hiển thị rõ độ trễ bắt tay TLS tính bằng mili-giây ngay trên màn hình."*
>
> *(Nói thêm về UDP Multicast 8892):* *"Song song đó, Server còn vận hành kênh **UDP Multicast cổng 8892** trên dải IP lớp D `239.255.10.1–3` ký **HMAC-SHA256** qua `/api/multicast/announce` để phát thông báo khẩn một lần tới toàn bộ máy trạm LAN lắng nghe mà không tốn băng thông gửi lặp từng TCP connection."*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **UI & Theme:** `SettingsView` (3 tabs, `GlassThemeManager`, `GlassTheme` — 6 themes + UI scale + wallpaper).
- **Java RMI-SSL (`1099/TCP`):** Module `:rmi-api` (`SecurityAuthRemoteService`, `KnowledgeBaseRemoteService`, `SecurityAuditRemoteService`, `RmiSslManager`, `PulseRmiSslClientSocketFactory`), Server (`PulseRmiServerRegistry`, 3 `*RemoteServiceImpl`, `pulsedesk-rmi.p12`), Client (`PulseRmiClient`).
- **UDP Multicast (`8892/UDP`):** `PulseMulticastAnnouncementService` (IP lớp D `239.255.10.1-3`, TTL=2, HMAC-SHA256), `UdpMulticastClient`.

#### 🔄 Luồng xử lý kỹ thuật chi tiết
```text
[Java RMI over SSL/TLS (:1099)]
Client bấm "Kiểm thử RMI-SSL ngay" (từ khóa: "bảo hành")
  ──> PulseRmiClient cấu hình RmiSslManager (nạp pulsedesk-rmi.p12 TrustStore/KeyStore)
  ──> LocateRegistry.getRegistry(host, 1099, PulseRmiSslClientSocketFactory) ──> Bắt tay SSL/TLS
  ──> Lookup từ xa qua JRMP/TLS trên PulseRmiServerRegistry:
        1. SecurityAuthRemoteService.validateToken(...) ──> xác thực phiên
        2. KnowledgeBaseRemoteService.search("bảo hành") ──> truy vấn SQLite WAL (knowledge_base)
        3. SecurityAuditRemoteService.record(...) ──> ghi nhật ký RMI_CLIENT_DIAGNOSTIC
  <── Trả kết quả + đo latency TLS (ms) + hiển thị ngay lên thẻ Kiểm thử RMI-SSL

[UDP Multicast LAN (:8892)]
Server POST :8080/api/multicast/announce ──> Đóng gói (<= 1350B) + ký HMAC-SHA256
  ──> MulticastSocket gửi tới 239.255.10.1/2/3:8892 ──> UdpMulticastClient kiểm HMAC & bật banner
```

---

### MÀN 7: Ký số PDF `SHA256withRSA`, Kết quả thực nghiệm ML (`5001`), 119 kiểm thử tự động & Kết luận *(Slide 17 – 19)*

#### 🎬 Thao tác Show App / Chuyển Slide
1. Chuyển sang **Slide 17** (và **Slide 18–19**) để chốt phần đánh giá kỹ thuật & số liệu kiểm chứng.
2. *(Nếu Hội đồng muốn xem trực tiếp kiểm thử tự động trên terminal)*: chạy nhanh lệnh `python3 -m unittest discover -s ml-service -v` (mất ~1–2 giây) hoặc cho xem kết quả chạy `./gradlew :server:test :test --console=plain`.

#### 🗣️ Lời thuyết trình mẫu
> *"Cuối cùng trên Slide 17, nhóm tổng hợp 3 mảng bảo mật & kiểm chứng định lượng của hệ thống:*
>
> *1. **Mô hình Machine Learning (`ml-service`, Python + scikit-learn)**: sử dụng pipeline `FeatureUnion` kết hợp Word n-gram (1–2) và Character n-gram (3–5) với `LogisticRegression (class_weight="balanced")` trên bộ dữ liệu tiếng Việt đã khử trùng lặp:*
> - ***Phát hiện Spam (`/predict-spam`, 110 mẫu, ngưỡng `0.55`)**: **Precision = 0.9333**, **Recall = 1.0000**, **F1 = 0.9655** — bắt 100% mẫu spam trong tập kiểm thử.*
> - ***Phát hiện Ngôn từ xúc phạm (`/predict-toxic`, 100 mẫu, ngưỡng `0.58`)**: **Precision = 1.0000**, **Recall = 0.9167**, **F1 = 0.9565** — ưu tiên độ chính xác tuyệt đối để hạn chế báo nhầm người dùng, đồng thời đưa vào bảng `moderation_reviews` ở trạng thái `PENDING` như công cụ hỗ trợ ra quyết định.*
> - ***Phân loại chủ đề CSKH (`/classify-topic`, 180 mẫu, 5 chủ đề)**: **Macro F1 = 0.9331**.*
>
> *2. **Chữ ký số Hóa đơn PDF `SHA256withRSA` (`RSA-2048`)**: API tạo hóa đơn PDF 1.4 phía Server (`/api/invoices/*`, bảng `invoice_requests`) ký bằng khóa riêng RSA-2048 (`digital_signature`, `signer_key_fingerprint`), giúp Client đối soát bằng khóa công khai ở `/api/security/public-key` và thuật toán `ClientDigitalSignatureVerifier` để chống giả mạo hay sửa đổi file sau khi xuất.*
>
> *3. **Kiểm thử tự động toàn diện**: Tổng cộng **119 bài kiểm thử** — gồm **114 JUnit 5 `@Test`** phủ từ Backend SQLite WAL, TCP `AES-256-GCM`, Nonce chống Replay, UDP `CRC32+HMAC`, UDP Multicast, File `SHA-256` & `HTTP HEAD/ETag`, Servlet Rate-Limit, RMI-SSL, kiểm duyệt ML, Tri thức 4 tầng & Học thói quen (`ScopedKnowledgeAndHabitTest`), tới Client verifier — cùng **5 Python `unittest`** cho `ml-service`.*
>
> *Tóm lại (Slide 18), PulseDesk đã đáp ứng đầy đủ bài toán giao tiếp nội bộ & CSKH an toàn cho SME với kiến trúc desktop JavaFX nhẹ máy, truyền thông đa giao thức chuẩn bảo mật và AI thực dụng. Nhóm xin cảm ơn Quý thầy cô và rất mong nhận được câu hỏi góp ý từ Hội đồng ạ!"*

#### 🛠️ Công nghệ & Thành phần sử dụng
- **Chữ ký số & Hóa đơn PDF:** `RsaKeyManager`, `PulseDeskApiController` (`/api/invoices/*`, `/api/security/public-key`, `/api/invoices/{requestId}/verify-signature`), `ClientDigitalSignatureVerifier`, bảng `invoice_requests` (`digital_signature`, `signer_key_fingerprint`).
- **ML Pipeline & Metrics:** `ml-service/model.py`, `ml-service/dataset.py`, `ml-service/test_ml_service.py` (5 unit tests).
- **Java Test Suites:** 114 JUnit 5 `@Test` trong `:server:test` & `:test` (nổi bật: `PulseRmiSslIntegrationTest`, `ApiRateLimitServletFilterTest`, `InvoiceDigitalSignatureAndHeadTest`, `PulseMulticastAnnouncementServiceTest`, `ClientDigitalSignatureVerifierTest`, `ModerationReviewWorkflowTest`, `ScopedKnowledgeAndHabitTest`).

---

## Phần 3 — Bộ 10 câu hỏi phản biện Hội đồng & Gợi ý trả lời nhanh

### 1. *Nếu thầy dùng Wireshark bắt gói tin TCP cổng `8888` khi hai máy đang chat, thầy có đọc được nội dung tin nhắn không?*
> **Trả lời:** **Không đọc được ạ.** Khi mới mở socket TCP 8888, Server chỉ gửi công khai `serverRsaPublicKey` (`RSA-2048`) trong gói `SYSTEM`. Ngay sau đó `PulseTcpClient` tự sinh khóa phiên ngẫu nhiên `AES-256`, mã hóa khóa phiên này bằng RSA-2048 gửi qua gói `EXCHANGE_SESSION_KEY`. Khi Server xác nhận `SESSION_KEY_ACK`, toàn bộ gói tin nhắn đi và về đều được bọc trong `SECURE_PAYLOAD` mã hóa **AES-256-GCM** kèm Nonce chống phát lại, nên Wireshark trên cổng `8888` chỉ thấy ciphertext đã mã hóa Base64/JSON.

### 2. *Vì sao hệ thống trước dùng MongoDB mà bản chính thức lại chuyển sang SQLite WAL phía Server?*
> **Trả lời:** Với bài toán triển khai nội bộ/LAN cho doanh nghiệp SME, MongoDB đòi hỏi cài thêm dịch vụ DB ngoài hoặc phụ thuộc mạng Internet (MongoDB Atlas). Khi tập trung CSDL về **SQLite 3 chế độ WAL** ngay trong Server Spring Boot:
> - Chỉ cần copy/chạy một file `pulsedesk_server.db` duy nhất, không cần cài thêm DB engine phụ.
> - Chế độ `journal_mode=WAL` cho phép **nhiều luồng đọc đồng thời không khóa ghi**, kết hợp `busy_timeout=5000ms`, `foreign_keys=ON` và `WriteLock` tuần tự hóa mọi lệnh ghi để không gặp lỗi khóa file (`SQLITE_BUSY`).
> - Máy trạm hoàn toàn **không có SQLite cục bộ**, mọi dữ liệu đồng bộ tập trung trên Server.

### 3. *Tại sao cùng một ứng dụng chat lại tách ra tận 8 cổng mạng khác nhau (`8080, 8888, 8889, 8890, 8891, 8892, 1099, 5001`)? Sao không gộp hết vào HTTP 8080?*
> **Trả lời:** Mỗi giao thức được chọn đúng thế mạnh theo đặc thù lưu lượng mạng (đây cũng là trọng tâm học phần Lập trình mạng):
> - **`8080` (HTTP REST):** phù hợp đăng nhập, truy vấn lịch sử, tải tri thức, caching `HEAD`/`ETag` (`304`) và dễ bảo vệ bằng `ApiRateLimitServletFilter`.
> - **`8888` (TCP Socket persistent):** push tin nhắn và `GROUP_SYNC` hai chiều tức thời độ trễ thấp, không phải polling HTTP.
> - **`8890` (TCP Binary File):** tách riêng luồng truyền file chunk **8 KB** (tối đa 25 MB) + SHA-256 để gửi file nặng không làm nghẽn luồng chat `8888`.
> - **`8889` (UDP Heartbeat):** gói **91 byte** mỗi 5s không tốn chi phí thiết lập phiên TCP, phát hiện rớt mạng sau 15s, có `CRC32` + `HMAC-SHA256` chống giả mạo.
> - **`8891` (UDP Broadcast) & `8892` (UDP Multicast):** tự dò tìm Server trong LAN và phát thông báo khẩn một-tới-nhiều cực nhẹ qua IP lớp D `239.255.10.1-3`.
> - **`1099` (Java RMI over SSL/TLS):** đáp ứng mô hình gọi phương thức từ xa thuần Java có mã hóa TLS theo chuẩn Chương 10.
> - **`5001` (Loopback Server):** cách ly Python `scikit-learn` thành microservice độc lập, chết hoặc tắt không làm sập Server Java.

### 4. *Mô hình ML nhận diện tin nhắn xúc phạm hoặc Spam có thể đoán sai (False Positive). Hệ thống xử lý thế nào?*
> **Trả lời:** Nhóm xử lý theo 3 lớp tránh khóa oan:
> 1. Với mô hình `/predict-toxic`, nhóm ưu tiên **Precision = 1.0000** ở ngưỡng `0.58` để giảm tối đa báo nhầm câu phàn nàn lịch sự thành xúc phạm.
> 2. Mọi kết quả từ ML đều đi kèm `disclaimer` khẳng định **chỉ là dự đoán xác suất**, ghi vào bảng `moderation_reviews` trạng thái **`PENDING`** để con người xác nhận hoặc bác bỏ.
> 3. Với Spam, kết quả chỉ tách hội thoại vào bảng cô lập riêng của từng user (`user_spam_conversations` → tab **`Spam (N)`**) chứ **không xóa tin hay khóa tài khoản**; người dùng có thể bấm **Bỏ đánh dấu Spam** bất kỳ lúc nào.

### 5. *Nếu tắt dịch vụ Python ML (`5001`) hoặc ngắt Internet (mất Google Gemini API), ứng dụng có bị lỗi không?*
> **Trả lời:** **Vẫn chạy bình thường ạ.** Nhóm thiết kế cơ chế **Graceful Degradation (Fallback)**:
> - Nếu `ml-service` tắt hoặc quá timeout `1500ms`, `MlClassifierClient` tự trả về kết quả từ bộ luật Java (`SpamDetectionService` và `MessageModerationService`).
> - Nếu không có `GEMINI_API_KEY` hoặc mất mạng, `SecureAiRagEngine` tự chuyển sang bộ chấm điểm ngữ nghĩa tiếng Việt cục bộ (`VietnameseSemanticScorer`) đọc trực tiếp từ SQLite WAL và vẫn trả về câu trả lời có trích dẫn nguồn cùng gợi ý viết lại lịch sự.

### 6. *Tại sao nhóm lại bỏ phân quyền 3 vai trò hệ thống (`Admin / Staff / Customer`) như trước mà gộp thành `USER`?*
> **Trả lời:** Trong thực tế SME hoặc nhóm làm việc nội bộ, một nhân sự vừa có thể là nhân viên hỗ trợ ở nhóm này, vừa là thành viên bình thường ở nhóm khác, không cần 3 bộ giao diện khác nhau gây phức tạp thao tác. Việc hợp nhất tài khoản thành `USER` giúp **một bộ giao diện duy nhất (4 tab `Chat | AI | Tri thức | Cài đặt`)**, đồng thời đưa quyền quản trị (`OWNER / ADMIN / MEMBER`) về đúng từng **Nhóm chat**, còn tính năng tri thức cũng được phân quyền tinh hơn theo **4 tầng phạm vi** (`PERSONAL`, `GROUP`, `INTERNAL_ONLY`, `PUBLIC_CUSTOMER`).

### 7. *Hồ sơ thói quen tự học (`user_habit_profiles`) hoạt động ra sao? Có làm lộ bí mật tin nhắn hay tốn tiền gọi API AI mỗi lần chat không?*
> **Trả lời:** **Không tốn tiền API LLM và không lộ chéo giữa các user.** `UserHabitLearningService` chạy hoàn toàn bằng thống kê nhẹ trên Server Java (**0 lần gọi LLM**): trước khi đếm tần suất từ khóa chủ đề, cách xưng hô và câu mẫu, văn bản đã đi qua `PiiRedactor` để che hết SĐT/email/mã đơn. Hồ sơ khóa theo `owner_user_id` của từng người, người dùng có thể tắt **`Bật tự động học thói quen`**, xóa từng mục hoặc **`Xóa toàn bộ`** bất cứ lúc nào.

### 8. *Làm sao đảm bảo tri thức của Nhóm A (`GROUP`) hoặc Cá nhân (`PERSONAL`) không bị AI lấy ra trả lời cho người ở Nhóm B?*
> **Trả lời:** Trong bảng `consultation_memories`, mỗi bản ghi có cặp khóa phạm vi `scope`, `owner_user_id` và `target_conversation_id`. Lớp `OrgKnowledgeInheritanceService` lọc cứng điều kiện truy vấn ngay tại Server trước khi ghép prompt đưa vào `SecureAiRagEngine`: `PERSONAL` chỉ khớp đúng `owner_user_id == currentUserId`, còn `GROUP` bắt buộc khớp `target_conversation_id == currentGroupId` (và user phải nằm trong bảng `conversation_members` của nhóm đó). Cơ chế này đã được kiểm chứng bằng unit test tự động trong `ScopedKnowledgeAndHabitTest`.

### 9. *Khi triển khai Java RMI over SSL/TLS (`1099`) sang nhiều máy trong LAN, có lưu ý kỹ thuật gì?*
> **Trả lời:** Mặc định Java RMI thường gắn địa chỉ `127.0.0.1` vào stub từ xa nên máy trạm khác trong LAN gọi sang sẽ báo `Connection refused to host: 127.0.0.1`. Do đó ở `.env` phía Server nhóm bổ sung biến **`RMI_HOSTNAME=<IP_LAN_CUA_SERVER>`** để `PulseRmiServerRegistry` gán đúng IP LAN cho stub, đồng thời hai bên dùng chung keystore `pulsedesk-rmi.p12` qua `RmiSslManager` và `PulseRmiSslClientSocketFactory`.

### 10. *Việc đóng gói bằng `jpackage` mang lại lợi ích gì khi bàn giao cho doanh nghiệp SME?*
> **Trả lời:** Doanh nghiệp SME không cần cài sẵn JDK hay biết chạy lệnh Gradle trên từng máy nhân viên. Script `package-linux.sh` / `package-windows.bat` dùng `jpackage` đóng gói **JavaFX Client + JRE 17 thu gọn** thành app chạy độc lập (`.rpm` / app-image hoặc `.exe`), hoàn toàn không kèm mã nguồn Server hay DB. Nhân viên chỉ mở app lên, tự dò Server LAN qua UDP `8891` (hoặc nhập IP Server một lần lưu vào `~/.pulsedesk/`) là làm việc được ngay.
