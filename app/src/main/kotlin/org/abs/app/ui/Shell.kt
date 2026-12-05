package org.abs.app.ui

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.abs.app.downloads.DownloadState
import org.abs.app.graph
import org.abs.app.reader.ReaderScreen
import org.abs.app.ui.web.*
import org.abs.model.*

private data class Tab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private fun tabs(mediaType: String) = if (mediaType == "podcast") listOf(
    Tab("home", "Home", Icons.Filled.Home), Tab("latest", "Latest", Icons.Filled.NewReleases), Tab("library", "Library", Icons.Filled.LibraryBooks),
    Tab("add", "Add", Icons.Filled.Add), Tab("playlists", "Playlists", Icons.Filled.QueueMusic),
) else listOf(
    Tab("home", "Home", Icons.Filled.Home), Tab("library", "Library", Icons.Filled.LibraryBooks), Tab("serieslist", "Series", Icons.Filled.ViewColumn),
    Tab("collections", "Collections", Icons.Filled.CollectionsBookmark), Tab("authors", "Authors", Icons.Filled.People), Tab("playlists", "Playlists", Icons.Filled.QueueMusic),
)

@Composable
fun AbsApp() {
    val context = LocalContext.current
    val graph = context.graph
    val settings by graph.settings.flow.collectAsState()
    val activity = LocalActivity.current
    LaunchedEffect(settings.orientation) {
        activity?.requestedOrientation = when (settings.orientation) {
            Orientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            Orientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            Orientation.NONE -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    val dark = when (settings.theme) { ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme(); ThemeMode.LIGHT -> false; else -> true }
    // The system bar icons follow the app's theme, which may override the system's.
    LaunchedEffect(dark) {
        activity?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    var colors = when {
        settings.dynamicColor && android.os.Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> accentScheme(settings.accent, dark)
    }
    if (settings.theme == ThemeMode.BLACK) colors = colors.copy(background = androidx.compose.ui.graphics.Color.Black, surface = androidx.compose.ui.graphics.Color.Black, surfaceContainer = androidx.compose.ui.graphics.Color.Black)
    val strings = remember(settings.language, LocalConfiguration.current) { loadTranslations(context, settings.language) }
    val images = rememberImageLoader()
    activeStrings = strings
    MaterialTheme(colors) {
        // Right-to-left languages mirror the layout even when the phone itself uses another language.
        val tag = settings.language.ifEmpty { LocalConfiguration.current.locales[0].toLanguageTag() }
        val direction = if (tag.substringBefore('-').substringBefore('_') in setOf("ar", "fa", "he", "iw")) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr
        CompositionLocalProvider(LocalStrings provides strings, LocalImages provides images, androidx.compose.ui.platform.LocalLayoutDirection provides direction) { Surface(Modifier.fillMaxSize()) { Root() } }
    }
}

/** The chosen accent drives buttons, selection, progress and tab highlights. */
private fun accentScheme(accent: Accent, dark: Boolean): ColorScheme {
    val primary = androidx.compose.ui.graphics.Color(if (dark) accent.dark else accent.light)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val onPrimary = if (dark) androidx.compose.ui.graphics.Color(0xFF121212) else androidx.compose.ui.graphics.Color.White
    val container = androidx.compose.ui.graphics.lerp(base.surface, primary, 0.25f)
    return base.copy(primary = primary, onPrimary = onPrimary, secondary = primary, onSecondary = onPrimary,
        primaryContainer = container, onPrimaryContainer = base.onSurface, secondaryContainer = container, onSecondaryContainer = base.onSurface)
}

@Composable
private fun Root() {
    val context = LocalContext.current
    val graph = context.graph
    val controller = rememberNavController()
    val nav = remember(controller) { Nav(controller, context.applicationContext) }
    DisposableEffect(nav) { onDispose { nav.release() } }
    val connections by graph.connections.flow.collectAsState()
    val needsLogin by graph.needsLogin.collectAsState()
    val now by graph.player.nowPlaying.collectAsState()
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Remembered so that the player can still be drawn while it slides away.
    val last = remember { mutableStateOf(now) }
    if (now != null) last.value = now
    val playing = now ?: last.value
    val snackbar = remember { SnackbarHostState() }
    val note by message.collectAsState()
    LaunchedEffect(note) { note?.let { snackbar.showSnackbar(it); message.value = null } }
    LaunchedEffect(needsLogin) { if (needsLogin) { graph.player.stop(); controller.navigate("connect") } }
    val start = remember { if (connections.active?.accessToken != null) "main" else "connect" }
    var library by remember(connections.activeId) { mutableStateOf<Library?>(null) }

    @OptIn(ExperimentalSharedTransitionApi::class)
    SharedTransitionLayout { CompositionLocalProvider(LocalShared provides this) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            AnimatedVisibility(now != null && !expanded, enter = expandVertically(Motion.sheet()) + fadeIn(Motion.quick()), exit = shrinkVertically(Motion.sheet()) + fadeOut(Motion.quick())) {
                val panel = this
                playing?.let { CompositionLocalProvider(LocalScreen provides panel) { Box(Modifier.navigationBarsPadding()) { MiniPlayer(it) { expanded = true } } } }
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        // Content stays above the system navigation bar whether or not the mini player is showing.
        NavHost(controller, start, Modifier.padding(padding).consumeWindowInsets(padding).navigationBarsPadding(),
            // A page opened from a picture grows out of it while the page beneath stays put; others slide.
            enterTransition = { if (Zoom.claim(targetState.id) != null) EnterTransition.None else pushEnter() },
            exitTransition = { if (Zoom.claim(targetState.id) != null) ExitTransition.KeepUntilTransitionsFinished else pushExit() },
            popEnterTransition = { if (Zoom.of(initialState.id) != null) EnterTransition.None else popEnter() },
            popExitTransition = { if (Zoom.of(initialState.id) != null) ExitTransition.KeepUntilTransitionsFinished else popExit() }) {
            fun page(route: String, body: @Composable (androidx.navigation.NavBackStackEntry) -> Unit) =
                composable(route) { entry ->
                    CompositionLocalProvider(LocalScreen provides this) {
                        Surface(Modifier.zoomBounds(Zoom.of(entry.id), 24).fillMaxSize()) { Box(Modifier.statusBarsPadding()) { body(entry) } }
                    }
                }
            fun androidx.navigation.NavBackStackEntry.arg(name: String) = arguments?.getString(name).orEmpty()
            composable("connect") {
                Surface(Modifier.fillMaxSize()) { ConnectScreen(onConnected = { graph.needsLogin.value = false; library = null; controller.navigate("main") { popUpTo(0) } },
                    onDownloads = { nav.go("downloads") }, onBack = if (controller.previousBackStackEntry != null) nav::back else null) }
            }
            composable("main") { CompositionLocalProvider(LocalScreen provides this) { Surface(Modifier.fillMaxSize()) { Main(nav, library) { library = it } } } }
            fun withLibrary(route: String, body: @Composable (Library, androidx.navigation.NavBackStackEntry) -> Unit) = page(route) { e -> library?.let { body(it, e) } ?: Empty("Open a library first") }
            page("item/{id}") { ItemScreen(it.arg("id"), null, nav) }
            page("episode/{id}/{episode}") { ItemScreen(it.arg("id"), it.arg("episode"), nav) }
            page("author/{id}") { AuthorScreen(it.arg("id"), nav) }
            page("collection/{id}") { CollectionScreen(it.arg("id"), nav, false) }
            page("playlist/{id}") { CollectionScreen(it.arg("id"), nav, true) }
            page("history/{key}") { HistoryScreen(it.arg("key"), nav) }
            page("local/{scope}/{key}") { LocalItemScreen(it.arg("scope"), it.arg("key"), nav) }
            page("feed/{id}") { FeedScreen(it.arg("id"), nav) }
            page("year/{year}") { YearScreen(it.arg("year").toInt(), nav) }
            page("reader/{id}?file={file}") { ReaderScreen(it.arg("id"), it.arguments?.getString("file"), nav) }
            page("downloads") { DownloadsScreen(nav) }
            page("manage/{id}") { ManageItem(it.arg("id"), nav) }
            page("edit/{id}") { EditDetails(it.arg("id"), nav) }
            page("cover/{id}") { EditCover(it.arg("id"), nav) }
            page("match/{id}") { MatchScreen(it.arg("id"), nav) }
            page("chapters/{id}") { ChapterEditor(it.arg("id"), nav) }
            page("files/{id}") { FilesScreen(it.arg("id"), nav) }
            page("tools/{id}") { ToolsScreen(it.arg("id"), nav) }
            page("episodes/{id}") { EpisodesScreen(it.arg("id"), nav) }
            page("schedule/{id}") { ScheduleScreen(it.arg("id"), nav) }
            page("author-edit/{id}") { EditAuthor(it.arg("id"), nav) }
            page("series-edit/{id}") { EditSeries(it.arg("id"), nav) }
            page("batch/{ids}") { BatchEdit(it.arg("ids").split(","), nav) }
            page("item-sessions/{id}") { ItemSessions(it.arg("id"), nav) }
            page("collection-edit/{id}") { EditList(it.arg("id"), false, nav) }
            page("playlist-edit/{id}") { EditList(it.arg("id"), true, nav) }
            page("account-extras") { AccountExtras(nav) }
            page("admin") { AdminHome(nav) }
            page("admin/{page}") { AdminPage(it.arg("page"), nav) }
            page("library-edit/{id}") { LibraryEdit(it.arg("id"), nav) }
            page("user-edit/{id}") { UserEdit(it.arg("id"), nav) }
            withLibrary("upload") { l, _ -> UploadScreen(l, nav) }
            withLibrary("narrators") { l, _ -> Narrators(l, nav) }
            withLibrary("library-stats") { l, _ -> LibraryStats(l, nav) }
            withLibrary("podcast-tools") { l, _ -> PodcastTools(l, nav) }
            page("settings") { SettingsScreen(nav) }
            page("logs") { LogsScreen(nav) }
            page("stats") { StatsScreen(nav) }
            page("account") { AccountScreen(nav) { controller.navigate("connect") } }
            withLibrary("series/{id}") { l, e -> SeriesScreen(l, e.arg("id"), nav) }
            withLibrary("search") { l, _ -> SearchScreen(l, nav) }
            withLibrary("filtered/{filter}/{title}") { l, e -> FilteredScreen(l, e.arg("filter"), e.arg("title"), nav) }
        }
    }
    if (connections.active?.accessToken != null) WhatsNew()
    AnimatedVisibility(now != null && expanded, enter = slideInVertically(Motion.sheet()) { it }, exit = slideOutVertically(Motion.sheet()) { it }) {
        val panel = this
        playing?.let { CompositionLocalProvider(LocalScreen provides panel) { FullPlayer(it, nav) { expanded = false } } }
    }
    } }
    if (now == null) expanded = false

    val prompt by cellularPrompt.collectAsState()
    val scope = rememberCoroutineScope()
    prompt?.let { p ->
        Confirm("Use cellular data?", if (p.forDownload) "Download over a metered connection?" else "Stream over a metered connection?", "Allow", { cellularPrompt.value = null }) {
            scope.launch { p.allow() }
        }
    }
}

@Composable
private fun Main(nav: Nav, library: Library?, onLibrary: (Library) -> Unit) {
    val graph = LocalContext.current.graph
    val context = LocalContext.current
    val session = graph.session() ?: return Empty("Not connected")
    val repo = session.repo
    val libraries by load(repo.scope) { repo.libraries() }
    val network by graph.network.collectAsState()
    val socket by graph.socketConnected.collectAsState()
    val downloading by remember { graph.downloads.all.map { l -> l.count { it.state == DownloadState.RUNNING || it.state == DownloadState.QUEUED } } }.collectAsState(0)
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("home") }
    val kept = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var switcher by remember { mutableStateOf(false) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val list = (libraries as? LoadState.Ready)?.value.orEmpty()
    LaunchedEffect(library, list) { coverShape = (list.firstOrNull { it.id == library?.id } ?: library)?.settings?.coverWidthPerHeight ?: 1f }

    LaunchedEffect(list) {
        if (list.isNotEmpty() && library == null) {
            val last = graph.connections.value.active?.lastLibraryId
            onLibrary(list.firstOrNull { it.id == last } ?: list.first())
        }
    }
    LaunchedEffect(repo.scope) {
        graph.socket.connect(session)
        runCatching { repo.flush(); repo.refreshProgress() }
        graph.downloads.resumeInterrupted(repo.scope, graph.settings.value.downloadCellular == CellularPolicy.ALWAYS)
    }

    val current = library
    val every = tabs(current?.mediaType ?: "book")
    val hidden = graph.settings.flow.collectAsState().value.hiddenTabs
    val shown = visibleTabs(every.map { it.route }, hidden)
    val available = every.filter { it.route in shown }
    if (available.none { it.route == tab }) tab = available.first().route

    val reading = LocalLayoutDirection.current
    val mirrored = if (reading == LayoutDirection.Ltr) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides mirrored) {
    ModalNavigationDrawer(drawerState = drawer, drawerContent = { CompositionLocalProvider(LocalLayoutDirection provides reading) {
        ModalDrawerSheet(drawerShape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
                Text(session.connection.username, Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                fun close(then: () -> Unit) { scope.launch { drawer.close() }; then() }
                available.forEach { t -> NavigationDrawerItem({ Text(L(t.label)) }, tab == t.route, { close { tab = t.route } }, icon = { Icon(t.icon, null) }) }
                HorizontalDivider()
                val access = org.abs.app.ui.web.access()
                val podcasts = library?.mediaType == "podcast"
                buildList {
                    if (library != null) {
                        if (!podcasts) add(Triple("narrators", "Narrators", Icons.Filled.RecordVoiceOver))
                        add(Triple("library-stats", "Library statistics", Icons.Filled.Insights))
                        if (podcasts) add(Triple("podcast-tools", "Podcast queue & OPML", Icons.Filled.RssFeed))
                        if (access.upload) add(Triple("upload", "Upload", Icons.Filled.Upload))
                    }
                    if (access.admin) add(Triple("admin", "Server administration", Icons.Filled.AdminPanelSettings))
                }.forEach { (route, label, icon) -> NavigationDrawerItem({ Text(L(label)) }, false, { close { nav.go(route) } }, icon = { Icon(icon, null) }) }
                HorizontalDivider()
                listOf(
                    Triple("downloads", tr("ButtonDownloads", "Downloads"), Icons.Filled.Download), Triple("stats", tr("ButtonStats", "Stats"), Icons.Filled.BarChart),
                    Triple("settings", tr("HeaderSettings", "Settings"), Icons.Filled.Settings), Triple("logs", tr("ButtonLogs", "Logs"), Icons.Filled.BugReport),
                    Triple("account", tr("HeaderAccount", "Account"), Icons.Filled.Person),
                ).forEach { (route, label, icon) -> NavigationDrawerItem({ Text(L(label)) }, false, { close { nav.go(route) } }, icon = { Icon(icon, null) }) }
                NavigationDrawerItem({ Text(tr("ButtonGoToWebClient", "Web client")) }, false, { close { openInBrowser(context, session.api.base) } }, icon = { Icon(Icons.Filled.OpenInBrowser, null) })
            }
        }
    } }) { CompositionLocalProvider(LocalLayoutDirection provides reading) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            @OptIn(ExperimentalMaterial3Api::class)
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = { TextButton({ switcher = true }) { Text(current?.name ?: "Audiobookshelf", style = MaterialTheme.typography.titleLarge) } },
                actions = {
                    when {
                        !network.connected -> Icon(Icons.Filled.CloudOff, L("Offline"))
                        !socket -> Icon(Icons.Filled.Cloud, "Online, live updates disconnected", tint = MaterialTheme.colorScheme.outline)
                        else -> Icon(Icons.Filled.CloudDone, L("Connected"))
                    }
                    if (downloading > 0) IconButton({ nav.go("downloads") }) { BadgedBox({ Badge { Text("$downloading") } }) { Icon(Icons.Filled.Download, L("Downloading")) } }
                    IconButton({ refreshSignal.value++ }) { Icon(Icons.Filled.Refresh, L("Refresh")) }
                    IconButton({ nav.go("search") }) { Icon(Icons.Filled.Search, L("Search")) }
                    IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, L("Menu")) }
                },
            )
            // Like the original: every section visible at once, icons only, the current one named.
            if (!wide) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(4.dp).height(40.dp)) {
                available.forEach { t ->
                    val on = tab == t.route
                    val weight by animateFloatAsState(if (on) 1.8f else 1f, Motion.quick(), label = "tab width")
                    val fill by androidx.compose.animation.animateColorAsState(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (on) 1f else 0f), Motion.quick(), label = "tab fill")
                    Box(Modifier.weight(weight).fillMaxHeight().clip(CircleShape).background(fill)
                        .selectable(on, role = androidx.compose.ui.semantics.Role.Tab) { tab = t.route }, androidx.compose.ui.Alignment.Center) {
                        if (on) Text(L(t.label), maxLines = 1, style = MaterialTheme.typography.labelLarge)
                        else Icon(t.icon, t.label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(Modifier.weight(1f)) {
                if (wide) NavigationRail(windowInsets = WindowInsets(0)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        available.forEach { t -> NavigationRailItem(tab == t.route, { tab = t.route }, { Icon(t.icon, L(t.label)) }, label = { Text(L(t.label)) }) }
                    }
                }
                Box(Modifier.weight(1f)) {
                    if (current == null) Content(libraries) { Empty("No libraries") }
                    // With no server and no cached libraries, downloads are the useful place to be.
                    if (current == null && libraries is LoadState.Failed) DownloadsScreen(nav)
                    current?.let { l ->
                        // Sections slide a short way towards where they sit in the tab bar, keeping their scroll position.
                        val order = available.map { it.route }
                        val sign = if (reading == LayoutDirection.Ltr) 1 else -1
                        AnimatedContent(tab, transitionSpec = {
                            val way = if (order.indexOf(targetState) > order.indexOf(initialState)) sign else -sign
                            (slideInHorizontally(Motion.quick()) { way * it / 12 } + fadeIn(Motion.quick())) togetherWith fadeOut(androidx.compose.animation.core.tween(90))
                        }, label = "section") { shownTab -> kept.SaveableStateProvider(l.id + shownTab) { when (shownTab) {
                            "home" -> HomeScreen(l, nav); "library" -> LibraryScreen(l, nav); "serieslist" -> SeriesListScreen(l, nav)
                            "collections" -> CollectionsScreen(l, nav, false); "playlists" -> CollectionsScreen(l, nav, true)
                            "authors" -> AuthorsScreen(l, nav); "latest" -> LatestScreen(l, nav); "add" -> AddPodcastScreen(l, nav)
                        } } }
                    }
                }
            }
        }
    } }
    }
    if (switcher) Sheet("Libraries", { switcher = false }) {
        LazyColumn { items(list) { l ->
            Row2(l.name, l.mediaType, trailing = { if (l.id == current?.id) Icon(Icons.Filled.Check, L("Current")) }) {
                graph.connections.modify(session.connection.id) { it.copy(lastLibraryId = l.id) }
                onLibrary(l); switcher = false
            }
        } }
    }
}
