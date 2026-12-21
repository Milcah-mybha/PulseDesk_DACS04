# Bản thảo Thuyết trình Song ngữ (Anh đơn giản + Việt) — Mở App Chỉ Từng Chức Năng PulseDesk SME

> **Mục tiêu:** Dùng khi **mở app trực tiếp trên màn hình** (đã cài từ `jpackage` hoặc chạy Client), vừa **chỉ tay / bấm vào từng chức năng**, vừa đọc giới thiệu bằng **tiếng Anh đơn giản (A2–B1)** + **tiếng Việt**, bắt đầu từ **Server đặt trên máy Linux chạy ở nhà**.  
> **Đồng bộ mã nguồn:** Nhánh `main` (tài khoản hợp nhất `USER`, phân quyền theo Nhóm `OWNER/ADMIN/MEMBER`, Tri thức 4 tầng, Hồ sơ thói quen cá nhân, 12 bảng SQLite WAL, 8 cổng dịch vụ).

---

## Mẹo trình bày & 5 câu nối chuyển cảnh siêu dễ nhớ

- **Nói chậm, ngắt sau mỗi câu ngắn** — mỗi câu tiếng Anh chỉ 8–15 từ, dùng từ quen thuộc (`runs on`, `connects to`, `sends`, `checks`, `encrypts`, `saves in`, `blocks`, `shows`).
- **Mắt và chuột đi trước lời nói 1 giây:** chỉ vào nút/vùng trên app rồi mới đọc câu tiếng Anh tương ứng.
- **5 câu nối giúp chuyển màn mượt mà:**
  1. *"First, let's look at how our server works."* (Đầu tiên, em xin nói về cách máy chủ hoạt động.)
  2. *"Now let me open the app and log in."* (Bây giờ em mở app và đăng nhập.)
  3. *"Next, I will show you how chat and files work."* (Tiếp theo, em sẽ chỉ cách nhắn tin và gửi tệp.)
  4. *"Now let's move to security and AI features."* (Giờ mình sang phần bảo mật và AI.)
  5. *"Finally, let me test RMI over SSL right inside the app."* (Cuối cùng, em bấm kiểm thử trực tiếp RMI qua SSL ngay trong app.)

---

## Bước 0 — Bắt đầu từ Server đặt ở máy Linux chạy ở nhà *(Chưa bấm vào app / Mở terminal hoặc chỉ sơ đồ)*

### 👆 Chỉ / Bấm trên màn hình (Action)
- Mở terminal SSH / ảnh trạng thái máy **Linux ở nhà** (hoặc nói trực tiếp trong lúc mở cửa sổ ứng dụng PulseDesk vừa đóng gói `jpackage`).

### 🇬🇧 English (Đọc trực tiếp — ngắn, dễ phát âm)
> "Good morning, teachers. Today we present **PulseDesk SME**, a desktop chat and support app for small businesses.  
> Before I click the app, let's look at our backend.  
> Our server runs 24/7 on a **Linux machine at home**.  
> On that Linux server, we run three things together: a **Spring Boot** backend, a small **Python AI** service, and one central **SQLite** database with 12 tables.  
> This laptop only runs the light **JavaFX** client app. It has no local database inside. All data stays safely on the home Linux server."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Em chào quý thầy cô. Hôm nay nhóm xin giới thiệu **PulseDesk SME**, ứng dụng chat và hỗ trợ khách hàng cho doanh nghiệp vừa và nhỏ.  
> Trước khi bấm vào app, em xin nói nhanh về phần máy chủ.  
> Máy chủ của nhóm chạy cố định trên **máy Linux ở nhà**.  
> Trên máy Linux đó có 3 phần: máy chủ **Spring Boot**, dịch vụ **Python AI** nhỏ, và một cơ sở dữ liệu **SQLite** tập trung gồm 12 bảng.  
> Máy tính trước mặt chỉ chạy phần **JavaFX Client** gọn nhẹ, hoàn toàn không lưu database trên máy khách. Mọi dữ liệu đều nằm an toàn trên máy chủ Linux ở nhà."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Linux Home Server:** `./run-server.sh` (**Java 17 + Spring Boot 3.2.5**, lắng nghe `0.0.0.0`) + `./run-ml.sh` (**Python 3 `ThreadingHTTPServer` + `scikit-learn`** tại `127.0.0.1:5001`).
- **Database tập trung (`pulsedesk_server.db`):** **SQLite 3 WAL** (`journal_mode=WAL`, `foreign_keys=ON`, `busy_timeout=5000ms`, khóa ghi `WriteLock`), **12 bảng** (`users`, `conversations`, `conversation_members`, `user_spam_conversations`, `messages`, `attachments`, `consultation_memories`, `user_habit_profiles`, `knowledge_base`, `chatbot_query_logs`, `invoice_requests`, `moderation_reviews`).
- **Đóng gói Client:** `package-linux.sh` / `package-windows.bat` dùng `jpackage` (chỉ gồm JavaFX 17.0.12 + JRE gọn, gắn sẵn IP máy chủ hoặc tự dò LAN).

