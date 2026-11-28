package com.nocap.app.presentation.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextStyle
import com.nocap.app.core.designsystem.languageFontFamily
import androidx.compose.ui.window.Dialog
import com.nocap.app.core.localization.Text
import com.nocap.app.data.folders.LibraryFolderRepository
import com.nocap.app.data.folders.LibraryFolderProjection
import com.nocap.app.data.sync.Profiles
import com.nocap.app.domain.model.LibraryBook
import com.nocap.app.domain.model.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
private fun FolderContentText(value: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, maxLines: Int = Int.MAX_VALUE) {
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    MaterialText(value, modifier = modifier, style = style, maxLines = maxLines, fontFamily = languageFontFamily(value, locale))
}

/** Online folder view deliberately keeps its cursor and state separate from sync engine. */
@Composable
fun LibraryFoldersDialog(books: List<LibraryBook>, onClose: () -> Unit, onRead: (String) -> Unit) {
    val context = LocalContext.current
    val repo = remember { LibraryFolderRepository(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val profile by Profiles.active.collectAsState()
    var snapshot by remember(profile) { mutableStateOf<LibraryFolderRepository.Snapshot?>(null) }
    var folderId by remember(profile) { mutableStateOf<String?>(null) }
    var moving by remember(profile) { mutableStateOf<LibraryBook?>(null) }
    var busy by remember(profile) { mutableStateOf(false) }
    var movingInFlight by remember(profile) { mutableStateOf(false) }
    var error by remember(profile) { mutableStateOf<String?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    DisposableEffect(profile) {
        onDispose { generation++; activeJob?.cancel(); activeJob = null }
    }
    fun close() {
        generation++
        activeJob?.cancel()
        onClose()
    }
    fun reload() {
        val requestProfile = profile
        val requestGeneration = ++generation
        activeJob?.cancel()
        activeJob = scope.launch {
            busy = true; error = null
            try {
                val refreshed = repo.fetch(requestProfile)
                if (Profiles.active.value == requestProfile && generation == requestGeneration) {
                    snapshot = refreshed
                    folderId?.let { currentFolder -> if (currentFolder !in refreshed.folders) folderId = null }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (Profiles.active.value == requestProfile && generation == requestGeneration) { snapshot = null; error = "Không tải được thư mục. Kiểm tra kết nối rồi thử lại." }
            } finally {
                if (Profiles.active.value == requestProfile && generation == requestGeneration) busy = false
            }
        }
    }
    fun move(bookId: String, destination: String?) {
        val requestProfile = profile
        val requestGeneration = ++generation
        activeJob?.cancel()
        activeJob = scope.launch {
            busy = true; movingInFlight = true; error = null; moving = null
            try {
                val refreshed = repo.move(requestProfile, bookId, destination)
                if (Profiles.active.value == requestProfile && generation == requestGeneration) snapshot = refreshed
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (Profiles.active.value == requestProfile && generation == requestGeneration) { snapshot = null; error = "Không xác nhận được kết quả. Hãy tải lại trước khi thử lại." }
            } finally {
                if (Profiles.active.value == requestProfile && generation == requestGeneration) { busy = false; movingInFlight = false }
            }
        }
    }
    LaunchedEffect(profile) { if (profile.startsWith("ACCOUNT:")) reload() }
    val data = snapshot
    val folders = remember(data) { LibraryFolderProjection.normalize(data?.folders.orEmpty()) }
    val visibleFolders = folders.values.filter { it.parentId == folderId }.sortedBy { it.name.lowercase() }
    val bookIds = remember(books) { books.map { it.book.id }.toSet() }
    val visibleBooks = books.filter { book ->
        val location = data?.locations?.get(book.book.id)?.takeUnless { it.deleted }
        val isPrivate = book.book.categoryId == "imported" || book.book.fileUrl.startsWith("nocap-private:")
        if (!LibraryFolderProjection.isShelfMember(isPrivate, book.downloadedBook.downloadStatus == DownloadStatus.COMPLETED,
                book.isFavorite, book.readingProgress != null, location != null)) return@filter false
        val raw = location?.folderId
        val resolved = raw?.takeIf { folders.containsKey(it) }
        resolved == folderId
    }
    val missingBooks = data?.locations?.values?.count { location ->
        !location.deleted && location.bookId !in bookIds &&
            location.folderId?.takeIf { folders.containsKey(it) } == folderId
    } ?: 0
    Dialog(onDismissRequest = { close() }) {
        Surface(shape = MaterialTheme.shapes.large, tonalElevation = 4.dp) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Thư mục tủ sách", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    IconButton(onClick = { reload() }, enabled = !busy && profile.startsWith("ACCOUNT:")) { Icon(Icons.Default.Refresh, contentDescription = com.nocap.app.core.localization.localize("Tải lại")) }
                }
                Text("Cần kết nối mạng. Thư mục được đồng bộ với Web.", style = MaterialTheme.typography.bodySmall)
                Text("Thư mục chỉ lưu vị trí. Tài liệu riêng cần được tải lên và đồng bộ để mở trên thiết bị khác.", style = MaterialTheme.typography.bodySmall)
                if (!profile.startsWith("ACCOUNT:")) Text("Đăng nhập để xem thư mục đồng bộ.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (movingInFlight) Text("Đóng không hoàn tác thao tác đã gửi. Mở lại để kiểm tra kết quả.", style = MaterialTheme.typography.bodySmall)
                if (folderId != null) TextButton(onClick = { folderId = folders[folderId]?.parentId }, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Thư mục cha")
                }
                if (folderId == null) Text("Tủ sách", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                else FolderContentText(folders[folderId]?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                if (data != null) {
                    LazyColumn(Modifier.weight(1f)) {
                        items(visibleFolders, key = { "folder:" + it.id }) { folder ->
                            ListItem(headlineContent = { FolderContentText(folder.name) }, leadingContent = { Icon(LibraryFolderIcon, null) }, modifier = Modifier.clickable(enabled = !busy) { folderId = folder.id })
                            HorizontalDivider()
                        }
                        items(visibleBooks, key = { "book:" + it.book.id }) { book ->
                            ListItem(headlineContent = { FolderContentText(book.book.displayTitle) }, supportingContent = { FolderContentText(book.book.displayAuthor) }, trailingContent = {
                                TextButton(onClick = { moving = book }, enabled = !busy) { Text("Chuyển") }
                            }, modifier = Modifier.clickable(enabled = !busy) { onClose(); onRead(book.book.id) })
                            HorizontalDivider()
                        }
                        if (missingBooks > 0) item {
                            Text("Một số tài liệu chưa có thông tin trên thiết bị. Hãy đồng bộ tủ sách rồi kiểm tra lại.", modifier = Modifier.padding(vertical = 16.dp))
                        }
                        if (visibleFolders.isEmpty() && visibleBooks.isEmpty() && missingBooks == 0) item { Text("Chưa có tài liệu trên thiết bị trong thư mục này.", modifier = Modifier.padding(vertical = 16.dp)) }
                    }
                } else Spacer(Modifier.weight(1f))
                TextButton(onClick = { close() }, modifier = Modifier.fillMaxWidth()) { Text("Đóng") }
            }
        }
    }
    moving?.let { book ->
        AlertDialog(onDismissRequest = { if (!busy) moving = null }, title = { Text("Chuyển tài liệu") }, text = {
            Column {
                FolderContentText(book.book.displayTitle, maxLines = 2)
                Text("Chọn thư mục đích. Chỉ vị trí được chuyển; tài liệu riêng phải tải lên và đồng bộ để có trên Web.", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 350.dp)) {
                    item { TextButton(onClick = { move(book.book.id, null) }, enabled = !busy) { Text("Tủ sách (gốc)") } }
                    items(folders.values.sortedBy { LibraryFolderProjection.path(folders, it.id).joinToString(" / ") { part -> part.name }.lowercase() }, key = { it.id }) { folder ->
                        TextButton(onClick = { move(book.book.id, folder.id) }, enabled = !busy) { FolderContentText(LibraryFolderProjection.path(folders, folder.id).joinToString(" / ") { it.name }) }
                    }
                }
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { moving = null }, enabled = !busy) { Text("Hủy") } })
    }
}
