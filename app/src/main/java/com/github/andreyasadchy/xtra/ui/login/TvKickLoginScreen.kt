package com.github.andreyasadchy.xtra.ui.login

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.tv.ButtonRow
import com.github.andreyasadchy.xtra.ui.tv.TvColors
import androidx.compose.ui.graphics.Color as ComposeColor

/** What the TV login page shows: the choice of the way to log in, or the QR code of the companion page. */
data class TvKickLoginState(
    val username: String?,
    /** The address of the companion page while it waits for the phone, else null. */
    val companionUrl: String? = null,
    val qr: Bitmap? = null,
    /** Result of the last try or what went wrong, shown under the title. */
    val message: String? = null,
    val busy: Boolean = false,
)

@Composable
fun TvKickLoginScreen(
    state: TvKickLoginState,
    onCompanion: () -> Unit,
    onWebView: () -> Unit,
    onLogout: () -> Unit,
    onDone: () -> Unit,
    onCancelCompanion: () -> Unit,
) {
    val firstRequester = remember { FocusRequester() }
    val doneRequester = remember { FocusRequester() }
    LaunchedEffect(state.companionUrl != null, state.username) {
        runCatching { (if (state.companionUrl != null) doneRequester else firstRequester).requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFF0B0E0F))
            .padding(horizontal = 56.dp, vertical = 24.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.tv_login_title), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (state.username != null) stringResource(R.string.tv_login_status_user, state.username) else stringResource(R.string.tv_login_status_none),
                        fontSize = 16.sp,
                        color = ComposeColor.White,
                    )
                    if (state.message != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(state.message, fontSize = 15.sp, color = TvColors.accent)
                    }
                }
                Spacer(Modifier.width(24.dp))
                if (state.companionUrl != null) {
                    ButtonRow(stringResource(R.string.kick_login_cancel), Modifier.width(200.dp).focusRequester(doneRequester), onClick = onCancelCompanion)
                } else {
                    if (state.username != null) {
                        ButtonRow(stringResource(R.string.log_out), Modifier.width(200.dp), onClick = onLogout)
                        Spacer(Modifier.width(12.dp))
                    }
                    ButtonRow(stringResource(R.string.tv_login_done_button), Modifier.width(200.dp).focusRequester(doneRequester), onClick = onDone)
                }
            }
            Spacer(Modifier.height(16.dp))
            if (state.companionUrl != null) {
                CompanionPanel(state)
            } else {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    MethodCard(
                        title = stringResource(R.string.kick_login_qr_title),
                        description = stringResource(R.string.kick_login_qr_description),
                        buttonLabel = stringResource(R.string.kick_login_qr_button),
                        enabled = !state.busy,
                        requester = firstRequester,
                        onClick = onCompanion,
                        modifier = Modifier.weight(1f),
                    )
                    MethodCard(
                        title = stringResource(R.string.kick_login_web_title),
                        description = stringResource(R.string.kick_login_web_description),
                        buttonLabel = stringResource(R.string.kick_login_web_button),
                        enabled = !state.busy,
                        requester = null,
                        onClick = onWebView,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompanionPanel(state: TvKickLoginState) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
        state.qr?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(320.dp).clip(RoundedCornerShape(12.dp)).background(ComposeColor.White).padding(8.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.kick_login_qr_steps_title), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.kick_login_qr_steps), fontSize = 17.sp, color = ComposeColor.White)
            Spacer(Modifier.height(14.dp))
            Text(state.companionUrl.orEmpty(), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TvColors.accent)
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.kick_login_qr_waiting), fontSize = 15.sp, color = TvColors.secondaryText)
        }
    }
}

@Composable
private fun MethodCard(
    title: String,
    description: String,
    buttonLabel: String,
    enabled: Boolean,
    requester: FocusRequester?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(TvColors.item)
            .padding(horizontal = 22.dp, vertical = 16.dp)
    ) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
        Spacer(Modifier.height(10.dp))
        description.split('\n').filter { it.isNotBlank() }.forEach {
            Text(it, fontSize = 16.sp, color = ComposeColor.White, modifier = Modifier.padding(top = 3.dp))
        }
        Spacer(Modifier.weight(1f).height(8.dp))
        ButtonRow(
            buttonLabel,
            Modifier.then(if (requester != null) Modifier.focusRequester(requester) else Modifier).align(Alignment.CenterHorizontally),
            onClick = { if (enabled) onClick() },
        )
    }
}