---

## Bước 1 — Màn hình Đăng nhập & Kết nối tới Linux Server (`AuthView`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Chỉ vào dòng trạng thái máy chủ trên màn hình Đăng nhập.
2. Bấm **`Đổi máy chủ / Tìm LAN`** → chỉ nút **`Tự tìm trong LAN`** (giải thích có thể nhập IP máy Linux ở nhà hoặc tự quét LAN).
3. Chỉ tab **`Đăng nhập`** và **`Đăng ký tài khoản`** (tài khoản `USER` hợp nhất).
4. Đăng nhập trên **Client 1** và **Client 2**.

### 🇬🇧 English (Đọc trực tiếp)
> "Now let's look at the **Login** screen.  
> The app builds with **JavaFX** and our **Liquid Glass** design.  
> If we use it in the same Wi-Fi, the client finds the server automatically using **UDP broadcast** on port **8891**. Or we can enter the Linux server IP right here under **Đổi máy chủ**.  
> Every user logs in with one unified account type — **USER** — by email or `@username`.  
> When I click **Login**, the app checks my password using **BCrypt** on **HTTP port 8080**. A rate-limit filter blocks password guessing attacks with **HTTP 429**.  
> Right after login, the app opens a secure **TCP chat channel** on port **8888**."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Giờ mình nhìn vào màn hình **Đăng nhập**.  
> Giao diện làm bằng **JavaFX** theo phong cách kính mờ **Liquid Glass**.  
> Nếu cùng mạng Wi-Fi/LAN, app tự tìm máy chủ qua gói **UDP broadcast** cổng **8891**, hoặc mình nhập tay IP máy Linux ở nút **Đổi máy chủ**.  
> Mọi người dùng chỉ cần một loại tài khoản **USER** thống nhất, đăng nhập bằng email hoặc `@username`.  
> Khi em bấm **Đăng nhập**, server kiểm tra mật khẩu bằng **BCrypt** qua **HTTP cổng 8080**, có bộ lọc chặn dò mật khẩu trả mã **HTTP 429**.  
> Ngay sau khi vào trong, app mở sẵn kênh **TCP chat** bảo mật ở cổng **8888**."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Tự dò LAN (`8891/UDP`):** `ServerBootstrapManager` phát `PULSEDESK_DISCOVER_V1` → `PulseLanDiscoveryServer` trả về IP + bộ cổng (hoặc đọc cấu hình đã nhúng lúc `jpackage` / `~/.pulsedesk/`).
- **Đăng nhập (`8080/TCP`):** `POST /api/auth/login` → `ApiRateLimitServletFilter` → kiểm tra `BCrypt` ở bảng `users` → cấp Bearer Token + `Nonce AP 4.0`.
- **Bắt tay mã hóa 2 chiều (`8888/TCP`):** Server gửi `SYSTEM` (`serverRsaPublicKey` **RSA-2048**) → Client sinh khóa phiên **AES-256** gửi `EXCHANGE_SESSION_KEY` → nhận `SESSION_KEY_ACK` → toàn bộ gói chat đi & về bọc trong `SECURE_PAYLOAD` (**AES-256-GCM**).

---

## Bước 2 — Tổng quan màn hình chính & Chấm xanh Trực tuyến (`MainWorkspaceView`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Chỉ xuống thanh nổi phía dưới (**Floating Dock**): **`Chat | AI | Tri thức | Cài đặt`** và nút cầu tím **`AI Orb`** (`Alt+A`).
2. Chỉ cột danh sách bên trái: 3 tab **`Tất cả`**, **`Nhóm`**, **`Spam (0)`**.
3. Chỉ vào dòng **`Trực tuyến`** và **chấm xanh nhỏ trên avatar** bạn chat bên kia.

### 🇬🇧 English (Đọc trực tiếp)
> "Inside the app, the layout is clean and simple.  
> At the bottom, there is a floating bar with four main tabs: **Chat**, **AI**, **Knowledge**, and **Settings**, plus the **AI Orb** shortcut button.  
> On the left, we have three filters: **All**, **Groups**, and **Spam**.  
> Look at the green **Online** dot next to the user avatar. It updates in real time.  
> Every 5 seconds, the client sends a tiny **91-byte UDP heartbeat** packet to port **8889** on the Linux server. Each packet has a **CRC32** check and an **HMAC-SHA256** signature so no one can fake online status. If a client stops for 15 seconds, the server marks it offline."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Vào bên trong, bố cục rất gọn.  
> Phía dưới là thanh nổi gồm 4 mục: **Chat**, **AI**, **Tri thức**, **Cài đặt**, kèm nút tròn **AI Orb** gọi nhanh trợ lý AI.  
> Bên trái có 3 tab lọc: **Tất cả**, **Nhóm**, và **Spam**.  
> Quý thầy cô nhìn vào chấm xanh **Trực tuyến** cạnh avatar — trạng thái này cập nhật theo thời gian thực.  
> Cứ 5 giây, máy trạm gửi một gói nhịp tim **UDP 91 byte** lên cổng **8889** của máy Linux. Mỗi gói có mã kiểm tra **CRC32** và chữ ký **HMAC-SHA256** chống giả mạo. Nếu 15 giây không có tín hiệu, máy chủ tự chuyển sang ngoại tuyến."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Presence (`8889/UDP`):** `UdpHeartbeatClient` → gói 91 bytes (`PresencePacket`: CRC32 8B + HMAC-SHA256 32B + `sequenceNumber` chống Replay) → `PulseUdpPresenceServer` → `UserPresenceRegistry` (timeout 15s → Offline).

