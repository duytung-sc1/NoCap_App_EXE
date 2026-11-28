package com.nocap.app.presentation.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nocap.app.core.database.AppDatabase
import com.nocap.app.core.database.entity.CatalogBookEntity
import com.nocap.app.core.database.entity.HighlightEntity
import com.nocap.app.core.localization.Text
import com.nocap.app.core.localization.localize
import com.nocap.app.core.designsystem.languageInputTextStyle
import com.nocap.app.core.designsystem.languageFontFamily
import com.nocap.app.data.research.ResearchRepository
import com.nocap.app.data.research.ResearchSnapshot
import com.nocap.app.data.sync.Profiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class TopicNote(val annotation: HighlightEntity, val book: CatalogBookEntity)

/** User-authored text is never passed through the UI translation dictionary. */
@Composable
private fun UserContentText(value: String, maxLines: Int = Int.MAX_VALUE) {
    val locales=LocalConfiguration.current.locales
    val tag=if(locales.isEmpty) "en" else locales[0].toLanguageTag()
    MaterialText(text=value,fontFamily=languageFontFamily(value,tag),maxLines=maxLines)
}

@Composable
fun KnowledgeTopics(onOpen: (String, String?) -> Unit) {
    val context=LocalContext.current
    val profile by Profiles.active.collectAsState()
    val repo=remember(profile) { ResearchRepository(context,profile) }
    val scope=rememberCoroutineScope()
    var data by remember(profile) { mutableStateOf(ResearchSnapshot(emptyList(),emptyList(),0,0)) }
    var notes by remember(profile) { mutableStateOf<List<TopicNote>>(emptyList()) }
    var busy by remember(profile) { mutableStateOf(false) }
    var error by remember(profile) { mutableStateOf<String?>(null) }
    var opened by remember(profile) { mutableStateOf(false) }
    var selectedId by remember(profile) { mutableStateOf<String?>(null) }
    var showCreate by remember(profile) { mutableStateOf(false) }
    var showPicker by remember(profile) { mutableStateOf(false) }
    var showConflictResolution by remember(profile) { mutableStateOf(false) }
    var showRename by remember(profile) { mutableStateOf(false) }

    suspend fun refresh(sync: Boolean) {
        busy=true; error=null
        try {
            data=repo.snapshot()
            notes=withContext(Dispatchers.IO) {
                val db=AppDatabase.getInstance(context,profile)
                val books=db.catalogDao().getAllBooks().associateBy { it.id }
                db.highlightDao().getAllHighlights().mapNotNull { h -> books[h.bookId]?.let { TopicNote(h,it) } }
            }
            if(sync && profile!=Profiles.LOCAL) { repo.sync(); data=repo.snapshot() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error=e.message ?: "Không thể đồng bộ chủ đề"
            runCatching { repo.snapshot() }.onSuccess { data=it }
        } finally { busy=false }
    }
    LaunchedEffect(profile) { refresh(true) }
    fun execute(block: suspend () -> Unit) { scope.launch { busy=true; error=null; try { block(); refresh(true) } catch(e: CancellationException) { busy=false; throw e } catch(e: Exception) { error=e.message ?: "Không thể lưu thay đổi"; busy=false } } }

    Card(modifier=Modifier.fillMaxWidth(), shape=RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Chủ đề kiến thức",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            Text("Gom ghi chú từ nhiều tài liệu và mở lại nguồn gốc.",style=MaterialTheme.typography.bodySmall)
            if (profile==Profiles.LOCAL) Text("Chủ đề được lưu trên thiết bị này.",style=MaterialTheme.typography.bodySmall)
            else if(data.conflicts>0) Text("Có thay đổi xung đột chưa đồng bộ. Dữ liệu trên máy vẫn được giữ.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            else if(data.pending>0) Text("Có thay đổi đang chờ đồng bộ.",style=MaterialTheme.typography.bodySmall)
            error?.let { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                // Reading cached topics remains available during a slow or offline sync.
                Button(onClick={ opened=true }) { Text("Mở chủ đề") }
                if(profile!=Profiles.LOCAL) OutlinedButton(onClick={ scope.launch { refresh(true) } },enabled=!busy) { Icon(Icons.Default.Refresh,contentDescription=null); Spacer(Modifier.width(4.dp)); Text("Đồng bộ chủ đề") }
            }
            if(data.conflicts>0) TextButton(onClick={showConflictResolution=true},enabled=!busy) { Text("Giải quyết xung đột") }
            if(busy) Text(if(profile==Profiles.LOCAL) "Đang tải chủ đề…" else "Đang đồng bộ chủ đề…",style=MaterialTheme.typography.bodySmall)
        }
    }
    if(showConflictResolution) AlertDialog(onDismissRequest={showConflictResolution=false},title={Text("Giải quyết xung đột")},text={Text("Dùng bản trên máy chủ sẽ bỏ các thay đổi chủ đề đang xung đột trên thiết bị này. Ghi chú gốc không bị xóa.")},confirmButton={TextButton(onClick={showConflictResolution=false; execute { repo.acceptServerConflicts() }}) { Text("Dùng bản trên máy chủ") }},dismissButton={TextButton(onClick={showConflictResolution=false}) {Text("Hủy")}})

    if(opened) {
        val selected=data.topics.find { it.id==selectedId }
        AlertDialog(onDismissRequest={ opened=false; selectedId=null }, title={ if(selected==null) Text("Chủ đề kiến thức") else UserContentText(selected.name) }, text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp), modifier=Modifier.fillMaxWidth()) {
                error?.let { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
                if(selected==null) {
                    if(data.topics.isEmpty()) Text("Chưa có chủ đề nào.")
                    LazyColumn(modifier=Modifier.heightIn(max=380.dp)) {
                        items(data.topics,key={ it.id }) { topic ->
                            ListItem(headlineContent={ UserContentText(topic.name) }, supportingContent={ Text("${data.memberships.count { it.topicId==topic.id }}") },modifier=Modifier.clickable { selectedId=topic.id })
                        }
                    }
                    OutlinedButton(onClick={ showCreate=true },enabled=!busy) { Icon(Icons.Default.Add,contentDescription=null); Text("Tạo chủ đề") }
                } else {
                    val membership=data.memberships.filter { it.topicId==selected.id }.distinctBy { it.annotationId }
                    if(membership.isEmpty()) Text("Chưa có ghi chú trong chủ đề này.")
                    LazyColumn(modifier=Modifier.heightIn(max=380.dp)) {
                        items(membership,key={ it.id }) { m ->
                            val note=notes.find { it.annotation.id==m.annotationId }
                            if(note==null) ListItem(headlineContent={ Text("Ghi chú chưa có trên thiết bị") },supportingContent={ Text("Đồng bộ tài liệu và ghi chú trong Cài đặt, rồi mở lại Ghi nhớ.") }, trailingContent={ IconButton(onClick={ execute { repo.removeNote(selected.id,m.annotationId) } },enabled=!busy) { Icon(Icons.Default.Close,contentDescription=localize("Gỡ ghi chú")) } })
                            else ListItem(headlineContent={ UserContentText(note.annotation.note?.takeIf { it.isNotBlank() } ?: note.annotation.text,maxLines=2) }, supportingContent={ UserContentText(note.book.userTitleOverride ?: note.book.title,maxLines=1) }, modifier=Modifier.clickable { opened=false; onOpen(note.book.id,note.annotation.locatorJson) }, trailingContent={ IconButton(onClick={ execute { repo.removeNote(selected.id,m.annotationId) } },enabled=!busy) { Icon(Icons.Default.Close,contentDescription=localize("Gỡ ghi chú")) } })
                        }
                    }
                    OutlinedButton(onClick={ showPicker=true },enabled=!busy) { Icon(Icons.Default.Add,contentDescription=null); Text("Thêm ghi chú") }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={showRename=true},enabled=!busy) {Text("Đổi tên")}
                    }
                    Text(if(profile==Profiles.LOCAL) "Chưa hỗ trợ xóa chủ đề cục bộ." else "Để xóa chủ đề, hãy dùng NoCap Web.",style=MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton={ TextButton(onClick={ if(selected!=null) selectedId=null else opened=false }) { Text(if(selected!=null) "Quay lại" else "Đóng") } })
    }
    if(showRename) {
        val topic=data.topics.find { it.id==selectedId }
        var name by remember(topic?.id) { mutableStateOf(topic?.name ?: "") }
        AlertDialog(onDismissRequest={showRename=false},title={Text("Đổi tên chủ đề")},text={OutlinedTextField(value=name,onValueChange={name=it},label={Text("Tên chủ đề")},singleLine=true,textStyle=languageInputTextStyle(name))},confirmButton={TextButton(onClick={showRename=false; if(topic!=null) execute { repo.renameTopic(topic.id,name) }},enabled=topic!=null && name.isNotBlank()&&!busy) {Text("Lưu")}},dismissButton={TextButton(onClick={showRename=false}) {Text("Hủy")}})
    }
    if(showCreate) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest={showCreate=false},title={Text("Tạo chủ đề")},text={ OutlinedTextField(value=name,onValueChange={name=it},label={Text("Tên chủ đề")},singleLine=true,textStyle=languageInputTextStyle(name)) },confirmButton={ TextButton(onClick={ showCreate=false; execute { repo.createTopic(name) } },enabled=name.isNotBlank()&&!busy) { Text("Tạo") } },dismissButton={TextButton(onClick={showCreate=false}){Text("Hủy")}})
    }
    if(showPicker) {
        val topicId=selectedId
        var query by remember { mutableStateOf("") }
        val present=data.memberships.filter { it.topicId==topicId }.map { it.annotationId }.toSet()
        val eligible=notes.filter { it.annotation.id !in present && (query.isBlank() || (it.annotation.text+" "+(it.annotation.note ?: "")+" "+it.book.title).contains(query,ignoreCase=true)) }
        AlertDialog(onDismissRequest={showPicker=false},title={Text("Thêm ghi chú")},text={ Column {
            error?.let { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
            OutlinedTextField(value=query,onValueChange={query=it},label={Text("Tìm trong ghi chú")},singleLine=true,textStyle=languageInputTextStyle(query))
            if(eligible.isEmpty()) Text("Không có ghi chú phù hợp.")
            LazyColumn(modifier=Modifier.heightIn(max=360.dp)) { items(eligible,key={it.annotation.id}) { note ->
                ListItem(headlineContent={UserContentText(note.annotation.note?.takeIf { it.isNotBlank() } ?: note.annotation.text,maxLines=2)},supportingContent={UserContentText(note.book.userTitleOverride ?: note.book.title,maxLines=1)},modifier=Modifier.clickable(enabled=!busy) { if(topicId!=null) execute {
                    val stillExists=withContext(Dispatchers.IO) { AppDatabase.getInstance(context,profile).highlightDao().getHighlightById(note.annotation.id)!=null }
                    check(stillExists) { "Ghi chú không còn trên thiết bị; hãy làm mới danh sách" }
                    repo.addNote(topicId,note.annotation.id)
                } })
            } }
        } },confirmButton={TextButton(onClick={showPicker=false}) {Text("Xong")}})
    }
}
