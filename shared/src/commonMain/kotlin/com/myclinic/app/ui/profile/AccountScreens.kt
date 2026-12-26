package com.myclinic.app.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.ErrorMessage
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.PasswordField
import com.myclinic.app.ui.components.PrimaryButton
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.components.firstMessage
import com.myclinic.app.ui.components.message
import com.myclinic.domain.validation.PasswordError
import com.myclinic.domain.validation.PasswordPolicy
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.back))
                }
            })
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) { content() }
        }
    }
}

@Composable
fun ChangePasswordScreen(onBack: () -> Unit, viewModel: ChangePasswordViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    AccountScaffold(stringResource(Res.string.change_password), onBack) {
        if (state.done) {
            MessageCard(
                title = stringResource(Res.string.change_password_done),
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            PrimaryButton(stringResource(Res.string.back), onBack)
            return@AccountScaffold
        }
        PasswordField(
            value = state.current, onValueChange = viewModel::onCurrent,
            label = stringResource(Res.string.current_password), imeAction = ImeAction.Next,
            error = when {
                state.wrongCurrent -> stringResource(Res.string.error_wrong_password)
                state.showErrors && state.current.isEmpty() -> stringResource(Res.string.error_current_password_missing)
                else -> null
            },
        )
        PasswordField(
            value = state.password, onValueChange = viewModel::onPassword,
            label = stringResource(Res.string.new_password), imeAction = ImeAction.Next,
            supportingText = stringResource(Res.string.password_rules, PasswordPolicy.MIN_LENGTH),
            error = when {
                !state.showErrors -> null
                state.sameAsCurrent -> stringResource(Res.string.error_password_same)
                else -> state.passwordErrors.filter { it != PasswordError.MISMATCH }.firstMessage()
            },
        )
        PasswordField(
            value = state.confirmPassword, onValueChange = viewModel::onConfirm,
            label = stringResource(Res.string.confirm_password),
            error = if (state.showErrors && PasswordError.MISMATCH in state.passwordErrors) {
                stringResource(Res.string.error_password_mismatch)
            } else {
                null
            },
            onImeAction = { focus.clearFocus(); viewModel.submit() },
        )
        ErrorMessage(state.error?.message())
        PrimaryButton(stringResource(Res.string.update_password), onClick = { focus.clearFocus(); viewModel.submit() }, loading = state.saving)
    }
}

@Composable
fun DeleteAccountScreen(onBack: () -> Unit, viewModel: DeleteAccountViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var confirm by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    AccountScaffold(stringResource(Res.string.delete_profile), onBack) {
        Text(stringResource(Res.string.delete_profile_intro), style = MaterialTheme.typography.bodyLarge)
        listOf(Res.string.delete_profile_point_personal, Res.string.delete_profile_point_records, Res.string.delete_profile_point_payments, Res.string.delete_profile_point_log)
            .forEach { Text("• " + stringResource(it), style = MaterialTheme.typography.bodyMedium) }

        val status = state.status
        when {
            state.loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            status == null -> {
                ErrorMessage(state.error?.message())
                SecondaryButton(stringResource(Res.string.retry), onClick = viewModel::refresh)
            }
            !state.allowed -> {
                if (status.onlyAdmin) MessageCard(title = stringResource(Res.string.delete_profile_only_admin))
                if (status.activePatients > 0) {
                    MessageCard(
                        title = pluralStringResource(Res.plurals.delete_profile_active_patients, status.activePatients, status.activePatients),
                        body = stringResource(Res.string.delete_profile_active_patients_help),
                    )
                }
                if (state.unsynced > 0) {
                    MessageCard(title = stringResource(Res.string.delete_profile_unsynced))
                    SecondaryButton(stringResource(Res.string.retry), onClick = viewModel::refresh)
                }
            }
            else -> {
                if (status.lockedPatients > 0) {
                    MessageCard(title = pluralStringResource(Res.plurals.delete_profile_locked, status.lockedPatients, status.lockedPatients))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(state.understood, role = Role.Checkbox, onValueChange = viewModel::onUnderstood),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = state.understood, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                    Text(stringResource(Res.string.delete_profile_understood), style = MaterialTheme.typography.bodyLarge)
                }
                PasswordField(
                    value = state.password, onValueChange = viewModel::onPassword,
                    label = stringResource(Res.string.current_password),
                    error = if (state.wrongPassword) stringResource(Res.string.error_wrong_password) else null,
                    onImeAction = { focus.clearFocus() },
                )
                ErrorMessage(state.authError?.message() ?: state.error?.message())
                Button(
                    onClick = { focus.clearFocus(); confirm = true },
                    enabled = state.canDelete,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (state.deleting) CircularProgressIndicator(Modifier.heightIn(max = 24.dp)) else Text(stringResource(Res.string.delete_profile))
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(Res.string.delete_profile_confirm_title)) },
            text = { Text(stringResource(Res.string.delete_profile_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; viewModel.delete() }) {
                    Text(stringResource(Res.string.delete_profile), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}