---

## Bước 3 — Nhắn tin 1-1, Bộ gõ Tiếng Việt & Menu 3 chấm `⋯` (`ChatPaneView`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Bấm vào ô tìm kiếm trên cùng, tìm `@username` người kia để mở chat 1-1.
2. Chỉ nút **`VI`** ở góc dưới trái (hoặc bấm **`Alt+V`**), gõ tiếng Việt có dấu rồi nhấn **Gửi** — chỉ bên cửa sổ Client 2 thấy tin hiện lên tức thì.
3. Di chuột vào tin nhắn → chỉ thanh nút nổi gọn bên cạnh → bấm **`⋯`** để mở **Menu kính mờ**.
4. Bấm **`Trả lời`** và gửi tin phản hồi; sau đó bấm vào phần trích dẫn trả lời để nhảy thẳng về tin nhắn gốc. Bấm tiếp **`Ghim tin nhắn`**, rồi thử **`Sửa`** hoặc **`Thu hồi`**.

### 🇬🇧 English (Đọc trực tiếp)
> "Now let's chat in real time.  
> First, notice this **VI** button. We built a custom **Vietnamese Telex** input engine inside JavaFX, so typing Vietnamese works smoothly even on Linux.  
> When I press **Send**, the message goes to the Linux server on **TCP port 8888**.  
> Before sending, the client encrypts the text with **AES-256-GCM** using the **RSA-2048** session key. So if someone sniffs the network with Wireshark on port 8888, they cannot read our messages.  
> When I hover over a message and click the **three dots** button, we get a glass menu: **Reply** (click to jump to the original message), **Forward**, **Pin**, **Edit**, **Recall**, and **Save to AI Memory**. Every action syncs live to the other screen and saves into **SQLite WAL** on the Linux server."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Bây giờ em sẽ nhắn tin thời gian thực.  
> Đầu tiên là nút **VI** ở đây — nhóm tự tích hợp bộ gõ **Tiếng Việt Telex** ngay trong JavaFX nên gõ dấu tiếng Việt rất mượt, kể cả trên Linux.  
> Khi em bấm **Gửi**, tin nhắn đi qua **TCP cổng 8888** tới máy chủ Linux.  
> Toàn bộ gói tin đi và về được mã hóa **AES-256-GCM** sau khi bắt tay **RSA-2048**. Nghĩa là nếu dùng Wireshark bắt gói tin trên cổng 8888 cũng không thể đọc được nội dung chat.  
> Khi rê chuột vào tin nhắn và bấm nút **3 chấm (`⋯`)**, menu kính mờ hiện ra cho phép **Trả lời** (bấm vào là cuộn về tin gốc), **Chuyển tiếp**, **Ghim**, **Sửa**, **Thu hồi** và **Lưu vào Trí nhớ AI**. Mọi thao tác đều đồng bộ tức thì và lưu trong **SQLite WAL** trên máy Linux."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Client UI & IME:** `ChatPaneView` (compact hover action bar, In-Scene Glass 3-dot menu, reply jump-to-original) + `VietnameseTelexIme` (`Alt+V`).
- **Transport & DB:** `PulseTcpClient` ↔ `PulseTcpSocketServer` (`8888/TCP`, `SECURE_PAYLOAD` `AES-256-GCM` + `Nonce AP 4.0`) → `SqliteDatabaseManager` (`WriteLock`, bảng `messages`).

---

## Bước 4 — Gửi & Tải tệp đính kèm (`TCP 8890` + `SHA-256` + `ETag 304`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Bấm icon **kẹp giấy** ở bên trái ô nhập tin → chọn 1 ảnh hoặc tệp PDF nhỏ (< 25 MB) → bấm gửi.
2. Sang **Client 2**, bấm vào tệp đính kèm vừa nhận để tải về và mở xem.

