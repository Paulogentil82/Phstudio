package com.example.navigation

import android.net.Uri
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.FilterVintage
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.FilterVintage
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.R
import com.example.core.AppContainer
import com.example.domain.model.ApplicationPreferences
import com.example.editor.EditorScreen
import com.example.gallery.AlbumsScreen
import com.example.gallery.LibraryScreen
import com.example.gallery.LibraryViewModel
import com.example.presets.ui.PresetsScreen
import com.example.settings.SettingsScreen
import com.example.ui.theme.PhStudioTheme

object Routes {
    const val LIBRARY = "library"
    const val ALBUMS = "albums"
    const val PRESETS = "presets"
    const val SETTINGS = "settings"
    const val EDITOR = "editor/{projectId}"

    fun editor(projectId: String): String = "editor/$projectId"
}

private data class TopLevelDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val topLevelDestinations = listOf(
    TopLevelDestination(Routes.LIBRARY, R.string.nav_library, Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    TopLevelDestination(Routes.ALBUMS, R.string.nav_albums, Icons.Filled.Collections, Icons.Outlined.Collections),
    TopLevelDestination(Routes.PRESETS, R.string.nav_presets, Icons.Filled.FilterVintage, Icons.Outlined.FilterVintage),
    TopLevelDestination(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
fun PhStudioApp(
    container: AppContainer,
    sharedUris: List<Uri> = emptyList(),
    onSharedUrisConsumed: () -> Unit = {}
) {
    val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle(
        initialValue = ApplicationPreferences()
    )
    val navController = rememberNavController()
    val libraryViewModel: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(container))
    val libraryState by libraryViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(sharedUris) {
        if (sharedUris.isNotEmpty()) {
            libraryViewModel.importPhotos(sharedUris) { singleProjectId ->
                navController.navigate(Routes.editor(singleProjectId))
            }
            onSharedUrisConsumed()
        }
    }

    LaunchedEffect(libraryState.snackbarMessage) {
        val msg = libraryState.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            libraryViewModel.clearSnackbar()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTopLevelNav = currentRoute in topLevelDestinations.map { it.route }

    PhStudioTheme(themeMode = prefs.themeMode) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 600.dp

            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showTopLevelNav && !useNavigationRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            topLevelDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(dest.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag("nav_${dest.route}")
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (showTopLevelNav && useNavigationRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            topLevelDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(dest.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag("rail_${dest.route}")
                                )
                            }
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = Routes.LIBRARY,
                        modifier = Modifier.weight(1f)
                    ) {
                        composable(Routes.LIBRARY) {
                            LibraryScreen(
                                viewModel = libraryViewModel,
                                onOpenEditor = { projectId ->
                                    navController.navigate(Routes.editor(projectId))
                                }
                            )
                        }
                        composable(Routes.ALBUMS) {
                            AlbumsScreen(
                                viewModel = libraryViewModel,
                                onOpenEditor = { projectId ->
                                    navController.navigate(Routes.editor(projectId))
                                }
                            )
                        }
                        composable(Routes.PRESETS) {
                            PresetsScreen(
                                container = container,
                                onShowMessage = { libraryViewModel.postMessage(it) }
                            )
                        }
                        composable(Routes.SETTINGS) {
                            SettingsScreen(
                                container = container,
                                onShowMessage = { libraryViewModel.postMessage(it) }
                            )
                        }
                        composable(
                            route = Routes.EDITOR,
                            arguments = listOf(navArgument("projectId") { type = NavType.StringType })
                        ) { entry ->
                            val projectId = entry.arguments?.getString("projectId") ?: return@composable
                            EditorScreen(
                                projectId = projectId,
                                container = container,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }
}
