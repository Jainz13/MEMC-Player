package com.jainz.memc

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.jainz.memc.ui.components.tvFocusRing
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRail
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import android.app.Activity
import com.jainz.memc.core.DebugRecorder
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.jainz.memc.ui.explore.ExploreScreen
import com.jainz.memc.ui.explore.ReleasesScreen
import com.jainz.memc.ui.explore.SourcesScreen
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.jainz.memc.data.scan.LibraryScanner
import com.jainz.memc.data.scan.ScanWorker
import com.jainz.memc.ui.home.HomeScreen
import com.jainz.memc.ui.library.FolderScreen
import com.jainz.memc.ui.library.LibraryScreen
import com.jainz.memc.ui.library.SmbBrowseScreen
import com.jainz.memc.ui.library.UnidentifiedScreen
import com.jainz.memc.ui.movies.MovieDetailScreen
import com.jainz.memc.ui.movies.MoviesScreen
import com.jainz.memc.ui.search.SearchScreen
import com.jainz.memc.ui.settings.SettingsScreen
import com.jainz.memc.ui.shows.ShowDetailScreen
import com.jainz.memc.ui.shows.ShowsScreen
import com.jainz.memc.ui.theme.MemcTheme
import com.jainz.memc.ui.theme.Palette

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent { MemcTheme { AppRoot() } }
    }

    override fun onResume() {
        super.onResume()
        // Access may have been granted in the system Settings app: rescan when it goes up.
        val g = MemcApp.graph
        val access = LibraryScanner(this, g).storageAccess().ordinal
        val before = g.settings.lastAccessLevel.value
        if (access != before) g.settings.lastAccessLevel.set(access)
        if (access > before && g.settings.indexDevice.value) ScanWorker.enqueue(this)
    }
}

/** A bottom tab: filled icon when selected, outlined otherwise (as iOS tab bars do). */
private data class Tab(val route: String, val label: String, val icon: ImageVector, val iconOff: ImageVector = icon)

private val tabs = listOf(
    Tab(Routes.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home),
    Tab(Routes.MOVIES, "Movies", Icons.Filled.Movie, Icons.Outlined.Movie),
    Tab(Routes.SHOWS, "Shows", Icons.Filled.Tv, Icons.Outlined.Tv),
    Tab(Routes.LIBRARY, "Library", Icons.Filled.Folder, Icons.Outlined.Folder),
    Tab(Routes.EXPLORE, "Discover", Icons.Filled.Explore, Icons.Outlined.Explore),
    Tab(Routes.SEARCH, "Search", Icons.Filled.Search, Icons.Outlined.Search),
)

/**
 * iOS-style tab bar: translucent dark bar with a hairline on top, icon over a small label,
 * tinted when selected, no Material pill.
 */