### 🇬🇧 English (Đọc trực tiếp)
> "Next, I will send a file.  
> File transfer does **not** use the chat port 8888. Instead, we use a separate binary **TCP channel on port 8890**. This keeps chat fast even when sending big files.  
> The client splits the file into **8-kilobyte chunks**, up to **25 megabytes**, and calculates a **SHA-256** hash.  
> On the Linux server, it checks the **SHA-256** hash to make sure zero bytes are broken. If the network drops halfway, the server deletes the unfinished `.part` file automatically.  
> When another user downloads the same file, the app first sends an **HTTP HEAD** check with **ETag**. If it is already in cache, the server replies **304 Not Modified** to save bandwidth."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Tiếp theo, em gửi thử một tệp đính kèm.  
> Việc truyền tệp **không** đi chung cổng chat 8888, mà dùng một kênh **TCP nhị phân riêng ở cổng 8890**, giúp gửi file nặng mà không làm lag luồng chat.  
> Máy trạm cắt tệp thành từng gói nhỏ **8 KB** (tối đa **25 MB**) và tính mã băm **SHA-256**.  
> Phía máy chủ Linux kiểm tra khớp **SHA-256** để đảm bảo tệp nguyên vẹn 100%; nếu rớt mạng giữa chừng, server tự xóa file `.part` bị dở.  
> Khi máy khác tải lại tệp đó, app gọi **HTTP HEAD** kèm **ETag**: nếu máy khách đã có file giống hệt, server trả mã **304 Not Modified** giúp tiết kiệm băng thông."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Binary File Transfer (`8890/TCP`):** `FileTransferClient` ↔ `PulseFileTransferServer` (`8 KB` chunks, max `25 MB`, `SHA-256` verification, `.part` auto-cleanup).
- **Cache & Metadata (`8080/TCP`):** `HEAD /api/files/{fileId}` (`ETag` / `304 Not Modified`) + bảng `attachments` trên SQLite WAL.

---

## Bước 5 — Nhóm chat, Mã phòng 6 số & Phân quyền cấp nhóm (`OWNER / ADMIN / MEMBER`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Bấm tab **`Nhóm`** ở cột trái → bấm vào một nhóm chat (hoặc bấm nút **Tạo nhóm**).
2. Chỉ vào chip **Mã phòng 6 số** dưới tên nhóm.
3. Bấm nút **`⋯`** ở góc trên bên phải đoạn chat để mở ngăn **`Thông tin nhóm`**.
4. Chỉ vào danh sách thành viên (`OWNER` / `ADMIN` / `MEMBER`), thử đổi biệt danh, rồi tích chọn khóa **"Chỉ quản trị viên được gửi tin nhắn"**.
5. Liếc sang **Client 2** (thành viên `MEMBER`): chỉ khung soạn tin lập tức bị khóa; sau đó bỏ tích để mở lại.

### 🇬🇧 English (Đọc trực tiếp)
> "Now let's look at **Group Chat and Group Permissions**.  
> Remember, our system removed fixed global admin/staff screens. Every account is a normal **USER**, and permissions live inside each **group chat**.  
> Each group has a **6-digit room code** so teammates can join quickly.  
> When I open **Group Info** on the right, we see three roles: **OWNER**, **ADMIN**, and **MEMBER**. We can set nicknames, mute notifications, or change roles.  
> Look what happens when I turn on **'Only admins can send messages'**. The server sends a **GROUP_SYNC** event over **TCP 8888**, and the chat box on the second computer locks immediately — and the server blocks any fake API calls with **HTTP 403**."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Giờ mình sang phần **Nhóm chat và Phân quyền nhóm**.  
> Như em đã nói, hệ thống bỏ các màn hình phân quyền cứng theo vai trò toàn cục; mọi tài khoản đều là **USER** và phân quyền nằm ngay trong từng **Nhóm chat**.  
> Mỗi nhóm có một **mã phòng 6 số** để đồng nghiệp vào nhanh.  
> Mở ngăn **Thông tin nhóm** bên phải, thầy cô thấy 3 cấp quyền: **OWNER** (Trưởng nhóm), **ADMIN** (Phó nhóm) và **MEMBER** (Thành viên), có thể đặt biệt danh, tắt thông báo hoặc thăng/giáng cấp.  
> Khi em bật khóa **'Chỉ quản trị viên được gửi tin nhắn'**, server đẩy sự kiện **GROUP_SYNC** qua **TCP 8888** làm ô chat bên máy thứ hai khóa lại ngay lập tức, đồng thời phía server cũng chặn bằng mã **403** nếu cố gửi qua API."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Client UI:** `MainWorkspaceView` (tab `Nhóm`, Tạo/Vào nhóm mã 6 số) + `ChatPaneView` (`Thông tin nhóm`, `onlyAdminsCanSend`, `onlyAdminsCanEditInfo`, `onlyAdminsCanAddMembers`).
- **Backend & Sync:** `PulseDeskApiController` (kiểm tra `conversation_members.member_role`, trả `403 Forbidden` nếu vượt quyền) + `PulseTcpSocketServer` phát `GROUP_SYNC` (`AES-256-GCM`).

---

## Bước 6 — Lọc ngôn từ `0ms`, `AI viết lại lịch sự`, Python ML (`:5001`) & Tab `Spam (N)`

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Ở ô nhập tin, gõ một từ thô tục (hoặc gõ lách dấu/ký tự xen giữa) và bấm **Gửi**.
2. Chỉ vào thông báo chặn **ngay lập tức** + bấm nút **`AI viết lại lịch sự`** → câu văn biến thành lịch sự rồi bấm Gửi.
3. Từ Client 2, gửi một tin nhắn rác mẫu (ví dụ: *"Nạp đầu thưởng 200% chơi tài xỉu nổ hũ nhận code miễn phí"*).
4. Trên Client 1, bấm sang tab **`Spam (N)`** bên cột trái để thấy hội thoại bị tách riêng; bấm vào hội thoại đó và bấm nút khôi phục **Bỏ đánh dấu Spam** để đưa về `Tất cả`.

