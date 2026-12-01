package com.pulsedesk.server.net.protocol;

/**
 * Định nghĩa danh mục các loại thông điệp (Message Types) trong giao thức PulseDesk TCP.
 * Tuân thủ đề cương Đồ án cơ sở 4 và giáo trình Advanced Network Programming (Ciubotaru & Muntean).
 */
public enum MessageType {
    // 1. Quản lý tài khoản & phiên
    REGISTER(1),        // Đăng ký tài khoản mới
    LOGIN(2),           // Đăng nhập kèm Nonce Challenge
    LOGOUT(3),          // Đăng xuất và dọn dẹp phiên
    ONLINE_LIST(4),     // Lấy danh sách client đang online

    // 2. Chat riêng tư 1-1
    PRIVATE_MSG(5),     // Gửi tin nhắn cá nhân 1-1

    // 3. Chat nhóm (Group Chat)
    CREATE_GROUP(6),    // Tạo phòng nhóm mới
    JOIN_GROUP(7),      // Gia nhập nhóm bằng mã nhóm (Group Code)
    LEAVE_GROUP(8),     // Rời khỏi nhóm
    GROUP_MEMBERS(9),   // Lấy danh sách thành viên trong nhóm
    GROUP_MSG(10),      // Gửi tin nhắn đến toàn thể thành viên nhóm

    // 4. Lịch sử hội thoại & Báo lỗi hệ thống
    HISTORY_REQ(11),    // Yêu cầu truy xuất lịch sử hội thoại (1-1 hoặc Nhóm)
    HISTORY_RESP(12),   // Trả về dữ liệu lịch sử hội thoại
    ACK(13),            // Phản hồi thành công (Acknowledgment)
    ERROR(14),          // Báo lỗi từ chối/quyền hạn/nghiệp vụ
    FILE_NOTIFY(15),    // Thông báo tệp đính kèm mới đã truyền xong & xác thực SHA-256

    // 5. Quản lý ca trực (Shift) & Khóa tiếp nhận hội thoại CSKH (Ticket Claim & Lock)
    SET_SHIFT_STATUS(16),           // Nhân viên/Admin bật/tắt trạng thái trực ca (ON_DUTY / BREAK / OFF_DUTY)
    CLAIM_CONVERSATION(17),         // Chiếm quyền trả lời hội thoại đang WAITING (Thread-safe Atomic)
    RELEASE_CONVERSATION(18),       // Nhả khóa hội thoại về hàng chờ WAITING
    TRANSFER_CONVERSATION(19),      // Chuyển giao hội thoại cho nhân viên trực ca khác
    CONVERSATION_STATE_CHANGED(20), // Đồng bộ trạng thái WAITING/ASSIGNED/RESOLVED tới các client
    CHAT_SEND(21),                  // Gửi tin nhắn có kiểm tra quyền giữ khóa & ẩn danh phía khách
    CONVERSATION_LOCKED_BY_OTHER(22); // Cảnh báo từ chối khi hội thoại đang bị người khác giữ khóa

    private final int opcode;

    MessageType(int opcode) {
        this.opcode = opcode;
    }

    public int getOpcode() {
        return opcode;
    }

    public static MessageType fromOpcode(int opcode) {
        for (MessageType type : values()) {
            if (type.opcode == opcode) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown MessageType opcode: " + opcode);
    }
}