@Composable
private fun IosTabBar(tabs: List<Tab>, isSelected: (Tab) -> Boolean, onSelect: (Tab) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Palette.Bar)
            .navigationBarsPadding()
    ) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Palette.Stroke))
        Row(Modifier.fillMaxWidth().height(54.dp)) {
            tabs.forEach { t ->
                val selected = isSelected(t)
                val tint = if (selected) Palette.Accent else Palette.TextDim
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            onClick = { onSelect(t) },
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        )
                        .padding(top = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(if (selected) t.icon else t.iconOff, null, tint = tint, modifier = Modifier.size(26.dp))
                    Text(
                        t.label,
                        color = tint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

object Routes {
    const val HOME = "home"
    const val MOVIES = "movies"
    const val SHOWS = "shows"
    const val LIBRARY = "library"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val UNIDENTIFIED = "unidentified"
    const val SOURCES = "sources"
    const val EXPLORE = "explore"
    const val BACKUP = "backup"
    const val TORRENTS = "torrents"
    fun discover(kind: String, catalog: String) = "discover?k=$kind&c=$catalog"
    /** Sources for one title: [query] is what to search for, [title] what to show on top. */
    fun releases(title: String, query: String, tv: Boolean) =
        "releases?t=" + android.net.Uri.encode(title) + "&q=" + android.net.Uri.encode(query) + "&tv=$tv"
    fun movie(id: Long) = "movie/$id"
    fun show(id: Long) = "show/$id"
    fun folder(sourceId: Long, folder: String) = "folder/$sourceId?f=" + android.net.Uri.encode(folder)
    fun smb(sourceId: Long, path: String) = "smb/$sourceId?p=" + android.net.Uri.encode(path)
}

@Composable
private fun AppRoot() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    // Debug recording: note each screen that opens and keep a picture of it.
    val activity = LocalContext.current as? Activity
    LaunchedEffect(current?.route) {
        val route = current?.route ?: return@LaunchedEffect
        if (!DebugRecorder.isActive) return@LaunchedEffect
        DebugRecorder.event("screen", "Opened $route")
        delay(900) // let it draw
        activity?.let { DebugRecorder.captureScreen(it, route.substringBefore('?').substringBefore('/')) }
    }
    val onTab = tabs.any { t -> current?.hierarchy?.any { it.route == t.route } == true }

    val shownTabs = tabs.filter { !(BuildConfig.TV && it.route == Routes.EXPLORE) }
    fun go(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    Scaffold(
        containerColor = Palette.Canvas,
        bottomBar = {
            // TV: the tabs live in a rail on the left instead (see below).
            if (onTab && !BuildConfig.TV) {
                IosTabBar(
                    tabs = shownTabs,
                    isSelected = { t -> current?.hierarchy?.any { it.route == t.route } == true },
                    onSelect = { t ->
                        nav.navigate(t.route) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
        },
    ) { padding ->
        // Screens draw their own top insets so artwork can run under the status bar.
        Row(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
        if (BuildConfig.TV && onTab) {
            // A rail on the left: Left from the first card of any row reaches it, Right goes back.
            // Same look as the phone's tab bar: dark translucent bar, hairline edge,
            // filled icon for the open tab and outlined for the rest.
            NavigationRail(
                containerColor = Palette.Bar,
                modifier = Modifier
                    .fillMaxHeight()
                    .drawBehind {
                        drawLine(
                            Palette.Stroke,
                            androidx.compose.ui.geometry.Offset(size.width, 0f),
                            androidx.compose.ui.geometry.Offset(size.width, size.height),
                            strokeWidth = 1f,
                        )
                    },
                header = {
                    Text(
                        "M", color = Palette.Canvas, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                            .background(Palette.Accent, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                },
            ) {
                shownTabs.forEach { t ->
                    val selected = current?.hierarchy?.any { it.route == t.route } == true
                    NavigationRailItem(
                        selected = selected,
                        onClick = { go(t.route) },
                        icon = { Icon(if (selected) t.icon else t.iconOff, t.label) },
                        label = { Text(t.label, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                        modifier = Modifier.tvFocusRing(RoundedCornerShape(16.dp)),
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Palette.Accent,
                            selectedTextColor = Palette.Accent,
                            indicatorColor = Palette.AccentDim,
                            unselectedIconColor = Palette.TextDim,
                            unselectedTextColor = Palette.TextDim,
                        ),
                    )
                }
                Spacer(Modifier.weight(1f))
                NavigationRailItem(
                    selected = current?.route == Routes.SETTINGS,
                    onClick = { go(Routes.SETTINGS) },
                    icon = { Icon(Icons.Filled.Settings, "Settings") },
                    label = { Text("Settings", style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.tvFocusRing(RoundedCornerShape(16.dp)).padding(bottom = 16.dp),
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = Palette.Accent,
                        indicatorColor = Palette.AccentDim,
                        unselectedIconColor = Palette.TextDim,
                        unselectedTextColor = Palette.TextDim,
                    ),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            NavHost(nav, startDestination = Routes.HOME) {
                composable(Routes.HOME) { HomeScreen(nav) }
                composable(Routes.MOVIES) { MoviesScreen(nav) }
                composable(Routes.SHOWS) { ShowsScreen(nav) }
                composable(Routes.LIBRARY) { LibraryScreen(nav) }
                composable(Routes.SEARCH) { SearchScreen(nav) }
                composable(Routes.SETTINGS) { SettingsScreen(nav) }
                composable(Routes.UNIDENTIFIED) { UnidentifiedScreen(nav) }
                composable(Routes.EXPLORE) { ExploreScreen(nav) }
                composable(
                    "releases?t={t}&q={q}&tv={tv}",
                    arguments = listOf(
                        navArgument("t") { type = NavType.StringType; defaultValue = "" },
                        navArgument("q") { type = NavType.StringType; defaultValue = "" },
                        navArgument("tv") { type = NavType.BoolType; defaultValue = false },
                    ),
                ) {
                    ReleasesScreen(
                        nav, it.arguments?.getString("t") ?: "", it.arguments?.getString("q") ?: "",
                        it.arguments?.getBoolean("tv") ?: false,
                    )
                }
                composable(Routes.SOURCES) { SourcesScreen(nav) }
                composable(Routes.BACKUP) { com.jainz.memc.ui.transfer.BackupScreen(nav) }
                composable(Routes.TORRENTS) { com.jainz.memc.ui.library.TorrentsScreen(nav) }
                composable(
                    "discover?k={k}&c={c}",
                    arguments = listOf(
                        navArgument("k") { type = NavType.StringType; defaultValue = "movies" },
                        navArgument("c") { type = NavType.StringType; defaultValue = "popular" },
                    ),
                ) {
                    com.jainz.memc.ui.explore.DiscoverScreen(nav, it.arguments?.getString("k") ?: "movies", it.arguments?.getString("c") ?: "popular")
                }
                composable(
                    "movie/{id}",
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                ) { MovieDetailScreen(nav, it.arguments?.getLong("id") ?: 0L) }
                composable(
                    "show/{id}",
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                ) { ShowDetailScreen(nav, it.arguments?.getLong("id") ?: 0L) }
                composable(
                    "folder/{sourceId}?f={f}",
                    arguments = listOf(
                        navArgument("sourceId") { type = NavType.LongType },
                        navArgument("f") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) {
                    FolderScreen(nav, it.arguments?.getLong("sourceId") ?: 0L, it.arguments?.getString("f") ?: "")
                }
                composable(
                    "smb/{sourceId}?p={p}",
                    arguments = listOf(
                        navArgument("sourceId") { type = NavType.LongType },
                        navArgument("p") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) {
                    SmbBrowseScreen(nav, it.arguments?.getLong("sourceId") ?: 0L, it.arguments?.getString("p") ?: "")
                }
            }
        }
        }
    }
}
