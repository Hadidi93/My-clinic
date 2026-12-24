package com.myclinic.app.ui.root

import com.myclinic.shared.resources.*
import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import org.jetbrains.compose.resources.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.auth.ResetPasswordScreen
import com.myclinic.app.ui.components.FullScreenError
import com.myclinic.app.ui.components.FullScreenLoading
import com.myclinic.app.ui.navigation.AuthNavHost
import com.myclinic.app.ui.navigation.MainNavHost
import com.myclinic.app.ui.navigation.SecretaryNavHost
import com.myclinic.app.ui.navigation.StaffNavHost
import com.myclinic.app.ui.profile.ProfileScreen
import com.myclinic.app.ui.lock.LockScreen
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier

/** Top of the screen tree: picks the flow that matches the current [RootState]. */
@Composable
fun MyClinicRoot(viewModel: RootViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val linkMessage by viewModel.linkMessage.collectAsStateWithLifecycle()
    val openRequest by viewModel.openRequest.collectAsStateWithLifecycle()
    val locked by viewModel.locked.collectAsStateWithLifecycle()
    when (val s = state) {
        RootState.Loading -> FullScreenLoading()
        RootState.SignedOut -> AuthNavHost(linkMessage = linkMessage, onDismissLinkMessage = viewModel::clearLinkMessage)
        RootState.PasswordRecovery -> ResetPasswordScreen()
        RootState.ProfileLoadFailed -> FullScreenError(
            message = stringResource(Res.string.error_profile_load),
            onRetry = viewModel::loadProfile,
            onSignOut = viewModel::signOut,
        )
        is RootState.NeedsProfile, is RootState.Ready -> Box(Modifier.fillMaxSize()) {
            // The screens stay underneath the lock, so nothing being typed is lost.
            when (s) {
                is RootState.NeedsProfile -> ProfileScreen(setupMode = true, onBack = null, onSignOut = viewModel::signOut)
                is RootState.Ready -> if (s.doctor.isStaff) {
                    StaffNavHost(staff = s.doctor, onSignOut = viewModel::signOut, openRequest, viewModel::onOpenHandled)
                } else if (s.doctor.isSecretary) {
                    SecretaryNavHost(secretary = s.doctor, onSignOut = viewModel::signOut, openRequest, viewModel::onOpenHandled)
                } else {
                    MainNavHost(doctor = s.doctor, onSignOut = viewModel::signOut, openRequest, viewModel::onOpenHandled)
                }
                else -> Unit
            }
            if (locked) LockScreen(onUnlocked = viewModel::unlock, onSignOut = viewModel::signOut)
        }
    }
}
