package com.dskapp.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dskapp.data.chat.ConversationEntity

/**
 * Chat history pane. Used as the modal drawer on phones and as a permanent side pane on
 * tablets, exactly like ChatGPT's responsive layout.
 */
@Composable
fun ConversationDrawer(
    conversations: List<ConversationEntity>,
    selectedId: Long,
    onSelect: (Long) -> Unit,
    onNewChat: () -> Unit,
    onDelete: (Long) -> Unit,
    onTogglePin: (ConversationEntity) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenBookmarks: () -> Unit = {},
    onOpenSchedule: () -> Unit = {},
    onOpenTools: () -> Unit = {},
    folders: FolderActions = FolderActions()
) {
    var deleting by rememberSaveable { mutableStateOf<Long?>(null) }
    var renaming by rememberSaveable { mutableStateOf<Long?>(null) }
    var moving by rememberSaveable { mutableStateOf<Long?>(null) }
    var folderMenu by rememberSaveable { mutableStateOf<String?>(null) }
    val closed = rememberSaveable(saver = listSaver<SnapshotStateList<String>, String>({ it.toList() }, { it.toMutableStateList() })) { mutableStateListOf<String>() }
    val names = remember(conversations) { conversations.mapNotNull { it.folder }.distinct().sorted() }

    Surface(
        modifier = modifier.fillMaxHeight(),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                )
                .padding(horizontal = 10.dp, vertical = 12.dp)
        ) {
            OutlinedButton(
                onClick = onNewChat,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("새 채팅")
            }

            Spacer(Modifier.size(12.dp))

            Text(
                text = "최근 대화",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                fun rows(list: List<ConversationEntity>) = items(list, key = { it.id }) { conversation ->
                    ConversationRow(
                        conversation = conversation,
                        selected = conversation.id == selectedId,
                        onClick = { onSelect(conversation.id) },
                        onDelete = { deleting = conversation.id },
                        onTogglePin = { onTogglePin(conversation) },
                        onRename = { renaming = conversation.id },
                        onMove = { moving = conversation.id }
                    )
                }
                names.forEach { name ->
                    val inside = conversations.filter { it.folder == name }
                    item(key = "folder:$name") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { if (!closed.remove(name)) closed += name }.padding(start = 8.dp)
                        ) {
                            Icon(
                                if (name in closed) Icons.Filled.Folder else Icons.Filled.FolderOpen,
                                contentDescription = if (name in closed) "폴더 펼치기" else "폴더 접기", modifier = Modifier.size(18.dp)
                            )
                            Text(
                                "$name (${inside.size})", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(start = 8.dp)
                            )
                            IconButton(onClick = { folderMenu = name }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "폴더 메뉴", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (name !in closed) rows(inside)
                }
                rows(conversations.filter { it.folder == null })
            }

            Spacer(Modifier.size(8.dp))

            NavigationDrawerItem(
                label = { Text("검색") },
                icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                selected = false,
                onClick = onOpenSearch,
                modifier = Modifier.fillMaxWidth()
            )

            NavigationDrawerItem(
                label = { Text("즐겨찾기") },
                icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                selected = false,
                onClick = onOpenBookmarks,
                modifier = Modifier.fillMaxWidth()
            )

            NavigationDrawerItem(
                label = { Text("예약 작업") },
                icon = { Icon(Icons.Filled.Schedule, contentDescription = null) },
                selected = false,
                onClick = onOpenSchedule,
                modifier = Modifier.fillMaxWidth()
            )

            NavigationDrawerItem(
                label = { Text("도구 모음") },
                icon = { Icon(Icons.Filled.Apps, contentDescription = null) },
                selected = false,
                onClick = onOpenTools,
                modifier = Modifier.fillMaxWidth()
            )

            NavigationDrawerItem(
                label = { Text("설정") },
                icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                selected = false,
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    conversations.firstOrNull { it.id == deleting }?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("대화를 지울까요?") },
            text = { Text("'${target.title}' 대화와 그 첨부파일이 지워지며 되돌릴 수 없습니다. 파일 보관함의 파일은 남습니다.") },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(target.id) }) { Text("지우기") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("취소") } }
        )
    }
    conversations.firstOrNull { it.id == renaming }?.let { target ->
        NameDialog("대화 이름 바꾸기", "이름", target.title, "", { renaming = null }) { folders.onRename(target.id, it) }
    }
    conversations.firstOrNull { it.id == moving }?.let { target ->
        NameDialog("폴더로 옮기기", "새 폴더 이름", "", "", { moving = null }, extra = {
            Column(modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                if (target.folder != null) TextButton(onClick = { folders.onMove(target.id, null); moving = null }) { Text("폴더에서 꺼내기") }
                names.filter { it != target.folder }.forEach { name ->
                    TextButton(onClick = { folders.onMove(target.id, name); moving = null }) { Text("📁 $name") }
                }
            }
        }) { folders.onMove(target.id, it) }
    }
    folderMenu?.let { name ->
        NameDialog("폴더 '$name'", "폴더 이름", name, "", { folderMenu = null }, extra = {
            TextButton(onClick = { folders.onRenameFolder(name, null); folderMenu = null }) { Text("폴더 없애기 (대화는 남습니다)") }
        }) { folders.onRenameFolder(name, it) }
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationEntity,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    NavigationDrawerItem(
        label = {
            Text(
                text = conversation.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        selected = selected,
        onClick = onClick,
        badge = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (conversation.isPinned) {
                    Icon(
                        Icons.Filled.PushPin,
                        contentDescription = "고정됨",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "대화 메뉴",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        @Composable
                        fun item(text: String, action: () -> Unit) = DropdownMenuItem(text = { Text(text) }, onClick = { menu = false; action() })
                        item(if (conversation.isPinned) "고정 풀기" else "맨 위에 고정", onTogglePin)
                        item("이름 바꾸기", onRename)
                        item("폴더로 옮기기", onMove)
                        item("삭제", onDelete)
                    }
                }
            }
        },
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.surface,
            unselectedContainerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

/** Changes to how threads are sorted; kept together so the chat screen only passes them on. */
class FolderActions(
    val onRename: (id: Long, title: String) -> Unit = { _, _ -> },
    val onMove: (id: Long, folder: String?) -> Unit = { _, _ -> },
    /** A null name takes the threads out of the folder; they are not deleted. */
    val onRenameFolder: (from: String, to: String?) -> Unit = { _, _ -> }
)

@Composable
private fun NameDialog(title: String, label: String, initial: String, hint: String, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}, onConfirm: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                extra()
                OutlinedTextField(value = text, onValueChange = { text = it.take(80) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onConfirm(text.trim()); onDismiss() }) { Text("확인") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}
