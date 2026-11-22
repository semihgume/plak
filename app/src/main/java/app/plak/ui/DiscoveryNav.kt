package app.plak.ui

import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.plak.R
import app.plak.innertube.Song

/**
 * Registers the discovery pages (moods & genres, a category, charts, new releases, a full card
 * grid). Called from [catalogPages], so they live in every tab's graph like the other catalog
 * pages and open within the tab they were reached from.
 */
fun NavGraphBuilder.discoveryPages(
    navController: NavController,
    library: LibraryViewModel,
    playList: (List<Song>, Int) -> Unit,
) {
    composable<MoodsRoute> { entry ->
        val vm: MoodsViewModel = viewModel(factory = MoodsViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        MoodsScreen(
            state = state,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
        )
    }
    composable<MoodCategoryRoute> { entry ->
        val vm: ShelvesPageViewModel = viewModel(factory = ShelvesPageViewModel.CategoryFactory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        ShelvesPageScreen(
            openedWith = entry.toRoute<MoodCategoryRoute>().title,
            state = state,
            favoriteIds = favoriteIds,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
        )
    }
    composable<ChartsRoute> { entry ->
        val vm: ShelvesPageViewModel = viewModel(factory = ShelvesPageViewModel.ChartsFactory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        ShelvesPageScreen(
            openedWith = stringResource(R.string.discovery_charts),
            state = state,
            favoriteIds = favoriteIds,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
        )
    }
    composable<NewReleasesRoute> { entry ->
        val vm: ShelvesPageViewModel = viewModel(factory = ShelvesPageViewModel.NewReleasesFactory)
        val state by vm.state.collectAsStateWithLifecycle()
        val favoriteIds by library.favoriteIds.collectAsStateWithLifecycle()
        ShelvesPageScreen(
            openedWith = stringResource(R.string.discovery_new_releases),
            state = state,
            favoriteIds = favoriteIds,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
        )
    }
    composable<CardGridRoute> { entry ->
        val vm: CardGridViewModel = viewModel(factory = CardGridViewModel.Factory)
        val state by vm.state.collectAsStateWithLifecycle()
        CardGridScreen(
            title = entry.toRoute<CardGridRoute>().title,
            state = state,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onRetry = vm::retry,
            onOpen = { route -> navController.openFrom(entry, route) },
            onPlay = playList,
        )
    }
}
