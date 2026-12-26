package com.myclinic.app.ui.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.myclinic.app.ui.components.MessageCard
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.profile.AccountScaffold
import com.myclinic.shared.resources.*
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Name, version, help and legal notices. The same for every kind of account. */
@Composable
@OptIn(ExperimentalResourceApi::class)
fun AboutScreen(onBack: () -> Unit, info: AppInfo = koinInject()) {
    val clipboard = LocalClipboardManager.current
    val links = LocalUriHandler.current
    var copied by remember { mutableStateOf(false) }
    var licences by rememberSaveable { mutableStateOf(false) }
    // No email or browser app: nothing to open.
    fun open(url: String) { runCatching { links.openUri(url) } }

    AccountScaffold(stringResource(Res.string.about_title), onBack) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(Res.drawable.app_logo), contentDescription = null, modifier = Modifier.size(64.dp))
            Column {
                Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(Res.string.about_version, info.version), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (info.isTest) MessageCard(stringResource(Res.string.about_test), stringResource(Res.string.about_test_help))

        HorizontalDivider()
        Text(stringResource(Res.string.about_support), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(Res.string.about_support_help), style = MaterialTheme.typography.bodyMedium)
        Text(info.device, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SecondaryButton(stringResource(if (copied) Res.string.about_copied else Res.string.about_copy), {
            clipboard.setText(AnnotatedString(info.supportDetails))
            copied = true
        })
        AppContact.supportEmail?.let { LinkButton(it) { open("mailto:$it") } }

        HorizontalDivider()
        Text(stringResource(Res.string.about_medical), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(Res.string.about_medical_text), style = MaterialTheme.typography.bodyMedium)

        HorizontalDivider()
        AppContact.privacyPolicyUrl?.let { LinkButton(stringResource(Res.string.about_privacy)) { open(it) } }
        AppContact.termsUrl?.let { LinkButton(stringResource(Res.string.about_terms)) { open(it) } }
        LinkButton(stringResource(Res.string.about_licences)) { licences = !licences }
        if (licences) {
            val text by produceState("") { value = Res.readBytes("files/licenses.txt").decodeToString() }
            // Legal texts exist only in English.
            Text(text, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Left),
                modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LinkButton(text: String, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }

/** "Version 1.0.64", also for people who can't sign in. */
@Composable
fun VersionLine(info: AppInfo = koinInject()) {
    val version = stringResource(Res.string.about_version, info.version)
    Text(if (info.isTest) "$version · ${stringResource(Res.string.about_test)}" else version, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
}
