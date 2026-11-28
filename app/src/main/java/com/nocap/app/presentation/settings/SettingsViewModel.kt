package com.nocap.app.presentation.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nocap.app.R
import com.nocap.app.core.datastore.AppColorPalette
import com.nocap.app.core.datastore.DevicePreferencesDataStore
import com.nocap.app.core.datastore.ReaderFontFamily
import com.nocap.app.core.datastore.ReaderPreferences
import com.nocap.app.core.datastore.ReaderPreferencesDataStore
import com.nocap.app.core.datastore.ReaderTextAlignment
import com.nocap.app.core.datastore.ReaderTheme
import com.nocap.app.data.auth.BackendAccountRepository
import com.nocap.app.data.auth.CloudAuthRepository
import com.nocap.app.data.auth.GoogleSignInHelper
import com.nocap.app.data.auth.LocalDeviceRepository
import com.nocap.app.data.cloud.CloudBackupRepository
import com.nocap.app.data.cloud.CloudBackupSnapshot
import com.nocap.app.data.cloud.CloudLibraryBackup
import com.nocap.app.domain.model.AuthState
import com.nocap.app.domain.model.AuthUser
import com.nocap.app.domain.model.UserProfile
import com.nocap.app.domain.repository.AccountRepository
import com.nocap.app.domain.repository.AuthRepository
import com.nocap.app.domain.repository.DeviceRepository
import com.nocap.app.presentation.auth.AuthUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