### 🇬🇧 English (Đọc trực tiếp)
> "Now let's test **Message Safety and Machine Learning**.  
> First, I try to send a rude word. The client blocks it in **zero milliseconds** before it even leaves my laptop, using our `ClientSafetyFilter`.  
> Then, I click **AI viết lại lịch sự** — **AI Polite Rewrite** — and the system changes my message into polite business language.  
> Next, when the other user sends a gambling spam message, the Linux server calls our **Python Machine Learning** service on **port 5001**.  
> We train three **TF-IDF + Logistic Regression** models in **scikit-learn**:  
> - **Spam detection** gets **F1 0.9655** and **100% Recall**.  
> - **Toxic detection** gets **F1 0.9565** with **100% Precision**, and saves suspected messages as **PENDING** in the database for human review — because AI only predicts probability, never auto-bans people blindly.  
> - **Topic classification** sorts messages into 5 support topics with **Macro F1 0.9331**.  
> Look at the **Spam** tab on the left: spam isolation is **per-user**, so marking spam here does not affect other users. And if Python ML is turned off, Java rules take over automatically."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Giờ em thử tính năng **Kiểm duyệt ngôn từ và Học máy (ML)**.  
> Đầu tiên, em thử gửi một từ thô tục. Máy trạm chặn ngay trong **0 mili-giây** bằng `ClientSafetyFilter` trước khi gói tin kịp ra khỏi máy.  
> Sau đó em bấm **AI viết lại lịch sự** — hệ thống chuyển câu nói đó thành văn phong lịch sự, chuyên nghiệp.  
> Tiếp theo, khi máy bên kia gửi tin rác quảng cáo cờ bạc, server Linux gọi sang dịch vụ **Python Machine Learning** ở **cổng 5001**.  
> Nhóm dùng pipeline **TF-IDF + Logistic Regression** trong **scikit-learn** cho 3 mô hình:  
> - **Phát hiện Spam**: đạt **F1 = 0.9655**, **Recall = 100%**.  
> - **Phát hiện Xúc phạm**: đạt **F1 = 0.9565**, **Precision = 100%**, và lưu các ca nghi ngờ vào bảng `moderation_reviews` ở trạng thái **PENDING** để con người xác nhận — thể hiện rõ ML chỉ dự đoán xác suất, không khóa oan người dùng.  
> - **Phân loại chủ đề CSKH** (5 chủ đề): đạt **Macro F1 = 0.9331**.  
> Thầy cô nhìn sang tab **Spam** bên trái: danh sách spam được **cô lập riêng cho từng người dùng**, ai đánh dấu chỉ ảnh hưởng tài khoản đó và khôi phục lại chỉ với 1 bấm. Nếu tắt dịch vụ Python ML, bộ luật Java phía server tự chạy dự phòng bình thường."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **0ms Client Filter & Rewrite:** `ClientSafetyFilter` → chặn trước socket → nút `AI viết lại lịch sự` gọi `POST :8080/api/ai/rewrite-polite`.
- **Python ML (`127.0.0.1:5001`):** `ml-service/app.py` (`FeatureUnion` Word 1–2 + Char_wb 3–5 + `LogisticRegression`) với `/predict-spam` (110 mẫu, ngưỡng `0.55`), `/predict-toxic` (100 mẫu, ngưỡng `0.58`), `/classify-topic` (180 mẫu: `Bảo hành & Kỹ thuật`, `Giao nhận`, `Hóa đơn VAT`, `Khiếu nại`, `Tư vấn chung`). Timeout `1500ms` → fallback `SpamDetectionService` & `MessageModerationService`.
- **SQLite WAL:** Bảng `user_spam_conversations` (cặp `user_id + conversation_id`) & bảng `moderation_reviews` (`PENDING`).

---

## Bước 7 — Trợ lý AI ngay trong đoạn chat (`Đề xuất theo Trí nhớ AI`, `Chatbox AI`, `@AI`, `AI Orb`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Chỉ thanh **`Đề xuất theo Trí nhớ AI`** ngay phía trên ô nhập tin → bấm nút **`Chèn`** để đưa câu gợi ý vào ô chat (hoặc bấm **`Yêu cầu AI`**).
2. Bấm nút **`Trợ lý AI`** ở góc phải header của đoạn chat để mở **Chatbox AI** bên cạnh.
3. Trong nhóm chat, gõ **`@AI tóm tắt giúp mình quy trình bảo hành`** rồi gửi để cả nhóm cùng thấy câu trả lời của AI.
4. Bấm nút tròn **`AI Orb`** ở góc dưới phải (hoặc phím tắt **`Alt+A`**) để xem tab **`AI`** toàn màn hình.

