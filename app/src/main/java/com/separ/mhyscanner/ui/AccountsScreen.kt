package com.separ.mhyscanner.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.separ.mhyscanner.data.AccountStore
import com.separ.mhyscanner.model.Account
import com.separ.mhyscanner.network.MhyApiClient
import kotlinx.coroutines.launch

@Composable
fun AccountsScreen(
    accountStore: AccountStore,
    mhyApi: MhyApiClient
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts by accountStore.accounts.collectAsState()
    val settings by accountStore.settings.collectAsState()

    var showAddDialog by remember { mutableStateOf(false) }
    var editingNoteAccount by remember { mutableStateOf<Account?>(null) }
    var deletingAccount by remember { mutableStateOf<Account?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        if (accounts.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("还没有添加米游社官服账号", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "支持「粘贴 SToken Cookie」或「米游社 App 扫码登录」添加",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { showAddDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("添加账号")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(accounts, key = { it.uid }) { acc ->
                    val isSelected = acc.uid == settings.selectedAccountUid
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { accountStore.selectAccount(acc.uid) }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = acc.nickname,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "UID: ${acc.uid}" +
                                            if (acc.note.isNotBlank()) " · 备注: ${acc.note}" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        val ok = mhyApi.checkStokenValid(acc)
                                        Toast.makeText(
                                            context,
                                            if (ok) "${acc.nickname} SToken 有效" else "${acc.nickname} SToken 已失效！",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = "校验有效")
                                }
                                IconButton(onClick = { editingNoteAccount = acc }) {
                                    Icon(Icons.Default.Edit, contentDescription = "修改备注")
                                }
                                IconButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = ClipData.newPlainText("mhy_cookie", acc.toCookieString()).apply {
                                        description.extras = PersistableBundle().apply {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                            } else {
                                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                                            }
                                        }
                                    }
                                    cm.setPrimaryClip(clip)
                                    Toast.makeText(context, "已复制 Cookie（已标记敏感内容）", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "复制 Cookie")
                                }
                                IconButton(onClick = { deletingAccount = acc }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除账号",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }

        FloatingActionButton(
            onClick = { showAddDialog = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = "添加账号")
        }
    }

    if (showAddDialog) {
        AddAccountDialog(
            mhyApi = mhyApi,
            onAccountAdded = { account ->
                accountStore.upsertAccount(account, selectNow = true)
                showAddDialog = false
                Toast.makeText(context, "已添加账号 ${account.nickname}", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showAddDialog = false }
        )
    }

    editingNoteAccount?.let { acc ->
        var noteText by remember(acc.uid) { mutableStateOf(acc.note) }
        AlertDialog(
            onDismissRequest = { editingNoteAccount = null },
            title = { Text("修改备注 · ${acc.nickname}") },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    singleLine = true,
                    label = { Text("备注名（如：大号 / 抽卡号）") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    accountStore.updateNote(acc.uid, noteText)
                    editingNoteAccount = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingNoteAccount = null }) { Text("取消") }
            }
        )
    }

    deletingAccount?.let { acc ->
        AlertDialog(
            onDismissRequest = { deletingAccount = null },
            title = { Text("删除账号") },
            text = { Text("确认删除账号 ${acc.nickname} (UID ${acc.uid})？") },
            confirmButton = {
                Button(onClick = {
                    accountStore.deleteAccount(acc.uid)
                    deletingAccount = null
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingAccount = null }) { Text("取消") }
            }
        )
    }
}
