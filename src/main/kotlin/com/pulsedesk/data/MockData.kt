package com.pulsedesk.data

import com.pulsedesk.model.*

object MockData {
    val conversations = listOf(
        Conversation(
            id = "grp_1",
            customerName = "Phòng CSKH & Bảo hành Thiết bị SME",
            avatarInitials = "👥",
            avatarColorIndex = 0,
            topic = "Điều phối tiếp nhận bảo hành & đổi trả 15 ngày",
            lastMessage = "Leo Bui: Đã cập nhật quy định đổi mới 1-1 trong 15 ngày cho Laptop & Phụ kiện",
            timestamp = "Vừa xong",
            unreadCount = 2,
            isOnline = true,
            isVip = true,
            category = ConversationCategory.IN_PROGRESS,
            isGroup = true,
            groupCode = "PULSE-SME-01",
            memberCount = 3,
            members = listOf("Leo Bui (Admin)", "Van Vu Nguyen", "Trợ lý AI Copilot")
        ),
        Conversation(
            id = "grp_2",
            customerName = "Tổ Kỹ thuật Phần cứng & Đối soát",
            avatarInitials = "⚡",
            avatarColorIndex = 1,
            topic = "Kiểm tra lỗi phần cứng & đối soát giao dịch",
            lastMessage = "Hệ thống: Đã đồng bộ biên bản kiểm tra kỹ thuật qua TCP Socket",
            timestamp = "10 phút trước",
            unreadCount = 0,
            isOnline = true,
            isVip = false,
            category = ConversationCategory.ALL,
            isGroup = true,
            groupCode = "TECH-HW-502",
            memberCount = 3,
            members = listOf("Leo Bui (Admin)", "Van Vu Nguyen", "Trợ lý AI Copilot")
        )
    )

    fun getMessagesFor(conversationId: String): List<ChatMessage> {
        return when (conversationId) {
            "grp_1" -> listOf(
                ChatMessage(
                    id = "gmsg_1",
                    conversationId = conversationId,
                    senderType = MessageSenderType.SYSTEM,
                    message = "Hệ thống: Chào mừng các thành viên đến với Phòng CSKH & Bảo hành Thiết bị Công nghệ SME!",
                    timestamp = "08:30"
                ),
                ChatMessage(
                    id = "gmsg_2",
                    conversationId = conversationId,
                    senderType = MessageSenderType.CUSTOMER,
                    message = "Ca sáng nay có 2 yêu cầu đổi mới bàn phím cơ và màn hình trong hạn 15 ngày, em đang đối chiếu số sê-ri.",
                    timestamp = "08:45",
                    senderName = "Nguyễn Văn Vũ (Staff)",
                    senderAvatar = "preset:2:👨‍💻"
                ),
                ChatMessage(
                    id = "gmsg_3",
                    conversationId = conversationId,
                    senderType = MessageSenderType.AGENT,
                    message = "Đã cập nhật quy định đổi mới 1-1 trong 15 ngày cho Laptop & Phụ kiện vào kho Tài liệu RAG.",
                    timestamp = "Vừa xong"
                )
            )
            "grp_2" -> listOf(
                ChatMessage(
                    id = "gmsg_2_1",
                    conversationId = conversationId,
                    senderType = MessageSenderType.SYSTEM,
                    message = "Hệ thống: Kênh phối hợp Tổ Kỹ thuật Phần cứng & Đối soát giao dịch đã kích hoạt.",
                    timestamp = "09:00"
                ),
                ChatMessage(
                    id = "gmsg_2_2",
                    conversationId = conversationId,
                    senderType = MessageSenderType.CUSTOMER,
                    message = "Nhờ đội kỹ thuật kiểm tra biên bản test phần cứng đơn #BH2026 và đối soát log thanh toán đơn #9876.",
                    timestamp = "09:10",
                    senderName = "Nguyễn Văn Vũ (Staff)",
                    senderAvatar = "preset:2:👨‍💻"
                ),
                ChatMessage(
                    id = "gmsg_2_3",
                    conversationId = conversationId,
                    senderType = MessageSenderType.SYSTEM,
                    message = "Hệ thống: Đã đồng bộ biên bản kiểm tra kỹ thuật qua TCP Socket",
                    timestamp = "10 phút trước"
                )
            )
            else -> emptyList()
        }
    }

