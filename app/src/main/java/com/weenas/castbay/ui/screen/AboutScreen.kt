package com.weenas.castbay.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import com.weenas.castbay.BuildConfig
import com.weenas.castbay.R
import com.weenas.castbay.service.NetworkCheck
import com.weenas.castbay.service.UpdateInstall
import com.weenas.castbay.ui.isNarrowScreen
import com.weenas.castbay.ui.SegmentedChoice
import com.weenas.castbay.ui.usingKeys
import com.weenas.castbay.util.AppVersion
import com.weenas.castbay.util.LogReport
import com.weenas.castbay.viewmodel.AirPlayViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The About tab in Settings. Legal documents and diagnostics stay inside the app. */
@Composable
fun AboutScreen(viewModel: AirPlayViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val usageStatsOn by viewModel.usageStatsOn.collectAsState()
    val sharingEnabled = usageStatsOn || settings.sendErrorReports
    val version = remember { AppVersion.name(context) }
    val update by viewModel.update.collectAsState()
    var subPage by remember { mutableStateOf<AboutSubPage?>(null) }
    var lastSubPage by remember { mutableStateOf(AboutSubPage.TERMS) }
    var restoreSubPageFocus by remember { mutableStateOf(false) }
    var upload by remember { mutableStateOf<AboutUpload?>(null) }
    val netcheckFocus = remember { FocusRequester() }
    val diagnosticsFocus = remember { FocusRequester() }
    val termsFocus = remember { FocusRequester() }
    val privacyFocus = remember { FocusRequester() }
    val licensesFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val keys = usingKeys()

    androidx.activity.compose.BackHandler(enabled = subPage != null) {
        subPage = null
        restoreSubPageFocus = true
    }

    LaunchedEffect(subPage, restoreSubPageFocus) {
        if (subPage == null && restoreSubPageFocus) {
            val requester = when (lastSubPage) {
                AboutSubPage.NETCHECK -> netcheckFocus
                AboutSubPage.DIAGNOSTICS -> diagnosticsFocus
                AboutSubPage.TERMS -> termsFocus
                AboutSubPage.PRIVACY -> privacyFocus
                AboutSubPage.LICENSES -> licensesFocus
            }
            runCatching { requester.requestFocus() }
            restoreSubPageFocus = false
        }
    }

    if (subPage != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            when (subPage) {
                AboutSubPage.NETCHECK -> NetworkCheckPanel()
                AboutSubPage.DIAGNOSTICS -> DiagnosticsScreen(inline = true)
                AboutSubPage.TERMS -> LegalDocumentScreen(
                    title = stringResource(R.string.legal_terms_title),
                    effectiveDate = stringResource(R.string.legal_effective_date),
                    asset = "legal/terms",
                    document = AboutDocument.TERMS,
                    inline = true
                )
                AboutSubPage.PRIVACY -> LegalDocumentScreen(
                    title = stringResource(R.string.legal_privacy_title),
                    effectiveDate = stringResource(R.string.legal_effective_date),
                    asset = "legal/privacy",
                    document = AboutDocument.PRIVACY,
                    inline = true
                )
                AboutSubPage.LICENSES -> LicensesScreen(onClose = { subPage = null; restoreSubPageFocus = true }, inline = true)
                null -> Unit
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        AboutRow(stringResource(R.string.report_upload)) {
            HomeButton(stringResource(R.string.about_upload_logs), onClick = {
                upload = AboutUpload.Preparing
                scope.launch {
                    val text = withContext(Dispatchers.IO) { LogReport.build(context) }
                    upload = AboutUpload.Confirm(text)
                }
            })
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(com.weenas.castbay.ui.theme.Palette.Hairline))
        AboutRow(stringResource(R.string.netcheck_heading)) {
            HomeButton(stringResource(R.string.netcheck_run), modifier = Modifier.focusRequester(netcheckFocus), onClick = {
                lastSubPage = AboutSubPage.NETCHECK
                subPage = AboutSubPage.NETCHECK
            })
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(com.weenas.castbay.ui.theme.Palette.Hairline))
        AboutRow("${stringResource(R.string.info_version)} $version") {
            val latest = update
            if (latest == null) {
                CheckAction(viewModel)
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        stringResource(R.string.about_update, latest.version),
                        fontSize = 15.sp,
                        color = UPDATE_COLOR,
                        textAlign = TextAlign.End
                    )
                    val hasNotes = latest.notesSince(version).isNotEmpty()
                    if (BuildConfig.SELF_UPDATE && latest.apkUrls.isNotEmpty()) {
                        UpdateAction(
                            viewModel,
                            latest.version,
                            modifier = Modifier.padding(top = 4.dp),
                            onNotes = if (hasNotes) viewModel::navigateToChangelog else null
                        )
                    } else if (hasNotes) {
                        HomeButton(stringResource(R.string.update_notes), muted = true, onClick = viewModel::navigateToChangelog)
                    }
                }
            }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(com.weenas.castbay.ui.theme.Palette.Hairline))
        AboutRow(stringResource(R.string.about_diagnostics)) {
            HomeButton(stringResource(R.string.about_diagnostics), modifier = Modifier.focusRequester(diagnosticsFocus), muted = true, onClick = {
                lastSubPage = AboutSubPage.DIAGNOSTICS
                subPage = AboutSubPage.DIAGNOSTICS
            })
        }

        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HomeButton(
                stringResource(R.string.about_terms),
                modifier = Modifier.focusRequester(termsFocus),
                muted = true,
                onClick = {
                    lastSubPage = AboutSubPage.TERMS
                    subPage = AboutSubPage.TERMS
                }
            )
            HomeButton(
                stringResource(R.string.about_privacy),
                modifier = Modifier.focusRequester(privacyFocus),
                muted = true,
                onClick = {
                    lastSubPage = AboutSubPage.PRIVACY
                    subPage = AboutSubPage.PRIVACY
                }
            )
            HomeButton(
                stringResource(R.string.about_licenses),
                modifier = Modifier.focusRequester(licensesFocus),
                muted = true,
                onClick = {
                    lastSubPage = AboutSubPage.LICENSES
                    subPage = AboutSubPage.LICENSES
                }
            )
        }
    }

    if (upload != null) {
        UploadLogDialog(
            upload = upload!!,
            onDismiss = { upload = null },
            onRetry = { text ->
                upload = AboutUpload.Sending
                scope.launch {
                    val result = withContext(Dispatchers.IO) { LogReport.upload(context, text, version) }
                    upload = result.fold(
                        { AboutUpload.Done(it) },
                        { AboutUpload.Failed(text, it is LogReport.TooManyReports, LogReport.reason(it)) }
                    )
                }
            }
        )
    }
}