class SettingsViewModel(
    private val preferencesDataStore: ReaderPreferencesDataStore,
    private val authRepository: AuthRepository,
    private val accountRepository: AccountRepository,
    private val deviceRepository: DeviceRepository,
    private val googleSignInHelper: GoogleSignInHelper = GoogleSignInHelper(),
    private val cloudBackup: CloudLibraryBackup? = null
) : ViewModel() {

    val preferences: StateFlow<ReaderPreferences> = preferencesDataStore.readerPreferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = ReaderPreferences()
        )

    val authState: StateFlow<AuthState> = authRepository.authState
    val cloudBusy = MutableStateFlow(false)
    val cloudMessage = MutableStateFlow<String?>(null)
    private val _snapshots = MutableStateFlow<List<CloudBackupSnapshot>>(emptyList())
    val snapshots: StateFlow<List<CloudBackupSnapshot>> = _snapshots.asStateFlow()
    private var profileRequestId = 0L
    private var snapshotRequestId = 0L
    private var cloudRequestId = 0L
    private var cloudJob: Job? = null

    private fun activeUserId(): String? = when (val state = authState.value) {
        is AuthState.Authenticated -> state.user.uid
        is AuthState.RequiresEmailVerification -> state.user.uid
        else -> null
    }

    fun backupLibrary() = runCloud("Đang chuẩn bị và tải bản sao lưu…") { repo, profile ->
        repo.backup(profile)
    }
    fun restoreLibrary(snapshotId: String? = null) = runCloud("Đang tải và kiểm tra bản sao lưu…") { repo, profile ->
        repo.restore(profile, snapshotId)
    }
    fun deleteCloudBackup(snapshotId: String? = null) = runCloud("Đang xóa bản sao lưu…") { repo, profile ->
        repo.deleteBackup(profile, snapshotId)
    }

    fun loadSnapshots() {
        val repository = cloudBackup ?: return
        val owner = activeUserId() ?: return
        val requestId = ++snapshotRequestId
        viewModelScope.launch {
            if (activeUserId() != owner || snapshotRequestId != requestId) return@launch
            val result = repository.listBackups("ACCOUNT:$owner")
            if (activeUserId() != owner || snapshotRequestId != requestId) return@launch
            result.onSuccess { list ->
                _snapshots.value = list
            }
        }
    }

    private fun runCloud(pendingMessage: String, action: suspend (CloudLibraryBackup, String) -> Result<String>) {
        if (cloudBusy.value) return
        val repository = cloudBackup ?: return
        val owner = activeUserId() ?: return
        val requestId = ++cloudRequestId
        cloudBusy.value = true
        cloudMessage.value = pendingMessage
        cloudJob = viewModelScope.launch {
            try {
                if (activeUserId() != owner || cloudRequestId != requestId) return@launch
                val result = action(repository, "ACCOUNT:$owner")
                if (activeUserId() != owner || cloudRequestId != requestId) return@launch
                cloudMessage.value = result.getOrElse { it.localizedMessage ?: "Thao tác thất bại" }
                if (result.isSuccess) loadSnapshots()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (activeUserId() == owner && cloudRequestId == requestId) {
                    cloudMessage.value = error.localizedMessage ?: "Thao tác thất bại"
                }
            } finally {
                if (activeUserId() == owner && cloudRequestId == requestId) cloudBusy.value = false
            }
        }
    }

    private val _userProfile = MutableStateFlow<UserProfile?>(null)
    val userProfile: StateFlow<UserProfile?> = _userProfile.asStateFlow()

    private val _authUiState = MutableStateFlow(AuthUiState())
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    // Dialog state
    var showLoginDialog = MutableStateFlow(false)
        private set
    var showRegisterDialog = MutableStateFlow(false)
        private set
    var showForgotPasswordDialog = MutableStateFlow(false)
        private set
    var showEditProfileDialog = MutableStateFlow(false)
        private set
    var showDeleteAccountDialog = MutableStateFlow(false)
        private set

    init {
        viewModelScope.launch {
            var previousOwner = activeUserId()
            authRepository.authState.collectLatest { state ->
                val owner = activeUserId()
                if (previousOwner != owner) {
                    previousOwner = owner
                    cloudRequestId++
                    cloudJob?.cancel()
                    cloudBusy.value = false
                    cloudMessage.value = null
                    _authUiState.value = AuthUiState()
                    showEditProfileDialog.value = false
                    showDeleteAccountDialog.value = false
                }
                profileRequestId++
                snapshotRequestId++
                if (_userProfile.value?.id != activeUserId()) {
                    _userProfile.value = null
                    _snapshots.value = emptyList()
                }
                if (state is AuthState.Authenticated) {
                    syncWithBackendAfterAuth(state.user)
                    loadSnapshots()
                } else {
                    _userProfile.value = null
                    _snapshots.value = emptyList()
                }
            }
        }
    }

    suspend fun syncWithBackendAfterAuth(user: AuthUser) {
        if (activeUserId() != user.uid) return
        val requestId = ++profileRequestId
        val profileResult = accountRepository.getProfile()
        if (activeUserId() != user.uid || profileRequestId != requestId) return
        profileResult.onSuccess { profile ->
            if (profile.id != user.uid) return
            _userProfile.value = profile
            _authUiState.value = _authUiState.value.copy(
                isServerUnavailable = false,
                serverStatusMessage = null
            )
            // Register device after successful profile fetch/auto-provision
            runCatching { deviceRepository.registerDevice() }
        }.onFailure { err ->
            // Keep the local session on transient network errors
            _authUiState.value = _authUiState.value.copy(
                isServerUnavailable = true,
                serverStatusMessage = "Máy chủ backend chưa khả dụng: ${err.localizedMessage ?: "Mất kết nối"}"
            )
        }
    }

    fun retryBackendSync() {
        viewModelScope.launch {
            val currentAuth = authState.value
            if (currentAuth is AuthState.Authenticated) {
                _authUiState.value = _authUiState.value.copy(isLoading = true)
                syncWithBackendAfterAuth(currentAuth.user)
                if (activeUserId() == currentAuth.user.uid) _authUiState.value = _authUiState.value.copy(isLoading = false)
            }
        }
    }

    fun openLogin() {
        _authUiState.value = AuthUiState()
        showLoginDialog.value = true
        showRegisterDialog.value = false
        showForgotPasswordDialog.value = false
    }

    fun dismissLogin() {
        showLoginDialog.value = false
        _authUiState.value = AuthUiState()
    }

    fun openRegister() {
        _authUiState.value = AuthUiState()
        showRegisterDialog.value = true
        showLoginDialog.value = false
    }

    fun dismissRegister() {
        showRegisterDialog.value = false
        _authUiState.value = AuthUiState()
    }

    fun openForgotPassword() {
        _authUiState.value = AuthUiState()
        showForgotPasswordDialog.value = true
        showLoginDialog.value = false
    }

    fun dismissForgotPassword() {
        showForgotPasswordDialog.value = false
        _authUiState.value = AuthUiState()
    }

    fun openEditProfile() {
        showEditProfileDialog.value = true
    }

    fun dismissEditProfile() {
        showEditProfileDialog.value = false
    }

    fun openDeleteAccount() {
        showDeleteAccountDialog.value = true
    }

    fun dismissDeleteAccount() {
        showDeleteAccountDialog.value = false
    }

    fun loginWithEmail(email: String, pass: String) {
        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            val result = authRepository.loginWithEmail(email, pass)
            result.onSuccess { user ->
                _authUiState.value = AuthUiState()
                showLoginDialog.value = false
                // Flow: Auth success -> GET /me -> PUT /devices
                syncWithBackendAfterAuth(user)
            }.onFailure { error ->
                _authUiState.value = AuthUiState(
                    errorMessage = error.localizedMessage ?: "Đăng nhập thất bại"
                )
            }
        }
    }

    fun registerWithEmail(email: String, pass: String, confirmPass: String) {
        if (pass != confirmPass) {
            _authUiState.value = AuthUiState(errorMessage = "Mật khẩu xác nhận không khớp")
            return
        }
        if (pass.length < 8) {
            _authUiState.value = AuthUiState(errorMessage = "Mật khẩu phải có ít nhất 8 ký tự")
            return
        }

        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            val result = authRepository.registerWithEmail(email, pass)
            result.onSuccess {
                _authUiState.value = AuthUiState(
                    successMessage = "Tạo tài khoản thành công! Vui lòng kiểm tra email để xác thực."
                )
                showRegisterDialog.value = false
            }.onFailure { error ->
                _authUiState.value = AuthUiState(
                    errorMessage = error.localizedMessage ?: "Đăng ký thất bại"
                )
            }
        }
    }

    fun signInWithGoogle(activityContext: Context) {
        val serverClientId = activityContext.getString(R.string.default_web_client_id)

        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            val tokenResult = googleSignInHelper.getGoogleIdToken(activityContext, serverClientId)
            tokenResult.onSuccess { idToken ->
                val authResult = authRepository.signInWithGoogle(idToken)
                authResult.onSuccess { user ->
                    _authUiState.value = AuthUiState()
                    showLoginDialog.value = false
                    syncWithBackendAfterAuth(user)
                }.onFailure { err ->
                    _authUiState.value = AuthUiState(
                        errorMessage = err.localizedMessage ?: "Đăng nhập Google thất bại"
                    )
                }
            }.onFailure { err ->
                _authUiState.value = AuthUiState(
                    errorMessage = err.localizedMessage ?: "Không thể kết nối tài khoản Google"
                )
            }
        }
    }

    fun sendEmailVerification() {
        val owner = activeUserId() ?: return
        viewModelScope.launch {
            if (activeUserId() != owner) return@launch
            _authUiState.value = AuthUiState(isLoading = true)
            authRepository.sendEmailVerification(expectedUserId = owner)
                .onSuccess {
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState(
                        successMessage = "Đã gửi lại email xác thực. Vui lòng kiểm tra hộp thư!"
                    )
                }
                .onFailure { err ->
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState(
                        errorMessage = err.localizedMessage ?: "Không thể gửi email xác thực"
                    )
                }
        }
    }

    fun reloadVerification() {
        val owner = activeUserId() ?: return
        viewModelScope.launch {
            if (activeUserId() != owner) return@launch
            _authUiState.value = AuthUiState(isLoading = true)
            authRepository.reloadUser(expectedUserId = owner)
                .onSuccess { newState ->
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState()
                    if (newState is AuthState.Authenticated && newState.user.uid == owner) {
                        syncWithBackendAfterAuth(newState.user)
                    }
                }
                .onFailure { err ->
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState(
                        errorMessage = err.localizedMessage ?: "Không thể làm mới trạng thái"
                    )
                }
        }
    }

    fun sendPasswordReset(email: String) {
        viewModelScope.launch {
            _authUiState.value = AuthUiState(isLoading = true)
            authRepository.sendPasswordReset(email)
                .onSuccess {
                    _authUiState.value = AuthUiState(
                        successMessage = "Đã gửi email khôi phục mật khẩu. Vui lòng kiểm tra hộp thư!"
                    )
                }
                .onFailure { err ->
                    _authUiState.value = AuthUiState(
                        errorMessage = err.localizedMessage ?: "Không thể gửi email khôi phục"
                    )
                }
        }
    }

    fun updateDisplayName(name: String) {
        val owner = activeUserId() ?: return
        viewModelScope.launch {
            if (activeUserId() != owner) return@launch
            _authUiState.value = AuthUiState(isLoading = true)
            // Primary source of truth: backend UserProfile
            accountRepository.updateProfile(displayName = name, expectedUserId = owner)
                .onSuccess { updatedProfile ->
                    if (activeUserId() != owner || updatedProfile.id != owner) return@launch
                    profileRequestId++
                    _userProfile.value = updatedProfile
                    // The backend update already succeeded. Refresh auth with a read,
                    // never replay the edit against a possibly switched account.
                    authRepository.reloadUser(expectedUserId = owner)
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState()
                    showEditProfileDialog.value = false
                }
                .onFailure { err ->
                    if (activeUserId() != owner) return@launch
                    _authUiState.value = AuthUiState(
                        errorMessage = err.localizedMessage ?: "Không thể cập nhật tên hiển thị trên máy chủ"
                    )
                }
        }
    }

    fun signOut() {
        val owner = activeUserId() ?: return
        viewModelScope.launch {
            if (activeUserId() != owner) return@launch
            try {
                try { deviceRepository.unregisterDevice(expectedUserId = owner) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Network cleanup must not prevent local logout. */ }
                if (activeUserId() != owner) return@launch
                authRepository.signOut(expectedUserId = owner)
                if (activeUserId() != null) return@launch
                _userProfile.value = null
                _authUiState.value = AuthUiState()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (activeUserId() == owner) _authUiState.value = AuthUiState(errorMessage = error.localizedMessage ?: "Đăng xuất thất bại")
            }
        }
    }

    fun deleteAccount() {
        val owner = activeUserId() ?: return
        viewModelScope.launch {
            if (activeUserId() != owner) return@launch
            _authUiState.value = AuthUiState(isLoading = true)

            val result = authRepository.deleteAccount(expectedUserId = owner)
            if (activeUserId() != null && activeUserId() != owner) return@launch
            if (result.isFailure) {
                _authUiState.value = AuthUiState(errorMessage = result.exceptionOrNull()?.localizedMessage ?: "Không thể xóa tài khoản")
                return@launch
            }
            // 3. Only on complete success: transition to Guest
            showDeleteAccountDialog.value = false
            _userProfile.value = null
            _authUiState.value = AuthUiState(successMessage = "Tài khoản đã được xóa thành công")
        }
    }

    fun continueAsGuest() {
        authRepository.continueAsGuest()
        showLoginDialog.value = false
        showRegisterDialog.value = false
        _authUiState.value = AuthUiState()
    }

    // Reader Preferences methods
    fun updateTheme(theme: ReaderTheme) {
        viewModelScope.launch { preferencesDataStore.updateTheme(theme) }
    }

    fun updateAppColorPalette(palette: AppColorPalette) {
        viewModelScope.launch { preferencesDataStore.updateAppColorPalette(palette) }
    }

    fun updateFontFamily(fontFamily: ReaderFontFamily) {
        viewModelScope.launch { preferencesDataStore.updateFontFamily(fontFamily) }
    }

    fun updateFontSize(multiplier: Float) {
        viewModelScope.launch { preferencesDataStore.updateFontSize(multiplier) }
    }

    fun updateLineHeight(multiplier: Float) {
        viewModelScope.launch { preferencesDataStore.updateLineHeight(multiplier) }
    }

    fun updateTextAlignment(alignment: ReaderTextAlignment) {
        viewModelScope.launch { preferencesDataStore.updateTextAlignment(alignment) }
    }

    fun updateScrollMode(isScrollMode: Boolean) {
        viewModelScope.launch { preferencesDataStore.updateScrollMode(isScrollMode) }
    }

    fun resetDefaults() {
        viewModelScope.launch {
            preferencesDataStore.updateTheme(ReaderTheme.LIGHT)
            preferencesDataStore.updateFontFamily(ReaderFontFamily.SYSTEM_DEFAULT)
            preferencesDataStore.updateFontSize(1.0f)
            preferencesDataStore.updateLineHeight(1.4f)
            preferencesDataStore.updateTextAlignment(ReaderTextAlignment.JUSTIFY)
            preferencesDataStore.updateScrollMode(false)
        }
    }

    companion object {
        fun provideFactory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val appContext = context.applicationContext
                val authRepo = CloudAuthRepository.getInstance(appContext)
                val accountRepo = BackendAccountRepository(tokenProvider = authRepo)
                val deviceDataStore = DevicePreferencesDataStore(appContext)
                val deviceRepo = LocalDeviceRepository(
                    devicePreferencesDataStore = deviceDataStore,
                    tokenProvider = authRepo
                )

                return SettingsViewModel(
                    preferencesDataStore = ReaderPreferencesDataStore(appContext),
                    authRepository = authRepo,
                    accountRepository = accountRepo,
                    deviceRepository = deviceRepo,
                    googleSignInHelper = GoogleSignInHelper(),
                    cloudBackup = CloudBackupRepository(appContext)
                ) as T
            }
        }
    }
}
