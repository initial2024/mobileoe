package app.mobilemoe.chat.ui

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mobilemoe.chat.photos.PhotoCategory
import app.mobilemoe.chat.photos.PhotoEntry
import app.mobilemoe.chat.photos.PhotoOrganizer
import app.mobilemoe.chat.photos.PhotoRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotosScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { next -> next === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    DisposableEffect(activity) {
        val window = activity?.window
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val wasProtected = window?.let { it.attributes.flags and secure != 0 } ?: false
        window?.addFlags(secure)
        onDispose { if (!wasProtected) window?.clearFlags(secure) }
    }

    val organizer = remember(context) { PhotoOrganizer(context) }
    val scope = rememberCoroutineScope()
    var photos by remember { mutableStateOf<List<PhotoEntry>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    var readText by remember { mutableStateOf(true) }
    var task by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var duplicatesOnly by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<PhotoEntry?>(null) }
    var sourceMenu by remember { mutableStateOf(false) }
    val busy = task != null

    fun scan(uris: List<Uri>) {
        if (uris.isEmpty() || task != null) return
        val local = uris.filter(PhotoOrganizer::isLocalSource)
        if (local.isEmpty()) {
            feedback = "请选择手机或存储卡里的图片。"
            return
        }
        val batch = local.take(PhotoOrganizer.MAX_FILES)
        val useText = readText
        photos = emptyList()
        selected = emptySet()
        query = ""
        duplicatesOnly = false
        feedback = ""
        task = scope.launch {
            val seen = mutableMapOf<String, PhotoEntry>()
            var failed = 0
            try {
                for ((index, uri) in batch.withIndex()) {
                    progress = "正在整理 ${index + 1} / ${batch.size}"
                    try {
                        val photo = organizer.inspect(uri, useText, seen)
                        photos = photos + photo
                        if (photo.duplicateOf == null) {
                            selected = selected + uri
                            seen[photo.sha256] = photo
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed++
                    }
                }
                feedback = listOfNotNull(
                    if (local.size < uris.size) "已跳过非本机提供的图片。" else null,
                    if (local.size > batch.size) "本批已处理前 ${batch.size} 张。" else null,
                    if (failed > 0) "$failed 张图片打不开或超过大小上限。" else null
                ).joinToString(" ")
            } catch (_: CancellationException) {
                feedback = "已停止，已检查的图片仍可整理。"
            } finally {
                progress = ""
                task = null
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val clip = data.clipData
            val uris = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                else listOfNotNull(data.data)
            scan(uris.distinct())
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && task == null) {
            feedback = ""
            task = scope.launch {
                val images = try {
                    progress = "正在读取本机文件夹…"
                    organizer.imagesInFolder(uri)
                } catch (_: CancellationException) {
                    feedback = "已停止读取文件夹。"
                    emptyList()
                } catch (_: Exception) {
                    feedback = "无法读取所选位置，请选择本机图片文件夹。"
                    emptyList()
                } finally {
                    task = null
                    progress = ""
                }
                if (images.isEmpty() && feedback.isBlank()) feedback = "这个文件夹里没有可选图片。"
                if (images.isNotEmpty()) scan(images)
            }
        }
    }

    val destination = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && task == null) {
            val items = photos.filter { it.uri in selected }
            if (items.isNotEmpty()) {
                feedback = ""
                task = scope.launch {
                    var folderName: String? = null
                    var copied = 0
                    var failed = 0
                    try {
                        progress = "正在创建导出文件夹…"
                        val root = organizer.createExportRoot(uri)
                        folderName = withContext(Dispatchers.IO) { root.name } ?: "整理图片"
                        organizer.export(root, items) { done, errors ->
                            copied = done
                            failed = errors
                            progress = "正在导出 ${done + errors} / ${items.size}"
                        }
                        feedback = "已导出 $copied 张到「$folderName」。" +
                            if (failed > 0) " $failed 张导出失败。" else ""
                    } catch (_: CancellationException) {
                        feedback = if (folderName == null) "已取消导出。" else
                            "已停止。已完成的 $copied 张副本在「$folderName」。"
                    } catch (e: IllegalArgumentException) {
                        feedback = e.message ?: "请选择本机文件夹。"
                    } catch (_: Exception) {
                        feedback = "无法写入该位置。请另选一个本机文件夹。"
                    } finally {
                        progress = ""
                        task = null
                    }
                }
            }
        }
    }

    fun pickImages() {
        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        })
    }

    fun pickFolder() {
        folderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        })
    }

    fun close() {
        val active = task
        if (active != null) active.cancel() else onBack()
    }
    BackHandler(onBack = ::close)

    val duplicates = photos.count { it.duplicateOf != null }
    val ordered = remember(photos, query, duplicatesOnly) {
        photos.filter { photo ->
            (!duplicatesOnly || photo.duplicateOf != null) &&
                PhotoRules.matches(query, photo.name, photo.month, photo.category.label, photo.recognizedText)
        }.sortedWith(compareBy<PhotoEntry> { it.duplicateOf != null }.thenBy { it.category.ordinal }
            .thenByDescending { it.month }.thenBy { it.name })
    }
    val matchingOriginals = remember(photos, ordered) {
        val hashes = ordered.mapTo(HashSet()) { it.sha256 }
        photos.filter { it.duplicateOf == null && it.sha256 in hashes }.map { it.uri }.toSet()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("整理私人图片") },
                navigationIcon = {
                    IconButton(onClick = ::close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = if (busy) "停止" else "返回")
                    }
                },
                actions = {
                    if (photos.isNotEmpty()) Box {
                        TextButton(onClick = { sourceMenu = true }, enabled = !busy) { Text("换一批") }
                        DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                            DropdownMenuItem(text = { Text("选择图片") }, onClick = {
                                sourceMenu = false
                                pickImages()
                            })
                            DropdownMenuItem(text = { Text("选择文件夹") }, onClick = {
                                sourceMenu = false
                                pickFolder()
                            })
                            DropdownMenuItem(text = { Text(if (readText) "下批关掉文字识别" else "下批开启文字识别") },
                                onClick = {
                                    readText = !readText
                                    sourceMenu = false
                                })
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (photos.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("已选 ${selected.size} 张", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (busy) TextButton(onClick = { task?.cancel() }) { Text("停止") }
                        Button(
                            enabled = selected.isNotEmpty() && !busy,
                            onClick = {
                                destination.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                })
                            }
                        ) { Text("导出副本") }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "selection") {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (photos.isEmpty()) {
                        Text("按图片里的文字、文件名或月份找图。导出会创建副本，原图留在原处。",
                            style = MaterialTheme.typography.bodyMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = readText, onCheckedChange = { readText = it }, enabled = !busy)
                            Text("用离线文字识别建立索引", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (busy) {
                            TextButton(onClick = { task?.cancel() }) { Text("停止") }
                        } else {
                            Row {
                                TextButton(onClick = ::pickImages) { Text("选择图片") }
                                TextButton(onClick = ::pickFolder) { Text("选择文件夹") }
                            }
                        }
                    }
                    if (progress.isNotEmpty()) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(progress, style = MaterialTheme.typography.labelMedium)
                    }
                    if (feedback.isNotEmpty()) Text(feedback, style = MaterialTheme.typography.bodySmall)
                    if (photos.isNotEmpty()) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { if (it.length <= 120) query = it },
                            label = { Text("找图片") },
                            placeholder = { Text("含碳量、发票或 2026-12") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val count = ordered.size
                            Text("显示 $count / ${photos.size} 张", Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall)
                            if (duplicates > 0) {
                                FilterChip(selected = duplicatesOnly, onClick = { duplicatesOnly = !duplicatesOnly },
                                    label = { Text("重复 $duplicates 张") })
                            }
                        }
                        if (query.isNotBlank() && matchingOriginals.isNotEmpty()) {
                            TextButton(enabled = !busy, onClick = {
                                selected = matchingOriginals
                            }) { Text("只选搜索结果") }
                        }
                        if (ordered.isEmpty()) Text("当前批次没有匹配的图片。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            items(ordered, key = { it.uri.toString() }) { photo ->
                PhotoRow(
                    organizer = organizer,
                    photo = photo,
                    query = query,
                    checked = photo.uri in selected,
                    enabled = !busy,
                    onPreview = { preview = photo },
                    onCheck = { included ->
                        selected = if (included) selected + photo.uri else selected - photo.uri
                    },
                    onCategory = { category ->
                        photos = photos.map { if (it.uri == photo.uri) it.copy(category = category) else it }
                    }
                )
            }
        }
    }
    preview?.let { photo -> PhotoDetail(organizer, photo, onDismiss = { preview = null }) }
}

