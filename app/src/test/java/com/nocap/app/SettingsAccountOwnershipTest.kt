package com.nocap.app

import android.content.Context
import android.content.ContextWrapper
import com.nocap.app.core.datastore.ReaderPreferencesDataStore
import com.nocap.app.data.cloud.CloudLibraryBackup
import com.nocap.app.data.cloud.CloudBackupSnapshot
import com.nocap.app.domain.model.*
import com.nocap.app.domain.repository.*
import com.nocap.app.presentation.settings.SettingsViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAccountOwnershipTest {
    private val dispatcher = StandardTestDispatcher()
    private val userA = AuthUser("qa-a", "a@example.test", "A", null, true, "qa")
    private val userB = AuthUser("qa-b", "b@example.test", "B", null, true, "qa")
    private fun profile(user: AuthUser) = UserProfile(user.uid, email = user.email!!, displayName = user.displayName, photoUrl = null)
    private val auth = object : AuthRepository {
        override val authState = MutableStateFlow<AuthState>(AuthState.Guest)
        var updates = 0
        val deleteOwners = mutableListOf<String?>()
        val signOutOwners = mutableListOf<String?>()
        val verificationOwners = mutableListOf<String?>()
        val reloadOwners = mutableListOf<String?>()
        var deletion: suspend () -> Result<Unit> = { Result.success(Unit) }
        var verification: suspend () -> Result<Unit> = { Result.success(Unit) }
        var reload: suspend () -> Result<AuthState> = { Result.success(authState.value) }
        override suspend fun registerWithEmail(email: String, password: String) = Result.success(userA)
        override suspend fun loginWithEmail(email: String, password: String) = Result.success(userA)
        override suspend fun signInWithGoogle(idToken: String) = Result.success(userA)
        override suspend fun sendEmailVerification(expectedUserId: String?): Result<Unit> { verificationOwners += expectedUserId; return verification() }
        override suspend fun reloadUser(expectedUserId: String?): Result<AuthState> { reloadOwners += expectedUserId; return reload() }
        override suspend fun sendPasswordReset(email: String) = Result.success(Unit)
        override suspend fun updateProfile(displayName: String?, photoUrl: String?): Result<Unit> { updates++; return Result.success(Unit) }
        override suspend fun signOut(expectedUserId: String?) { signOutOwners += expectedUserId; authState.value = AuthState.Guest }
        override suspend fun deleteAccount(expectedUserId: String?): Result<Unit> { deleteOwners += expectedUserId; return deletion() }
        override fun continueAsGuest() { authState.value = AuthState.Guest }
    }
    private val accounts = object : AccountRepository {
        var load: suspend () -> Result<UserProfile> = { Result.success(profile((auth.authState.value as AuthState.Authenticated).user)) }
        var update: suspend () -> Result<UserProfile> = { Result.success(profile(userA)) }
        val updateOwners = mutableListOf<String?>()
        override suspend fun getProfile() = load()
        override suspend fun updateProfile(displayName: String?, photoUrl: String?, expectedUserId: String?): Result<UserProfile> { updateOwners += expectedUserId; return update() }
        override suspend fun deleteProfile() = Result.success(Unit)
    }
    private val devices = object : DeviceRepository {
        var registrations = 0
        val unregisteredOwners = mutableListOf<String?>()
        var unregister: suspend () -> Result<Unit> = { Result.success(Unit) }
        override suspend fun getInstallationId() = "qa-device"
        override suspend fun registerDevice(fcmToken: String?): Result<Unit> { registrations++; return Result.success(Unit) }
        override suspend fun unregisterDevice(expectedUserId: String?): Result<Unit> { unregisteredOwners += expectedUserId; return unregister() }
    }
    private lateinit var root: File
    private fun model(cloud: CloudLibraryBackup? = null): SettingsViewModel {
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        return SettingsViewModel(ReaderPreferencesDataStore(context), auth, accounts, devices, cloudBackup = cloud)
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher); root = Files.createTempDirectory("nocap-settings-qa").toFile() }
    @After fun teardown() {
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
        check(root.parentFile?.canonicalFile == File(requireNotNull(System.getProperty("java.io.tmpdir"))).canonicalFile && root.name.startsWith("nocap-settings-qa"))
        root.deleteRecursively()
    }

    @Test fun `a slow profile retry cannot restore profile UI after logout`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        assertEquals(userA.uid, vm.userProfile.value?.id)
        val pending = CompletableDeferred<Result<UserProfile>>()
        accounts.load = { pending.await() }
        vm.retryBackendSync()
        runCurrent()
        auth.authState.value = AuthState.Guest
        runCurrent()
        pending.complete(Result.success(profile(userA)))
        runCurrent()
        assertNull(vm.userProfile.value)
        assertEquals(1, devices.registrations)
    }

    @Test fun `a slow response for account A cannot overwrite account B`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<UserProfile>>()
        accounts.load = { pending.await() }
        vm.retryBackendSync()
        runCurrent()
        accounts.load = { Result.success(profile(userB)) }
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
        pending.complete(Result.success(profile(userA)))
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
        assertEquals(2, devices.registrations)
    }

    @Test fun `a delayed profile edit cannot update the authentication profile of a different account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<UserProfile>>()
        accounts.update = { pending.await() }
        vm.updateDisplayName("Updated A")
        runCurrent()
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.success(profile(userA).copy(displayName = "Updated A")))
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
        assertEquals(0, auth.updates)
        assertEquals(listOf(userA.uid), accounts.updateOwners)
    }

    @Test fun `queued verification email does not start under another account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        vm.sendEmailVerification()
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertTrue(auth.verificationOwners.isEmpty())
        assertNull(vm.authUiState.value.successMessage)
    }

    @Test fun `profile edit refresh carries captured owner and ignores late completion`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<AuthState>>()
        auth.reload = { pending.await() }
        vm.updateDisplayName("Updated A")
        runCurrent()
        assertEquals(listOf(userA.uid), auth.reloadOwners)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.success(AuthState.Authenticated(userA)))
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    @Test fun `late verification email result cannot update another account UI`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<Unit>>()
        auth.verification = { pending.await() }
        vm.sendEmailVerification()
        runCurrent()
        assertEquals(listOf(userA.uid), auth.verificationOwners)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.success(Unit))
        runCurrent()
        assertNull(vm.authUiState.value.successMessage)
        assertFalse(vm.authUiState.value.isLoading)
    }

    @Test fun `queued verification reload does not start under another account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        vm.reloadVerification()
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertTrue(auth.reloadOwners.isEmpty())
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    @Test fun `late verification reload cannot overwrite another account UI`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<AuthState>>()
        auth.reload = { pending.await() }
        vm.reloadVerification()
        runCurrent()
        assertEquals(listOf(userA.uid), auth.reloadOwners)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.failure(IllegalStateException("stale account error")))
        runCurrent()
        assertNull(vm.authUiState.value.errorMessage)
        assertFalse(vm.authUiState.value.isLoading)
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    @Test fun `queued account deletion is abandoned after an account switch`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        vm.deleteAccount()
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertTrue(auth.deleteOwners.isEmpty())
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    @Test fun `account deletion carries its original owner and late response cannot clear a new profile`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<Unit>>()
        auth.deletion = { pending.await() }
        vm.deleteAccount()
        runCurrent()
        assertEquals(listOf(userA.uid), auth.deleteOwners)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.success(Unit))
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
        assertNull(vm.authUiState.value.successMessage)
    }

    @Test fun `queued logout cannot sign out a different account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        vm.signOut()
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertTrue(devices.unregisteredOwners.isEmpty())
        assertTrue(auth.signOutOwners.isEmpty())
    }

    @Test fun `account switch while unregistering a device does not log out the new account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<Unit>>()
        devices.unregister = { pending.await() }
        vm.signOut()
        runCurrent()
        assertEquals(listOf(userA.uid), devices.unregisteredOwners)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        pending.complete(Result.success(Unit))
        runCurrent()
        assertTrue(auth.signOutOwners.isEmpty())
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    @Test fun `device unregister failure still allows local logout for the captured account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        devices.unregister = { Result.failure(IllegalStateException("offline")) }
        vm.signOut()
        runCurrent()
        assertEquals(listOf(userA.uid), auth.signOutOwners)
        assertEquals(AuthState.Guest, auth.authState.value)
    }

    @Test fun `switching accounts clears an old retry spinner and edit dialogs`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val vm = model()
        runCurrent()
        val pending = CompletableDeferred<Result<UserProfile>>()
        accounts.load = { pending.await() }
        vm.retryBackendSync()
        vm.openEditProfile()
        vm.openDeleteAccount()
        runCurrent()
        assertTrue(vm.authUiState.value.isLoading)
        accounts.load = { Result.success(profile(userB)) }
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertFalse(vm.authUiState.value.isLoading)
        assertFalse(vm.showEditProfileDialog.value)
        assertFalse(vm.showDeleteAccountDialog.value)
        pending.complete(Result.success(profile(userA)))
        runCurrent()
        assertEquals(userB.uid, vm.userProfile.value?.id)
    }

    private class Backups : CloudLibraryBackup {
        var calls = 0
        val owners = mutableListOf<String>()
        var work: suspend () -> Result<String> = { Result.success("done") }
        override suspend fun listBackups(expectedProfile: String) = Result.success(emptyList<CloudBackupSnapshot>())
        override suspend fun backup(expectedProfile: String): Result<String> { calls++; owners += expectedProfile; return work() }
        override suspend fun restore(expectedProfile: String, snapshotId: String?) = backup(expectedProfile)
        override suspend fun deleteBackup(expectedProfile: String, snapshotId: String?) = backup(expectedProfile)
    }

    @Test fun `a queued restore does not start under another account`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val cloud = Backups()
        val vm = model(cloud)
        runCurrent()
        vm.restoreLibrary("snapshot-of-a")
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertEquals(0, cloud.calls)
        assertFalse(vm.cloudBusy.value)
        assertNull(vm.cloudMessage.value)
    }

    @Test fun `late backup completion cannot overwrite another account cloud operation`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val cloud = Backups()
        val vm = model(cloud)
        runCurrent()
        val pendingA = CompletableDeferred<Result<String>>()
        cloud.work = { withContext(NonCancellable) { pendingA.await() } }
        vm.backupLibrary()
        runCurrent()
        assertTrue(vm.cloudBusy.value)
        auth.authState.value = AuthState.Authenticated(userB)
        runCurrent()
        assertFalse(vm.cloudBusy.value)
        assertNull(vm.cloudMessage.value)
        val pendingB = CompletableDeferred<Result<String>>()
        cloud.work = { pendingB.await() }
        vm.backupLibrary()
        runCurrent()
        val messageB = vm.cloudMessage.value
        pendingA.complete(Result.success("Backup of A finished"))
        runCurrent()
        assertTrue(vm.cloudBusy.value)
        assertEquals(messageB, vm.cloudMessage.value)
        pendingB.complete(Result.success("Backup of B finished"))
        runCurrent()
        assertFalse(vm.cloudBusy.value)
        assertEquals("Backup of B finished", vm.cloudMessage.value)
        assertEquals(listOf("ACCOUNT:qa-a", "ACCOUNT:qa-b"), cloud.owners)
    }

    @Test fun `unexpected cloud failure unlocks retry instead of leaving a spinner`() = runTest(dispatcher) {
        auth.authState.value = AuthState.Authenticated(userA)
        val cloud = Backups().apply { work = { error("QA connection failure") } }
        val vm = model(cloud)
        runCurrent()
        vm.backupLibrary()
        runCurrent()
        assertFalse(vm.cloudBusy.value)
        assertEquals("QA connection failure", vm.cloudMessage.value)
        cloud.work = { Result.success("retry succeeded") }
        vm.backupLibrary()
        runCurrent()
        assertEquals("retry succeeded", vm.cloudMessage.value)
    }
}