@Composable
private fun AboutRow(label: String, control: @Composable () -> Unit) {
    val narrow = isNarrowScreen()
    if (narrow) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(label, color = Color.White, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { control() }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f))
            control()
        }
    }
}

private sealed interface AboutUpload {
    data object Preparing : AboutUpload
    data class Confirm(val text: String) : AboutUpload
    data object Sending : AboutUpload
    data class Done(val id: String) : AboutUpload
    data class Failed(val text: String, val tooMany: Boolean, val reason: String) : AboutUpload
}

@Composable
private fun UploadLogDialog(upload: AboutUpload, onDismiss: () -> Unit, onRetry: (String) -> Unit) {
    val message = when (upload) {
        AboutUpload.Preparing -> stringResource(R.string.report_preparing)
        AboutUpload.Sending -> stringResource(R.string.report_sending)
        is AboutUpload.Confirm -> stringResource(R.string.report_confirm, (upload.text.toByteArray().size + 1023) / 1024)
        is AboutUpload.Done -> stringResource(R.string.report_done) + " " + upload.id
        is AboutUpload.Failed -> if (upload.tooMany) stringResource(R.string.report_too_many)
            else stringResource(R.string.report_failed, upload.reason)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.about_upload_logs)) },
        text = { Text(message) },
        confirmButton = {
            val sendFocus = remember { FocusRequester() }
            LaunchedEffect(upload) {
                if (upload is AboutUpload.Confirm) runCatching { sendFocus.requestFocus() }
            }
            when (upload) {
                is AboutUpload.Confirm -> HomeButton(stringResource(R.string.report_send), modifier = Modifier.focusRequester(sendFocus), onClick = { onRetry(upload.text) })
                is AboutUpload.Failed -> HomeButton(stringResource(R.string.report_retry), onClick = { onRetry(upload.text) })
                is AboutUpload.Done -> HomeButton(stringResource(R.string.close), onClick = onDismiss)
                else -> CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF79D9F7))
            }
        },
        dismissButton = {
            if (upload is AboutUpload.Confirm || upload is AboutUpload.Failed) {
                HomeButton(stringResource(R.string.report_cancel), muted = true, onClick = onDismiss)
            }
        }
    )
}

