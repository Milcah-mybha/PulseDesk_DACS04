package com.pulsedesk.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pulsedesk.network.AuthResult
import com.pulsedesk.network.BackendStatus
import com.pulsedesk.network.EmbeddedServerManager
import com.pulsedesk.network.PulseAuthApiClient
import com.pulsedesk.network.ServerEndpointConfig
import com.pulsedesk.ui.components.AppLogo
import com.pulsedesk.ui.components.PulseDeskRootBackground
import com.pulsedesk.ui.components.glassmorphism
import com.pulsedesk.ui.components.modalSurface
import com.pulsedesk.ui.theme.*
import kotlinx.coroutines.launch

enum class AuthTab {
    LOG_IN,
    REGISTER
}

enum class UserRole(val title: String) {
    CUSTOMER("Khách hàng"),
    STAFF("Staff Member"),
    ADMIN("Administrator")
}

private data class RoleUiMetadata(
    val chipText: String,
    val accentColor: Color,
    val icon: ImageVector,
    val idLabel: String,
    val loginPlaceholder: String,
    val registerPlaceholder: String,
    val idPrefix: String
)

private fun roleUiMetadata(role: UserRole): RoleUiMetadata = when (role) {
    UserRole.CUSTOMER -> RoleUiMetadata(
        chipText = "👤 Người dùng",
        accentColor = NeonCyan,
        icon = Icons.Default.Person,
        idLabel = "Tên đăng nhập / Email người dùng",
        loginPlaceholder = "VD: nguyenvanan@gmail.com",
        registerPlaceholder = "VD: nguyenvanan@gmail.com",
        idPrefix = "user_"
    )
    UserRole.STAFF -> RoleUiMetadata(
        chipText = "🎧 Nhân viên",
        accentColor = NeonTeal,
        icon = Icons.Default.SupportAgent,
        idLabel = "Mã nhân viên / Email CSKH",
        loginPlaceholder = "VD: an.nguyen@pulsedesk.vn",
        registerPlaceholder = "VD: an.nguyen@pulsedesk.vn",
        idPrefix = "staff_"
    )
    UserRole.ADMIN -> RoleUiMetadata(
        chipText = "🛡️ Quản trị",
        accentColor = NeonPurple,
        icon = Icons.Default.Security,
        idLabel = "Mã Quản trị / Email Admin",
        loginPlaceholder = "VD: admin.an@pulsedesk.vn",
        registerPlaceholder = "VD: admin.an@pulsedesk.vn",
        idPrefix = "admin_"
    )
}

private fun deriveAccountId(rawInput: String, role: UserRole): String {
    val cleaned = rawInput.trim()
    val meta = roleUiMetadata(role)
    return if (cleaned.contains("@")) "${meta.idPrefix}${cleaned.substringBefore("@")}" else cleaned
}

private suspend fun submitAccountRegistration(
    fullName: String,
    identifier: String,
    password: String,
    confirmPassword: String,
    role: UserRole,
    persistSessionToken: Boolean = true
): AuthResult {
    val cleanName = fullName.trim()
    val cleanId = identifier.trim()
    if (cleanName.isBlank() || cleanId.isBlank() || password.isBlank()) {
        return AuthResult(success = false, errorMessage = "Vui lòng nhập đầy đủ Họ tên, Tài khoản/Email và Mật khẩu!")
    }
    if (password.length < 4) {
        return AuthResult(success = false, errorMessage = "Mật khẩu cần tối thiểu 4 ký tự!")
    }
    if (password != confirmPassword) {
        return AuthResult(success = false, errorMessage = "Mật khẩu xác nhận không khớp!")
    }
    return PulseAuthApiClient.register(
        fullName = cleanName,
        email = cleanId,
        staffId = deriveAccountId(cleanId, role),
        password = password,
        role = role.name,
        persistSessionToken = persistSessionToken
    )
}