@Composable
private fun PhotoRow(
    organizer: PhotoOrganizer,
    photo: PhotoEntry,
    query: String,
    checked: Boolean,
    enabled: Boolean,
    onPreview: () -> Unit,
    onCheck: (Boolean) -> Unit,
    onCategory: (PhotoCategory) -> Unit
) {
    val thumbnail by produceState<ImageBitmap?>(null, photo.uri) {
        value = organizer.imagePreview(photo.uri)?.asImageBitmap()
    }
    val duplicate = photo.duplicateOf
    var menu by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val image = thumbnail
            Box(Modifier.size(52.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onPreview)
                .semantics { contentDescription = "预览 ${photo.name}" }) {
                if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f)) {
                Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (duplicate == null) "${photo.month} · ${photo.category.label}" else "重复 · $duplicate",
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall
                )
                PhotoRules.snippet(photo.recognizedText, query)?.let { match ->
                    Text(match, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (duplicate == null && enabled) Box {
                    TextButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = 2.dp)) {
                        Text("改分类", style = MaterialTheme.typography.labelSmall)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        PhotoCategory.entries.forEach { category ->
                            DropdownMenuItem(text = { Text(category.label) }, onClick = {
                                menu = false
                                onCategory(category)
                            })
                        }
                    }
                }
            }
            if (duplicate == null) {
                Checkbox(
                    checked = checked, onCheckedChange = onCheck, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "选择 ${photo.name}" }
                )
            }
        }
    }
}

@Composable
private fun PhotoDetail(organizer: PhotoOrganizer, photo: PhotoEntry, onDismiss: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, photo.uri) {
        value = organizer.imagePreview(photo.uri, 1024)?.asImageBitmap()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                image?.let { Image(it, contentDescription = photo.name,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp), contentScale = ContentScale.Fit) }
                if (photo.recognizedText.isNotBlank()) {
                    Text("识别文字", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(photo.recognizedText, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