### 🇬🇧 English (Đọc trực tiếp)
> "Now let me show our **AI Assistant** right inside the chat.  
> Users have three easy ways to use AI:  
> 1. Above the input box, **AI Memory Suggestions** gives ready-to-send replies in one click.  
> 2. Clicking **Trợ lý AI** opens a side **AI Chatbox** next to the conversation, or pressing **Alt+A** opens the full **AI** screen.  
> 3. In a group chat, typing **`@AI`** asks the assistant publicly so every member sees the answer.  
> Behind the scenes, our **RAG engine** connects to **Google Gemini API** using company knowledge saved in SQLite. If the internet or Gemini API is off, our local **VietnameseSemanticScorer** answers directly from SQLite with source citations."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Bây giờ em giới thiệu **Trợ lý AI** tích hợp trực tiếp khi đang chat.  
> Người dùng có 3 cách dùng rất nhanh:  
> 1. Ngay trên ô nhập tin có thanh **Đề xuất theo Trí nhớ AI** giúp chèn hoặc gửi nhanh câu trả lời mẫu.  
> 2. Bấm nút **Trợ lý AI** để mở **Chatbox AI** ngay cạnh đoạn chat, hoặc bấm nút **AI Orb (`Alt+A`)** để sang màn hình AI đầy đủ.  
> 3. Trong nhóm chat, chỉ cần gõ **`@AI`** là trợ lý sẽ trả lời công khai cho cả nhóm cùng xem.  
> Phía sau, bộ máy **RAG** gọi **Google Gemini API** kết hợp kho tri thức lưu trên SQLite. Nếu mất mạng hoặc không có API key, bộ chấm điểm tiếng Việt cục bộ **VietnameseSemanticScorer** tự chạy offline và vẫn trả lời kèm trích dẫn nguồn."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Client:** `ChatPaneView` (`Đề xuất theo Trí nhớ AI`, `Trợ lý AI` side chatbox, `@AI`) + `AiAssistantView` (`AI Orb` `Alt+A`).
- **Server RAG:** `SecureAiRagEngine` → `GeminiAiService` (hoặc fallback offline `VietnameseSemanticScorer`) → ghi thống kê bảng `chatbot_query_logs`.

---

## Bước 8 — Tab `Tri thức`: Tri thức 4 tầng, Ẩn danh PII & Học thói quen cá nhân (`KnowledgeHubView`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Ở Floating Dock phía dưới, bấm tab **`Tri thức`** → chỉ nhanh **6 tab**: **`Của tôi & Thói quen`**, **`Theo nhóm chat`**, **`Đang hoạt động`**, **`Chờ duyệt`**, **`Tài liệu chuẩn`**, **`Hiệu quả & Lỗ hổng`**.
2. Ở tab **`Của tôi & Thói quen`**, chỉ vào thẻ **`Hồ sơ thói quen tự học (chỉ riêng bạn)`**: cho thấy xưng hô quen thuộc, chủ đề hay hỏi, câu mẫu đã ẩn danh, khung giờ hoạt động, checkbox **`Bật tự động học thói quen`** và nút **`Xóa toàn bộ`** / **`×`**.
3. Bấm **`+ Dạy AI mới`** ở góc trên phải → gõ thử câu chứa SĐT/email (`0912345678`, `test@gmail.com`) → chỉ hộp chọn **4 phạm vi** → bấm **`AI Chuẩn hóa`** để thấy số điện thoại/email tự biến thành `<SĐT>`, `<EMAIL>` → bấm **`Mô phỏng trả lời`** rồi đóng hoặc lưu.

### 🇬🇧 English (Đọc trực tiếp)
> "Now I click the **Knowledge Hub** tab.  
> Here we store verified Q&A and company documents in **four privacy levels**: **Personal**, **Group Chat**, **Internal**, and **Public**.  
> Personal notes belong only to me, and **Group knowledge** is locked strictly to members of that group.  
> Before saving anything, if I click **AI Chuẩn hóa**, our **`PiiRedactor`** automatically hides phone numbers, emails, and order IDs into safe tags like `<SĐT>` and `<EMAIL>`.  
> Look at the **My Habits** card at the top. The server learns my greeting style, common topics, active hours, and favorite phrases into **`user_habit_profiles`**. Most importantly, it uses **lightweight server statistics — zero LLM calls**, so it costs zero AI tokens, and I can turn it off or delete any item anytime."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Giờ em bấm vào tab **Trung tâm Tri thức**.  
> Hệ thống lưu câu hỏi đáp chuẩn và tài liệu theo **4 tầng phạm vi bảo mật**: **Cá nhân**, **Theo nhóm chat**, **Nội bộ**, và **Công khai**.  
> Tri thức cá nhân chỉ mình chủ nhân thấy, còn tri thức nhóm được cách ly cứng cho đúng thành viên nhóm đó.  
> Trước khi lưu, nếu bấm **AI Chuẩn hóa**, lớp **`PiiRedactor`** tự động ẩn số điện thoại, email, mã đơn hàng thành `<SĐT>`, `<EMAIL>`, `<MÃ_ĐƠN>`.  
> Phía trên là thẻ **Hồ sơ thói quen tự học**: máy chủ ghi nhận cách xưng hô, chủ đề hay hỏi, khung giờ hay nhắn và câu mẫu quen dùng vào bảng **`user_habit_profiles`**. Đặc biệt, tính năng này chỉ dùng **thống kê nhẹ trên server — 0 lần gọi LLM** nên không tốn chi phí token AI, và người dùng có thể bật/tắt hoặc xóa từng mục bất kỳ lúc nào."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Client UI:** `KnowledgeHubView` (6 tabs, `+ Dạy AI mới`, `AI Chuẩn hóa`, `Mô phỏng trả lời`, thẻ `Hồ sơ thói quen tự học (chỉ riêng bạn)`).
- **Server & DB:** `OrgKnowledgeInheritanceService` (lọc cứng `scope`, `owner_user_id`, `target_conversation_id` trên bảng `consultation_memories` & `knowledge_base`), `PiiRedactor`, `UserHabitLearningService` (0 LLM calls, bảng `user_habit_profiles`, API `GET/POST /api/habits/me*`).

