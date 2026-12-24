package app.maoyankanshu.novel.selfuse

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.maoyankanshu.novel.selfuse.ui.reader.Chapter
import app.maoyankanshu.novel.selfuse.ui.reader.ChapterIndexStore
import app.maoyankanshu.novel.selfuse.ui.theme.BiqugeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Compose local search / local import (personal-use build).
 *
 * Manifest: [Intent.ACTION_VIEW] (`content://` / `file://` TXT·EPUB),
 * [Intent.ACTION_SEND] and [Intent.ACTION_SEND_MULTIPLE] ([Intent.EXTRA_STREAM]
 * single Uri or ArrayList, capped at [ImportIntentUris.MAX_URIS]).
 * [EXTRA_IMPORT] = `"open_import"` — open SAF picker on launch ([AppIntents.importLocal]).
 * [onNewIntent] handles further shares while [singleTop].
 *
 * Local shelf filter and SAF/share import run on [rememberCoroutineScope] as
 * tracked [Job]s. User cancel, back, or leaving composition cancel those Jobs;
 * [CancellationException] is rethrown and **not** shown as search/import failure
 * (no fail Toast / error liveRegion). Activity already `finishing`/`destroyed`
 * skips Toast / state ([canAcceptUi]).
 *
 * Online import paths (Wikisource / HTTPS direct link / web article) and the
 * release privacy-consent gate were removed for the personal offline build.
 * Large TXT files import via streaming transcode ([LocalBookImport.fromUriToFile]).
 */
class SearchActivity : ComponentActivity() {

    private var intentUrisState = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Consume share/open-with URIs and the picker extra only on first creation;
        // recreation (rotation / uiMode) must not re-import the same intent.
        val firstCreation = savedInstanceState == null
        val openImport = firstCreation && (intent?.getBooleanExtra(EXTRA_IMPORT, false) ?: false)
        if (firstCreation) applyImportIntent(intent)