@Composable
fun AuthScreen(
    onLoginSuccess: (staffId: String, role: String) -> Unit,
    initialTab: AuthTab = AuthTab.LOG_IN,
    initialRole: UserRole = UserRole.CUSTOMER,
    openRegisterTrigger: Int = 0,
    modifier: Modifier = Modifier
) {
    var currentTab by remember { mutableStateOf(initialTab) }
    var selectedRole by remember { mutableStateOf(initialRole) }

    // Đồng bộ khi người dùng bấm nút mở Đăng ký từ Title Bar hoặc sau khi đăng xuất sang Đăng ký
    LaunchedEffect(initialTab, initialRole, openRegisterTrigger) {
        currentTab = initialTab
        selectedRole = initialRole
    }

    // State đăng nhập
    var loginStaffId by remember { mutableStateOf("") }
    var loginPassword by remember { mutableStateOf("") }
    var isPasswordVisible by remember { mutableStateOf(false) }
    var rememberDevice by remember { mutableStateOf(true) }

    // State đăng ký
    var regFullName by remember { mutableStateOf("") }
    var regStaffId by remember { mutableStateOf("") }
    var regPassword by remember { mutableStateOf("") }
    var regConfirmPassword by remember { mutableStateOf("") }
    var isRegPasswordVisible by remember { mutableStateOf(false) }
    var isRegConfirmVisible by remember { mutableStateOf(false) }

    // State phản hồi xác thực & trạng thái Backend Server nhúng
    var isAuthenticating by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val serverState by EmbeddedServerManager.state.collectAsState()
    val serverEndpoint by ServerEndpointConfig.endpoint.collectAsState()
    var showServerConfig by remember { mutableStateOf(false) }
    var serverHostInput by remember(serverEndpoint.host) { mutableStateOf(serverEndpoint.host) }
    val scope = rememberCoroutineScope()

    PulseDeskRootBackground {
        Box(
            modifier = modifier.fillMaxSize().padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 470.dp)
                    .fillMaxWidth()
                    .glassmorphism(shape = RoundedCornerShape(28.dp), shadowElevation = 24.dp)
                    .padding(horizontal = 28.dp, vertical = 24.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 1. Logo & Thương hiệu PulseDesk Hub
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    AppLogo(size = 38.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "PulseDesk",
                                color = TextWhite,
                                fontSize = 21.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.4.sp
                            )
                            Text(
                                text = " Hub",
                                color = Color(0xFF38BDF8),
                                fontSize = 21.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "Hệ thống CSKH & Tư vấn Nội bộ SME",
                            color = TextDim,
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // 2. Bộ chọn vai trò tài khoản (Người dùng / Nhân viên / Quản trị)
                RoleSelectorRow(
                    selectedRole = selectedRole,
                    onRoleSelected = { selectedRole = it }
                )

                Spacer(modifier = Modifier.height(14.dp))

                // 4. Form Đăng nhập / Đăng ký
                val roleMeta = roleUiMetadata(selectedRole)
                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "AuthFormAnimation"
                ) { tab ->
                    if (tab == AuthTab.LOG_IN) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            AuthInputField(
                                label = roleMeta.idLabel,
                                value = loginStaffId,
                                onValueChange = { loginStaffId = it },
                                placeholder = roleMeta.loginPlaceholder,
                                leadingIcon = roleMeta.icon
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            AuthInputField(
                                label = "Mật khẩu",
                                value = loginPassword,
                                onValueChange = { loginPassword = it },
                                placeholder = "Nhập mật khẩu của bạn",
                                leadingIcon = Icons.Default.Lock,
                                isPassword = true,
                                isPasswordVisible = isPasswordVisible,
                                onTogglePasswordVisibility = { isPasswordVisible = !isPasswordVisible }
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable { rememberDevice = !rememberDevice }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (rememberDevice) Color(0xFF1976D2) else Color(0xFFF1F5F9))
                                            .border(1.dp, if (rememberDevice) Color(0xFF1976D2) else Color(0xFF94A3B8), RoundedCornerShape(4.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (rememberDevice) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Ghi nhớ thiết bị",
                                        color = TextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    } else {
                        RegistrationFormFields(
                            selectedRole = selectedRole,
                            fullName = regFullName,
                            onFullNameChange = { regFullName = it },
                            identifier = regStaffId,
                            onIdentifierChange = { regStaffId = it },
                            password = regPassword,
                            onPasswordChange = { regPassword = it },
                            confirmPassword = regConfirmPassword,
                            onConfirmPasswordChange = { regConfirmPassword = it },
                            isPasswordVisible = isRegPasswordVisible,
                            onTogglePasswordVisibility = { isRegPasswordVisible = !isRegPasswordVisible },
                            isConfirmVisible = isRegConfirmVisible,
                            onToggleConfirmVisibility = { isRegConfirmVisible = !isRegConfirmVisible }
                        )
                    }
                }

                if (serverState.status == BackendStatus.FAILED) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFFEE2E2))
                            .border(0.8.dp, Color(0xFFFCA5A5), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = serverState.summaryText.ifBlank { "Không thể kết nối máy chủ hệ thống." },
                                color = Color(0xFFB91C1C),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { EmbeddedServerManager.retryStart() }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Thử lại",
                                    color = Color(0xFFB91C1C),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                if (statusMessage != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    AuthStatusBanner(message = statusMessage ?: "", isError = true)
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 6. Nút Đăng nhập / Hoàn tất Đăng ký
                val isLogin = currentTab == AuthTab.LOG_IN
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .shadow(10.dp, RoundedCornerShape(23.dp), spotColor = Color(0x400284C7))
                        .clip(RoundedCornerShape(23.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xFF0284C7), Color(0xFF22A06B))
                            )
                        )
                        .border(
                            1.dp,
                            Color(0xFF0284C7).copy(alpha = 0.4f),
                            RoundedCornerShape(23.dp)
                        )
                        .clickable(enabled = !isAuthenticating) {
                            scope.launch {
                                isAuthenticating = true
                                statusMessage = null
                                if (isLogin) {
                                    if (loginStaffId.isBlank() || loginPassword.isBlank()) {
                                        isAuthenticating = false
                                        statusMessage = "Vui lòng nhập Tài khoản/Email và Mật khẩu!"
                                        return@launch
                                    }
                                    val res = PulseAuthApiClient.login(
                                        identifier = loginStaffId.trim(),
                                        password = loginPassword,
                                        expectedRole = selectedRole.name
                                    )
                                    isAuthenticating = false
                                    if (res.success) {
                                        onLoginSuccess(
                                            res.email ?: loginStaffId.trim(),
                                            res.role ?: selectedRole.title
                                        )
                                    } else {
                                        statusMessage = res.errorMessage ?: "Đăng nhập thất bại!"
                                    }
                                } else {
                                    val res = submitAccountRegistration(
                                        fullName = regFullName,
                                        identifier = regStaffId,
                                        password = regPassword,
                                        confirmPassword = regConfirmPassword,
                                        role = selectedRole
                                    )
                                    isAuthenticating = false
                                    if (res.success) {
                                        onLoginSuccess(
                                            res.email ?: regStaffId.trim(),
                                            res.role ?: selectedRole.title
                                        )
                                    } else {
                                        statusMessage = res.errorMessage ?: "Đăng ký thất bại!"
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isAuthenticating) {
                            Text(
                                text = if (!serverState.isHttpReady) {
                                    "Đang kết nối hệ thống..."
                                } else {
                                    "Đang xác thực tài khoản..."
                                },
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            Text(
                                text = if (isLogin) "Đăng nhập vào PulseDesk" else "✨ Đăng ký tài khoản (${selectedRole.title})",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = if (isLogin) Icons.AutoMirrored.Filled.Login else Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 7. Liên kết chuyển nhanh giữa Đăng nhập & Đăng ký
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            statusMessage = null
                            if (isLogin) {
                                currentTab = AuthTab.REGISTER
                                selectedRole = UserRole.CUSTOMER
                            } else {
                                currentTab = AuthTab.LOG_IN
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isLogin) {
                        Text(
                            text = "Chưa có tài khoản? ",
                            color = Color(0xFF0284C7),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "👉 Mở giao diện ",
                            color = TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Đăng ký ngay",
                            color = Color(0xFFD97706),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            text = "Đã có tài khoản? ",
                            color = TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "👉 Quay lại Đăng nhập",
                            color = Color(0xFF0284C7),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 8. Thanh trạng thái & chuyển nhanh IP máy chủ (hỗ trợ triển khai nhiều máy / LAN)
                val dotColor = when (serverState.status) {
                    BackendStatus.READY_CLOUD -> NeonGreen
                    BackendStatus.READY_DB_OFFLINE -> AmberVip
                    BackendStatus.STARTING -> NeonCyan
                    BackendStatus.FAILED -> StatusError
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(0.8.dp, Color(0xFFE2E8F0), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Máy chủ: ${serverEndpoint.host}",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (showServerConfig) "Ẩn" else "Đổi máy chủ",
                        color = Color(0xFF0284C7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { showServerConfig = !showServerConfig }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                if (showServerConfig) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF8FAFC))
                            .border(0.8.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AuthInputField(
                            label = "Địa chỉ IP / tên miền máy chủ",
                            value = serverHostInput,
                            onValueChange = { serverHostInput = it },
                            placeholder = "VD: 192.168.1.50",
                            leadingIcon = Icons.Default.Router
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                                    .clickable {
                                        val trimmed = serverHostInput.trim()
                                        if (trimmed.isNotBlank()) {
                                            statusMessage = null
                                            EmbeddedServerManager.connectToRemote(rawHost = trimmed, persist = true)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Kết nối", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFE0F2FE))
                                    .border(0.8.dp, Color(0xFF7DD3FC), RoundedCornerShape(10.dp))
                                    .clickable {
                                        statusMessage = null
                                        EmbeddedServerManager.rediscoverLanAndConnect()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Tìm LAN", color = Color(0xFF0369A1), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Hộp thoại Giao diện Đăng ký Tài khoản Mới ngay bên trong ứng dụng chính.
 * Hỗ trợ tạo tài khoản mới (giữ nguyên phiên) hoặc đăng ký và chuyển sang dùng ngay.
 */
@Composable
fun RegisterAccountDialog(
    onDismiss: () -> Unit,
    onRegisteredAndSwitch: (accountId: String, roleTitle: String, fullName: String) -> Unit,
    onOpenFullRegisterScreen: () -> Unit
) {
    var selectedRole by remember { mutableStateOf(UserRole.CUSTOMER) }
    var fullName by remember { mutableStateOf("") }
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var isPasswordVisible by remember { mutableStateOf(false) }
    var isConfirmVisible by remember { mutableStateOf(false) }

    var isSubmitting by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var isSuccessFeedback by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .width(490.dp)
                .modalSurface(shape = RoundedCornerShape(24.dp), accentColor = NeonTeal, shadowElevation = 32.dp)
                .padding(24.dp)
        ) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(NeonTeal.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PersonAdd,
                                contentDescription = null,
                                tint = NeonTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "✨ Đăng ký Tài khoản Mới",
                                color = TextWhite,
                                fontSize = 16.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Tạo tài khoản mới với phân quyền phù hợp",
                                color = TextDim,
                                fontSize = 11.sp,
                                lineHeight = 13.sp
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF1F5F9))
                            .border(0.8.dp, Color(0xFFCBD5E1), CircleShape)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = TextMuted, modifier = Modifier.size(15.dp))
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                RoleSelectorRow(
                    selectedRole = selectedRole,
                    onRoleSelected = { selectedRole = it }
                )

                Spacer(modifier = Modifier.height(14.dp))

                RegistrationFormFields(
                    selectedRole = selectedRole,
                    fullName = fullName,
                    onFullNameChange = { fullName = it },
                    identifier = identifier,
                    onIdentifierChange = { identifier = it },
                    password = password,
                    onPasswordChange = { password = it },
                    confirmPassword = confirmPassword,
                    onConfirmPasswordChange = { confirmPassword = it },
                    isPasswordVisible = isPasswordVisible,
                    onTogglePasswordVisibility = { isPasswordVisible = !isPasswordVisible },
                    isConfirmVisible = isConfirmVisible,
                    onToggleConfirmVisibility = { isConfirmVisible = !isConfirmVisible }
                )

                if (feedbackMessage != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    AuthStatusBanner(
                        message = feedbackMessage ?: "",
                        isError = !isSuccessFeedback
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Tạo tài khoản mới nhưng vẫn giữ phiên đăng nhập hiện tại
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFFF1F5F9))
                            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(14.dp))
                            .clickable(enabled = !isSubmitting) {
                                scope.launch {
                                    isSubmitting = true
                                    feedbackMessage = null
                                    val res = submitAccountRegistration(
                                        fullName = fullName,
                                        identifier = identifier,
                                        password = password,
                                        confirmPassword = confirmPassword,
                                        role = selectedRole,
                                        persistSessionToken = false
                                    )
                                    isSubmitting = false
                                    if (res.success) {
                                        isSuccessFeedback = true
                                        feedbackMessage = "✅ Đã tạo tài khoản ${selectedRole.title} (${res.email ?: identifier.trim()}) thành công!"
                                        password = ""
                                        confirmPassword = ""
                                    } else {
                                        isSuccessFeedback = false
                                        feedbackMessage = res.errorMessage ?: "Đăng ký thất bại!"
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isSubmitting) "Đang xử lý..." else "✨ Tạo & Giữ phiên",
                            color = NeonTeal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Đăng ký xong chuyển ngay sang tài khoản vừa tạo
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFF0284C7), Color(0xFF22A06B))))
                            .border(1.dp, Color(0xFF0284C7).copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable(enabled = !isSubmitting) {
                                scope.launch {
                                    isSubmitting = true
                                    feedbackMessage = null
                                    val res = submitAccountRegistration(
                                        fullName = fullName,
                                        identifier = identifier,
                                        password = password,
                                        confirmPassword = confirmPassword,
                                        role = selectedRole,
                                        persistSessionToken = true
                                    )
                                    isSubmitting = false
                                    if (res.success) {
                                        onDismiss()
                                        onRegisteredAndSwitch(
                                            res.email ?: identifier.trim(),
                                            res.role ?: selectedRole.title,
                                            fullName.trim()
                                        )
                                    } else {
                                        isSuccessFeedback = false
                                        feedbackMessage = res.errorMessage ?: "Đăng ký thất bại!"
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isSubmitting) "Đang lưu..." else "🚀 Đăng ký & Dùng ngay",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Mở màn hình Đăng ký toàn khung ↗",
                        color = NeonCyan,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onDismiss()
                                onOpenFullRegisterScreen()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleSelectorRow(
    selectedRole: UserRole,
    onRoleSelected: (UserRole) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Vai trò tài khoản:",
            color = TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UserRole.entries.forEach { role ->
                val meta = roleUiMetadata(role)
                val isSelected = selectedRole == role
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isSelected) Color(0xFFE0F2FE) else Color(0xFFE3F6EC))
                        .border(
                            if (isSelected) 1.2.dp else 1.dp,
                            if (isSelected) Color(0xFF0284C7) else Color(0xFFB7E4C7),
                            RoundedCornerShape(18.dp)
                        )
                        .clickable { onRoleSelected(role) }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = meta.chipText,
                        color = if (isSelected) Color(0xFF0369A1) else Color(0xFF1E293B),
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RegistrationFormFields(
    selectedRole: UserRole,
    fullName: String,
    onFullNameChange: (String) -> Unit,
    identifier: String,
    onIdentifierChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    isPasswordVisible: Boolean,
    onTogglePasswordVisibility: () -> Unit,
    isConfirmVisible: Boolean,
    onToggleConfirmVisibility: () -> Unit
) {
    val roleMeta = roleUiMetadata(selectedRole)
    Column(modifier = Modifier.fillMaxWidth()) {
        AuthInputField(
            label = "Họ và tên hiển thị",
            value = fullName,
            onValueChange = onFullNameChange,
            placeholder = "VD: Nguyễn Văn An",
            leadingIcon = Icons.Default.Person
        )

        Spacer(modifier = Modifier.height(10.dp))

        AuthInputField(
            label = roleMeta.idLabel,
            value = identifier,
            onValueChange = onIdentifierChange,
            placeholder = roleMeta.registerPlaceholder,
            leadingIcon = roleMeta.icon
        )

        Spacer(modifier = Modifier.height(10.dp))

        AuthInputField(
            label = "Mật khẩu",
            value = password,
            onValueChange = onPasswordChange,
            placeholder = "Tạo mật khẩu bảo mật (tối thiểu 4 ký tự)",
            leadingIcon = Icons.Default.Lock,
            isPassword = true,
            isPasswordVisible = isPasswordVisible,
            onTogglePasswordVisibility = onTogglePasswordVisibility
        )

        Spacer(modifier = Modifier.height(10.dp))

        AuthInputField(
            label = "Xác nhận mật khẩu",
            value = confirmPassword,
            onValueChange = onConfirmPasswordChange,
            placeholder = "Nhập lại mật khẩu vừa tạo",
            leadingIcon = Icons.Default.LockReset,
            isPassword = true,
            isPasswordVisible = isConfirmVisible,
            onTogglePasswordVisibility = onToggleConfirmVisibility
        )
    }
}

@Composable
private fun AuthStatusBanner(
    message: String,
    isError: Boolean
) {
    val bgColor = if (isError) Color(0xFFFEE2E2) else Color(0xFFDCFCE7)
    val borderColor = if (isError) Color(0xFFFCA5A5) else Color(0xFF86EFAC)
    val iconTint = if (isError) Color(0xFFDC2626) else Color(0xFF16A34A)
    val textColor = if (isError) Color(0xFF991B1B) else Color(0xFF166534)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(0.8.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (isError) Icons.Default.Warning else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                color = textColor,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

// Trường nhập liệu kính mờ dùng chung
@Composable
private fun AuthInputField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: ImageVector,
    isPassword: Boolean = false,
    isPasswordVisible: Boolean = false,
    onTogglePasswordVisibility: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            color = TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(5.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = TextWhite, fontSize = 13.sp),
            cursorBrush = SolidColor(NeonCyan),
            singleLine = true,
            visualTransformation = if (isPassword && !isPasswordVisible) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = if (isPassword) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { innerTextField ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9))
                        .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = TextDim,
                        modifier = Modifier.size(16.dp)
                    )

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                color = TextDim,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }

                    if (isPassword && onTogglePasswordVisibility != null) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clickable { onTogglePasswordVisibility() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = "Toggle password",
                                tint = if (isPasswordVisible) NeonCyan else TextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        )
    }
}