---

## Bước 9 — Tab `Cài đặt`: Giao diện Liquid Glass & Chạy trực tiếp **Java RMI over SSL/TLS (`1099`)** (`SettingsView`)

### 👆 Chỉ / Bấm trên màn hình (Action)
1. Bấm tab **`Cài đặt`** trên Floating Dock → chỉ lướt **3 tab**: **`Tài khoản & Bảo mật`**, **`Giao diện & Tin nhắn`**, **`Kết nối & Máy chủ`**.
2. Ở tab **`Giao diện & Tin nhắn`**: bấm đổi thử 1 nền **Aurora** Sáng/Tối và kéo thanh **Cỡ chữ giao diện** (`80%–140%`) cho Hội đồng thấy UI đổi ngay lập tức.
3. Chuyển sang tab **`Kết nối & Máy chủ`**:
   - Chỉ **5 thẻ sức khỏe**: `Máy chủ chính`, `Kênh nhắn tin TCP`, `CSDL SQLite`, `Dịch vụ phân loại ML`, `Java RMI-SSL`.
   - Kéo xuống thẻ **`Kiểm thử dịch vụ từ xa Java RMI over SSL/TLS (1099)`** → nhập chữ `bảo hành` → bấm **`Kiểm thử RMI-SSL ngay`**.
   - Chỉ vào kết quả vừa hiện: **độ trễ TLS (`ms`)**, **số tài liệu SQLite trả về qua RMI** và **audit log đã ghi**.

### 🇬🇧 English (Đọc trực tiếp)
> "Finally, let's open **Settings**.  
> Here in **Appearance**, users can switch between **6 Aurora themes** and resize the entire interface from **80% to 140%**.  
> Now I click **Connection & Server**.  
> At the top, five live cards monitor our Linux server, TCP socket, SQLite database, Python ML service, and Java RMI.  
> Let's run a live **Java RMI over SSL/TLS** call on **port 1099**. I type the keyword `'bảo hành'` and click **Kiểm thử RMI-SSL ngay**.  
> The client loads our `.p12` SSL certificate, connects directly to the home Linux server over TLS, checks auth, searches SQLite through `KnowledgeBaseRemoteService`, and writes a security audit log — showing the exact TLS latency in milliseconds right here.  
> Beyond this, the server also supports **UDP Multicast** on **port 8892** for LAN alerts, **RSA-2048 PDF digital signatures**, and **119 automated tests** across Java and Python."

### 🇻🇳 Tiếng Việt (Nghĩa tương ứng)
> "Cuối cùng, em mở mục **Cài đặt**.  
> Ở tab **Giao diện & Tin nhắn**, người dùng có thể đổi nhanh **6 nền cực quang Sáng/Tối** và chỉnh tỷ lệ toàn giao diện từ **80% đến 140%**.  
> Giờ em bấm sang tab **Kết nối & Máy chủ**.  
> Ở trên là 5 thẻ theo dõi sức khỏe trực tiếp của máy chủ Linux, kênh TCP, SQLite, dịch vụ Python ML và Java RMI.  
> Bây giờ em chạy thử trực tiếp giao thức **Java RMI over SSL/TLS cổng 1099**: gõ từ khóa `'bảo hành'` và bấm nút **Kiểm thử RMI-SSL ngay**.  
> Máy trạm nạp chứng chỉ `.p12`, mở kết nối TLS tới máy chủ Linux, gọi tuần tự 3 Remote Service để xác thực, truy vấn trực tiếp SQLite qua `KnowledgeBaseRemoteService`, và ghi nhật ký bảo mật — kèm hiển thị độ trễ TLS tính bằng mili-giây ngay trên màn hình.  
> Ngoài ra hệ thống còn tích hợp **UDP Multicast cổng 8892** phát thông báo LAN, **ký số PDF `SHA256withRSA` (RSA-2048)** và tổng cộng **119 kiểm thử tự động** gồm **114 bài JUnit 5** và **5 bài Python unittest**."

