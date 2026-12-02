package com.trainingapp.feature.guest.trainers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.trainingapp.designsystem.component.DetailHeader
import com.trainingapp.designsystem.theme.AppTheme
import com.trainingapp.designsystem.theme.Sizes
import com.trainingapp.feature.guest.GuestCatalogUiState
import com.trainingapp.feature.guest.resources.Res
import com.trainingapp.feature.guest.resources.find_trainer_title
import org.jetbrains.compose.resources.stringResource

/**
 * "Znajdź trenera" for a signed-in client: the public trainer list (search, filters, list/grid) as a pushed screen
 * with a back arrow. Unlike the guest shell it has no "Zaloguj się", no join panel and no bottom navigation, so the
 * client never seems signed out. A trainer's profile opens from here; its "Poproś o termin" goes to the client's
 * booking sheet.
 */
@Composable
fun FindTrainerScreen(state: GuestCatalogUiState, actions: TrainersActions, onBack: () -> Unit) {
    Scaffold(
        containerColor = AppTheme.colors.background,
        topBar = { DetailHeader(stringResource(Res.string.find_trainer_title), onBack = onBack) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            TrainersContent(state = state, actions = actions, modifier = Modifier.widthIn(max = Sizes.contentWidth).fillMaxWidth())
        }
    }
}
