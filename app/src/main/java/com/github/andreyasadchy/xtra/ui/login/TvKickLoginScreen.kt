package com.github.andreyasadchy.xtra.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.tv.ButtonRow
import com.github.andreyasadchy.xtra.ui.tv.TvColors
import androidx.compose.ui.graphics.Color as ComposeColor

/** What the TV login page shows. */
data class TvKickLoginState(
    val username: String?,
    /** Result of the last try or what went wrong, shown under the title. */
    val message: String? = null,
)

@Composable
fun TvKickLoginScreen(
    state: TvKickLoginState,
    onWebView: () -> Unit,
    onLogout: () -> Unit,
    onDone: () -> Unit,
) {
    val loginRequester = remember { FocusRequester() }
    val doneRequester = remember { FocusRequester() }
    LaunchedEffect(state.username) {
        runCatching { (if (state.username == null) loginRequester else doneRequester).requestFocus() }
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
                if (state.username != null) {
                    ButtonRow(stringResource(R.string.log_out), Modifier.width(200.dp), onClick = onLogout)
                    Spacer(Modifier.width(12.dp))
                }
                ButtonRow(stringResource(R.string.tv_login_done_button), Modifier.width(200.dp).focusRequester(doneRequester), onClick = onDone)
            }
            Spacer(Modifier.height(24.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TvColors.item)
                    .padding(horizontal = 22.dp, vertical = 16.dp)
            ) {
                Text(stringResource(R.string.kick_login_web_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = ComposeColor.White)
                Spacer(Modifier.height(10.dp))
                stringResource(R.string.kick_login_web_description).split('\n').filter { it.isNotBlank() }.forEach {
                    Text(it, fontSize = 16.sp, color = ComposeColor.White, modifier = Modifier.padding(top = 3.dp))
                }
                Spacer(Modifier.height(16.dp))
                ButtonRow(
                    stringResource(R.string.kick_login_web_button),
                    Modifier.width(280.dp).focusRequester(loginRequester).align(Alignment.CenterHorizontally),
                    onClick = onWebView,
                )
            }
        }
    }
}