        setContent {
            // Observe share / open-with URIs so SEND and onNewIntent recompose SearchScreen.
            val sharedUris by intentUrisState
            BiqugeTheme(
                darkTheme = ReaderPreferences.get(this).nightMode(),
            ) {
                SearchScreen(
                    openImportOnStart = openImport,
                    initialUris = sharedUris,
                    onClose = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyImportIntent(intent)
    }

    private fun applyImportIntent(intent: Intent?) {
        val uris = extractUrisFromIntent(intent)
        ImportIntentUris.takeReadPermissionsIfPossible(this, intent, uris)
        intentUrisState.value = uris
    }

    companion object {
        /** Historical extra used by [AppIntents.importLocal] / [ImportIntentUris.EXTRA_IMPORT]. */
        const val EXTRA_IMPORT: String = ImportIntentUris.EXTRA_IMPORT

        fun extractUriFromIntent(intent: Intent?): Uri? = ImportIntentUris.extractUri(intent)

        fun extractUrisFromIntent(intent: Intent?): List<Uri> = ImportIntentUris.extractUris(intent)
    }
}

private sealed interface SearchListState {
    data object LocalLoading : SearchListState
    data class LocalBooks(val books: List<Book>) : SearchListState
    data class Message(val text: String) : SearchListState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchScreen(
    openImportOnStart: Boolean,
    initialUris: List<Uri>,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val keyboardController = LocalSoftwareKeyboardController.current
    // Cancelled when SearchScreen leaves composition (back / finish / process death path).
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var libraryVersion by remember { mutableIntStateOf(0) }
    var searchToken by remember { mutableIntStateOf(0) }
    var listState by remember { mutableStateOf<SearchListState>(SearchListState.LocalBooks(emptyList())) }
    var localImporting by remember { mutableStateOf(false) }
    var importErrorMessage by remember { mutableStateOf<String?>(null) }
    // One-shot flag: LaunchedEffect(pendingPicker) re-ran when flipping true→false and
    // could open the SAF document picker twice on EXTRA_IMPORT startup.
    var autoOpenPickerDone by remember { mutableStateOf(false) }
    var localImportJob by remember { mutableStateOf<Job?>(null) }
    var localSearchJob by remember { mutableStateOf<Job?>(null) }

    val isBusy = listState is SearchListState.LocalLoading || localImporting

    val localDefault = stringResource(R.string.search_local_default_name)
    val authorEpub = stringResource(R.string.search_local_author_epub)
    val authorTxt = stringResource(R.string.search_local_author_txt)
    val emptyLocal = stringResource(R.string.search_empty)
    val localLoadingLabel = stringResource(R.string.search_local_loading)
    val localImportingLabel = stringResource(R.string.search_importing_local)
    val searchClearCd = stringResource(R.string.search_clear_cd)
    val cancelLocalLabel = stringResource(R.string.search_cancel_local)
    val cancelLocalCd = stringResource(R.string.search_cancel_local_cd)

    fun clearBusyFlagsKeepingList() {
        localImporting = false
        localImportJob = null
        localSearchJob = null
        if (listState is SearchListState.LocalLoading) {
            // Drop loading sentinel so UI is not stuck busy after soft cancel.
            listState = SearchListState.LocalBooks(emptyList())
        }
    }

    fun refreshLocal() {
        if (localImporting) return
        importErrorMessage = null
        localSearchJob?.cancel()
        val currentToken = ++searchToken
        val term = query.trim().lowercase()
        listState = SearchListState.LocalLoading
        localSearchJob = scope.launch {
            try {
                val books = withContext(Dispatchers.IO) {
                    // Title/author filter only — no need to decode multi‑MB bodies.
                    LibraryStore.getForListing(context).booksForListing().filter { book ->
                        term.isEmpty() ||
                            book.title.lowercase().contains(term) ||
                            book.author.lowercase().contains(term)
                    }
                }
                if (!activity.canAcceptUi()) return@launch
                if (currentToken == searchToken) {
                    listState = if (books.isEmpty()) {
                        SearchListState.Message(emptyLocal)
                    } else {
                        SearchListState.LocalBooks(books)
                    }
                }
            } catch (cancel: CancellationException) {
                // Superseded search or leave: never treat as failure UI.
                if (activity.canAcceptUi() && currentToken == searchToken) {
                    if (listState is SearchListState.LocalLoading) {
                        listState = SearchListState.LocalBooks(emptyList())
                    }
                    localSearchJob = null
                }
                throw cancel
            }
        }
    }

    fun cancelActiveWork(leave: Boolean) {
        val abortedListLoad = listState is SearchListState.LocalLoading
        localImportJob?.cancel()
        localSearchJob?.cancel()
        clearBusyFlagsKeepingList()
        if (leave) {
            onClose()
            return
        }
        // Soft cancel of an in-flight list load: restore local shelf.
        if (abortedListLoad && activity.canAcceptUi()) {
            importErrorMessage = null
            refreshLocal()
        }
    }

    LaunchedEffect(libraryVersion) { refreshLocal() }

    // Returning from book detail (delete / edit) must refresh the local result list;
    // otherwise a deleted book keeps showing here with no way to remove it.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var skipFirstResume = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (skipFirstResume) {
                    skipFirstResume = false
                } else {
                    libraryVersion++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (localImporting) return
        localImporting = true
        importErrorMessage = null
        localImportJob = scope.launch {
            var ok = 0
            var fail = 0
            var lastTitle: String? = null
            var lastErrorOversized = false
            try {
                for (uri in uris) {
                    ensureActive()
                    try {
                        val title = withContext(Dispatchers.IO) {
                            val rawName = LocalBookImport.queryDisplayName(context, uri)
                            val mime = LocalBookImport.queryMimeType(context, uri)
                            if (LocalBookImport.isEpub(rawName, mime)) {
                                val res = LocalBookImport.fromUri(
                                    context = context,
                                    uri = uri,
                                    defaultName = localDefault,
                                    authorEpub = authorEpub,
                                    authorTxt = authorTxt,
                                )
                                val bookId = LibraryStore.get(context).add(
                                    res.title,
                                    res.author,
                                    res.text,
                                    res.coverBytes,
                                )
                                if (res.outline.isNotEmpty()) {
                                    ChapterIndexStore.saveAuthoritative(
                                        context,
                                        bookId,
                                        res.text,
                                        res.outline.map { Chapter(it.title, it.start, it.level) },
                                    )
                                }
                                res.title
                            } else {
                                // Streaming transcode: O(buffer) memory even for very large TXT.
                                val res = LocalBookImport.fromUriToFile(
                                    context = context,
                                    uri = uri,
                                    defaultName = localDefault,
                                    authorTxt = authorTxt,
                                )
                                try {
                                    LibraryStore.get(context).addFile(res.title, res.author, res.file, null)
                                } finally {
                                    // addFile moves the file; clean up if it is still around.
                                    if (res.file.exists()) res.file.delete()
                                }
                                res.title
                            }
                        }
                        ok++
                        lastTitle = title
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: Exception) {
                        if (!SearchWorkOutcomes.shouldSurfaceAsFailure(e)) throw e
                        Log.e("SearchActivity", "Failed to import local book", e)
                        fail++
                        lastErrorOversized = SearchWorkOutcomes.isOversizedImportError(e)
                    }
                }
                if (!activity.canAcceptUi()) return@launch
                if (ok > 0) libraryVersion++
                when (SearchWorkOutcomes.localBatchNotice(ok, fail, cancelled = false)) {
                    SearchWorkOutcomes.LocalBatchNotice.SINGLE_OK -> {
                        // Prefer explicit share/open-with wording when URI came from the system.
                        val msg = if (initialUris.isNotEmpty()) {
                            context.getString(R.string.search_share_import_ok, ok)
                        } else {
                            context.getString(R.string.search_local_ok, lastTitle)
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    SearchWorkOutcomes.LocalBatchNotice.MULTI_OK -> {
                        val msg = if (initialUris.isNotEmpty()) {
                            context.getString(R.string.search_share_import_ok, ok)
                        } else {
                            context.getString(R.string.search_local_ok_multi, ok)
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    SearchWorkOutcomes.LocalBatchNotice.PARTIAL -> {
                        Toast.makeText(
                            context,
                            context.getString(R.string.search_local_ok_multi_partial, ok, fail),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    SearchWorkOutcomes.LocalBatchNotice.ALL_FAIL -> {
                        val msgRes = if (lastErrorOversized) {
                            R.string.search_local_file_too_large
                        } else {
                            R.string.search_local_fail
                        }
                        importErrorMessage = context.getString(msgRes)
                    }
                    SearchWorkOutcomes.LocalBatchNotice.NONE -> Unit
                }
            } catch (cancel: CancellationException) {
                // User cancel / back / leave: no fail Toast; keep books already added.
                if (activity.canAcceptUi()) {
                    if (ok > 0) libraryVersion++
                    localImporting = false
                    localImportJob = null
                }
                throw cancel
            } catch (e: Exception) {
                if (!activity.canAcceptUi()) return@launch
                Log.e("SearchActivity", "Failed local import batch", e)
                importErrorMessage = context.getString(R.string.search_local_fail)
            } finally {
                if (activity.canAcceptUi()) {
                    localImporting = false
                    localImportJob = null
                }
            }
        }
    }

    fun importUri(uri: Uri) = importUris(listOf(uri))

    // VIEW / SEND / SEND_MULTIPLE (and onNewIntent via intentUrisState recomposition).
    // Key on list contents so an identical recompose does not re-import the same batch.
    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty()) {
            importUris(initialUris)
        }
    }

    val openDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importUri(uri)
    }

    fun pickLocalFile() {
        if (isBusy) return
        openDocument.launch(arrayOf("text/plain", "application/epub+zip"))
    }

    // Open SAF at most once when started with EXTRA_IMPORT (AppIntents.importLocal).
    // Skip if the intent already carries VIEW/SEND URIs (multi-import path).
    LaunchedEffect(Unit) {
        if (openImportOnStart && !autoOpenPickerDone && initialUris.isEmpty()) {
            autoOpenPickerDone = true
            openDocument.launch(LocalBookImport.OPEN_DOCUMENT_MIME_TYPES)
        }
    }

    val backCd = stringResource(R.string.search_back_cd)
    val queryCd = stringResource(R.string.search_query_cd)
    val searchCd = stringResource(R.string.search_action_cd)
    val importLocalCd = stringResource(R.string.search_import_local_cd)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.search_title),
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (isBusy) cancelActiveWork(leave = true) else onClose()
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = backCd },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        importErrorMessage = null
                    },
                    enabled = !isBusy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.search_shelf)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        refreshLocal()
                        keyboardController?.hide()
                    }),
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = {
                                    query = ""
                                    importErrorMessage = null
                                    refreshLocal()
                                },
                                enabled = !isBusy,
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = searchClearCd },
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = null)
                            }
                        }
                    } else null,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = queryCd },
                )
                Button(
                    onClick = { refreshLocal() },
                    enabled = !isBusy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = searchCd },
                ) {
                    Text(stringResource(R.string.search_action))
                }
            }
            if (importErrorMessage != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = importErrorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .semantics {
                            contentDescription = importErrorMessage!!
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
            Spacer(Modifier.height(10.dp))
            if (localImporting) {
                Text(
                    text = localImportingLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = localImportingLabel
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { cancelActiveWork(leave = false) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = cancelLocalCd },
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(cancelLocalLabel)
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { pickLocalFile() },
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = importLocalCd },
                ) {
                    Text(stringResource(R.string.search_import_local))
                }
                Text(
                    text = stringResource(R.string.search_share_import_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(12.dp))

            when (val state = listState) {
                is SearchListState.LocalLoading -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .semantics {
                                contentDescription = localLoadingLabel
                                liveRegion = LiveRegionMode.Polite
                            },
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = localLoadingLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                is SearchListState.Message -> {
                    Text(
                        text = state.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is SearchListState.LocalBooks -> {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.books, key = { it.id }) { book ->
                            val cd = stringResource(R.string.search_result_cd, book.title)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !isBusy) {
                                        context.startActivity(AppIntents.bookDetail(context, book.id))
                                    }
                                    .semantics { contentDescription = cd },
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(book.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${book.author} · ${book.progressLabel()}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}