### ⚙️ Công nghệ & Luồng xử lý nhanh
- **Liquid Glass:** `SettingsView` (3 tabs), `GlassThemeManager`, `GlassTheme` (6 themes, scale `80%–140%`, `Ctrl +` / `Ctrl -` / `Ctrl 0`).
- **Java RMI-SSL (`1099/TCP`):** Module `:rmi-api` + `RmiSslManager` (`pulsedesk-rmi.p12`) + `PulseRmiSslClientSocketFactory` → `PulseRmiServerRegistry` (`SecurityAuthRemoteService`, `KnowledgeBaseRemoteService`, `SecurityAuditRemoteService`) → truy vấn SQLite WAL.
- **Mạng & Ký số bổ sung:** `PulseMulticastAnnouncementService` (`8892/UDP`, `239.255.10.1–3`, `HMAC-SHA256`), Hóa đơn PDF `SHA256withRSA` (`invoice_requests`, `/api/security/public-key`, `ClientDigitalSignatureVerifier`), **119 tests** (`114` Java + `5` Python).

---

## Bước 10 — Kết bài & 5 câu hỏi Hội đồng hay hỏi (Song ngữ Anh đơn giản + Việt)

### Câu kết bài (Closing)
- **🇬🇧 English:** *"That completes our live demo of PulseDesk SME. Thank you for listening. We are ready for your questions."*
- **🇻🇳 Tiếng Việt:** *"Phần trình diễn ứng dụng PulseDesk SME của nhóm đến đây là hết. Em cảm ơn quý thầy cô đã lắng nghe và rất mong nhận được câu hỏi từ Hội đồng ạ."*

### 5 câu hỏi phản biện nhanh (Song ngữ bỏ túi)

1. **Sao không dùng MongoDB mà dùng SQLite đặt ở máy Linux ở nhà?**
   - **🇬🇧:** *"SQLite WAL needs only one file on our home Linux server, with no extra database server to install. Readers do not block writers, and a `WriteLock` keeps all writes safe."*
   - **🇻🇳:** *"SQLite WAL chỉ cần một tệp trên máy chủ Linux ở nhà, không phải cài thêm dịch vụ DB ngoài; nhiều luồng đọc không chặn ghi và `WriteLock` giúp ghi an toàn."*

2. **Bắt gói tin bằng Wireshark ở cổng `8888` có đọc được chat không?**
   - **🇬🇧:** *"No, teacher. After the **RSA-2048** handshake, every chat packet on port **8888** is encrypted with **AES-256-GCM** and a **Nonce**, so Wireshark only sees encrypted text."*
   - **🇻🇳:** *"Không ạ. Sau khi bắt tay **RSA-2048**, mọi gói chat cổng **8888** đều mã hóa **AES-256-GCM** kèm **Nonce** nên Wireshark chỉ thấy dữ liệu đã mã hóa."*

3. **Nếu dịch vụ Python ML (`5001`) tắt hoặc mất Internet (mất Gemini), app có lỗi không?**
   - **🇬🇧:** *"No, it keeps running smoothly. If Python ML is off, Java rules take over. If Gemini or internet is off, our local scorer answers directly from SQLite."*
   - **🇻🇳:** *"Vẫn chạy bình thường ạ. Nếu tắt Python ML, bộ luật Java tự chạy thay thế; nếu mất mạng hoặc không có Gemini, bộ chấm điểm cục bộ tự trả lời từ SQLite."*

4. **Tại sao tách tới 8 cổng mạng khác nhau (`8080, 8888, 8889, 8890, 8891, 8892, 1099, 5001`)?**
   - **🇬🇧:** *"Each port uses the best protocol for its job: HTTP 8080 for login and cache, TCP 8888 for fast chat, TCP 8890 for 8 KB file chunks, UDP 8889/8891/8892 for heartbeat and LAN alerts, RMI 1099 for Java TLS calls, and 5001 locally for Python ML."*
   - **🇻🇳:** *"Mỗi cổng chọn đúng giao thức tối ưu nhất: HTTP 8080 cho đăng nhập/cache, TCP 8888 cho chat nhanh, TCP 8890 truyền tệp 8 KB, UDP 8889/8891/8892 cho nhịp tim và dò/thông báo LAN, RMI 1099 cho gọi hàm Java qua TLS, và 5001 nội bộ cho Python ML."*

5. **Học thói quen cá nhân có làm lộ tin nhắn hay tốn tiền gọi AI mỗi lần chat không?**
   - **🇬🇧:** *"No. Habit learning runs with simple statistics on the Linux server — **zero LLM calls** — and `PiiRedactor` hides phone numbers and emails first. Users can turn it off or delete data anytime."*
   - **🇻🇳:** *"Không ạ. Tính năng học thói quen chỉ thống kê nhẹ trên máy chủ Linux với **0 lần gọi LLM**, lại được `PiiRedactor` che SĐT/email trước, và người dùng có thể tắt hoặc xóa bất cứ lúc nào."*