@Composable
private fun NetworkCheckPanel() {
    val context = LocalContext.current
    var results by remember { mutableStateOf<List<NetworkCheck.Result>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { NetworkCheck.run(context) }
            .onSuccess { results = it }
            .onFailure { failed = true }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Text(stringResource(R.string.netcheck_heading), style = com.weenas.castbay.ui.theme.Type.Title, color = com.weenas.castbay.ui.theme.Palette.Label)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.netcheck_intro),
            fontSize = 14.sp,
            color = Color.White.copy(alpha = 0.72f),
            modifier = Modifier.padding(bottom = 10.dp)
        )
        when {
            results != null -> LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(results!!.size) { index ->
                    CheckRow(results!![index], if (index == 0) Modifier.focusRequester(first) else Modifier)
                }
            }
            failed -> Text(stringResource(R.string.netcheck_failed), color = Color(0xFFFF8A80))
            else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp), color = Color(0xFF79D9F7))
                Text(stringResource(R.string.netcheck_running))
            }
        }
    }
}

@Composable
private fun NetworkCheckDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var results by remember { mutableStateOf<List<NetworkCheck.Result>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val keys = usingKeys()
    LaunchedEffect(Unit) {
        runCatching { NetworkCheck.run(context) }
            .onSuccess { results = it }
            .onFailure { failed = true }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.netcheck_heading)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.netcheck_intro),
                    fontSize = 14.sp,
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                when {
                    results != null -> LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(results!!.size) { index ->
                            CheckRow(results!![index], if (index == 0) Modifier.focusRequester(first) else Modifier)
                        }
                    }
                    failed -> Text(stringResource(R.string.netcheck_failed), color = Color(0xFFFF8A80))
                    else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = Color(0xFF79D9F7))
                        Text(stringResource(R.string.netcheck_running))
                    }
                }
            }
        },
        confirmButton = { HomeButton(stringResource(R.string.close), onClick = onDismiss) }
    )
    LaunchedEffect(results, keys) {
        if (keys && results != null) runCatching { first.requestFocus() }
    }
}

/** Checks for a newer version now, and says how it went. */
@Composable
private fun CheckAction(viewModel: AirPlayViewModel) {
    val state by viewModel.updateCheck.collectAsState()
    val checking = state == AirPlayViewModel.UpdateCheck.CHECKING
    Column(horizontalAlignment = Alignment.End) {
        HomeButton(
            text = stringResource(if (checking) R.string.update_checking else R.string.update_check),
            muted = checking,
            onClick = { if (!checking) viewModel.checkForUpdateNow() }
        )
        val note = when (state) {
            AirPlayViewModel.UpdateCheck.UP_TO_DATE -> R.string.update_latest
            AirPlayViewModel.UpdateCheck.FAILED -> R.string.update_check_failed
            else -> null
        }
        note?.let { Text(stringResource(it), fontSize = 14.sp, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(top = 4.dp)) }
    }
}

/** Downloads and installs the new version when pressed. */
@Composable
internal fun UpdateAction(
    viewModel: AirPlayViewModel,
    version: String,
    modifier: Modifier = Modifier.padding(vertical = 4.dp),
    onNotes: (() -> Unit)? = null
) {
    val state by viewModel.updateInstall.collectAsState()
    Column(modifier = modifier, horizontalAlignment = Alignment.End) {
        val busy = state is UpdateInstall.Downloading || state is UpdateInstall.Installing
        HomeButton(
            text = when (val s = state) {
                is UpdateInstall.Downloading -> s.progress?.let { stringResource(R.string.update_downloading, (it * 100).toInt()) }
                    ?: stringResource(R.string.update_downloading_unknown)
                is UpdateInstall.Failed -> stringResource(R.string.update_retry)
                else -> stringResource(R.string.update_install, version)
            },
            muted = busy,
            onClick = { if (!busy) viewModel.installUpdate() }
        )
        if (onNotes != null) HomeButton(stringResource(R.string.update_notes), Modifier.padding(top = 8.dp), muted = true, onClick = onNotes)
        val note = when (val s = state) {
            UpdateInstall.Installing -> R.string.update_installing
            is UpdateInstall.Failed -> when (s.reason) {
                UpdateInstall.Reason.DOWNLOAD -> R.string.update_failed_download
                UpdateInstall.Reason.CHECKSUM -> R.string.update_failed_checksum
                UpdateInstall.Reason.INSTALLER -> R.string.update_failed_installer
            }
            else -> null
        }
        note?.let { Text(stringResource(it), fontSize = 14.sp, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp)) }
    }
}

internal enum class AboutDocument { TERMS, PRIVACY, LICENSES }
internal enum class AboutSubPage { NETCHECK, DIAGNOSTICS, TERMS, PRIVACY, LICENSES }

private val UPDATE_COLOR = com.weenas.castbay.ui.theme.Palette.Blue