    val knowledgeBase = listOf(
        KnowledgeItem(
            id = "kb_1",
            title = "Chính sách bảo hành & đổi mới 1-1 trong 15 ngày (Laptop, Phụ kiện)",
            category = "Bảo hành & Đổi trả",
            summary = "Sản phẩm Laptop, Màn hình, Bàn phím và Phụ kiện phát sinh lỗi phần cứng từ nhà sản xuất trong 15 ngày đầu được đổi mới 1-1 miễn phí. Yêu cầu có Phiếu bảo hành/Hóa đơn PDF xác thực SHA-256 và nguyên tem sê-ri thiết bị.",
            tags = listOf("baohanh", "doitra", "15ngay"),
            lastUpdated = "Hôm nay",
            viewsCount = 1420
        ),
        KnowledgeItem(
            id = "kb_2",
            title = "Quy trình đối soát hoàn tiền & xử lý lỗi thanh toán trùng",
            category = "Thanh toán & Hoàn tiền",
            summary = "Khi khách hàng bị trừ tiền 2 lần hoặc lỗi cổng QR: Nhân viên kiểm tra mã đơn hàng (#9876), đối soát log giao dịch và thực hiện hoàn tiền tự động về tài khoản gốc của khách trong vòng 24 giờ làm việc.",
            tags = listOf("hoantien", "thanhtoan", "doisoat"),
            lastUpdated = "Hôm qua",
            viewsCount = 980
        ),
        KnowledgeItem(
            id = "kb_3",
            title = "Hướng dẫn xuất Hóa đơn điện tử GTGT (VAT) cho khách doanh nghiệp",
            category = "Hóa đơn & Chứng từ",
            summary = "Thu thập Mã số thuế, Tên đơn vị và Email nhận hóa đơn. Phát hành tệp PDF hóa đơn điện tử có chữ ký số và mã băm toàn vẹn SHA-256, sau đó gửi trực tiếp qua kênh truyền tệp riêng (Port 8890) cho khách hàng.",
            tags = listOf("hoadon", "vat", "sha256"),
            lastUpdated = "2 ngày trước",
            viewsCount = 740
        ),
        KnowledgeItem(
            id = "kb_4",
            title = "Quy chuẩn phối hợp Tổ Kỹ thuật kiểm định lỗi phần cứng",
            category = "Quy trình Nội bộ",
            summary = "Đối với các ca lỗi màn hình sọc, liệt phím hoặc lỗi bo mạch: Nhân viên CSKH tạo phiếu trong nhóm Tổ Kỹ thuật (mã nhóm TECH-HW-502), đính kèm biên bản kiểm tra JSON/PDF để kỹ thuật viên xác nhận trong 15 phút.",
            tags = listOf("kythuat", "phancung", "noibo"),
            lastUpdated = "Tuần trước",
            viewsCount = 560
        )
    )

    val aiAssistantInitialMessages = listOf(
        AiAssistantMessage(
            id = "ai_1",
            isUser = false,
            text = "Xin chào! Tôi là Trợ lý AI Copilot của Hệ thống CSKH & Bảo hành Thiết bị Công nghệ PulseDesk. Tôi có thể giúp bạn tra cứu nhanh chính sách đổi trả 15 ngày, quy trình hoàn tiền đơn lỗi, xuất hóa đơn VAT và quy chuẩn kỹ thuật. Bạn cần tra cứu nội dung nào?",
            timestamp = "09:00 AM"
        )
    )
}
