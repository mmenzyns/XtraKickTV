package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.chat.ChannelPointReward
import com.github.andreyasadchy.xtra.model.kick.KickDropCampaignFull
import com.github.andreyasadchy.xtra.model.kick.KickDropRewardItem
import com.github.andreyasadchy.xtra.repository.KickRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.text.NumberFormat
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * TV side panel for Kick Channel Points custom rewards redemption
 * and active Kick Drops progress / instant claiming.
 */
object TvRewardsPanel {

    private data class TvDropEntry(
        val campaign: KickDropCampaignFull,
        val reward: KickDropRewardItem,
    )

    fun show(
        context: Context,
        channelId: String?,
        channelLogin: String?,
        gameId: String? = null,
        gameName: String? = null,
    ) {
        val app = context.applicationContext as XtraApp
        val kickRepo = app.xtraModule.kickRepository
        val rewardsRepo = app.xtraModule.kickRewardsRepository
        val nf = NumberFormat.getInstance()

        TvDialogs.show(context) { dismiss ->
            val scope = rememberCoroutineScope()
            var refreshTick by remember { mutableIntStateOf(0) }
            var loading by remember { mutableStateOf(true) }
            var store by remember { mutableStateOf<KickRepository.ChannelPointRewardsResult?>(null) }
            var drops by remember { mutableStateOf<List<TvDropEntry>>(emptyList()) }
            var claimedKeys by remember { mutableStateOf(emptySet<String>()) }
            var busy by remember { mutableStateOf(false) }
            val firstRequester = remember { FocusRequester() }
            val lastRequester = remember { FocusRequester() }
            val closeRequester = remember { FocusRequester() }
            val scrollState = androidx.compose.foundation.rememberScrollState()
            var initialFocusDone by remember { mutableStateOf(false) }
            var manualTailScrollAnchor by remember { mutableIntStateOf(-1) }

            LaunchedEffect(refreshTick) {
                loading = true
                val storeDeferred = async {
                    if (!channelLogin.isNullOrBlank()) {
                        runCatching { kickRepo.getChannelPointRewards(channelLogin, channelId, forceRefresh = refreshTick > 0) }.getOrNull()
                    } else {
                        null
                    }
                }
                val dropsDeferred = async {
                    runCatching {
                        rewardsRepo.getAllDropCampaigns().flatMap { campaign ->
                            campaign.rewards.map { reward -> TvDropEntry(campaign, reward) }
                        }
                    }.getOrDefault(emptyList())
                }
                store = storeDeferred.await()
                drops = dropsDeferred.await()
                loading = false
            }

            fun isDropClaimable(entry: TvDropEntry): Boolean {
                val r = entry.reward
                return !r.claimed && r.id !in claimedKeys && r.isClaimable
            }

            val currentStore = store
            val visibleDrops = drops.filter { entry ->
                !entry.reward.claimed && entry.reward.id !in claimedKeys
            }
            val hasStreamCategory = !gameId.isNullOrBlank() || !gameName.isNullOrBlank()
            fun matchesStreamCategory(entry: TvDropEntry): Boolean {
                val catId = entry.campaign.category?.id?.toString()
                val catName = entry.campaign.category?.name
                if (!gameId.isNullOrBlank() && !catId.isNullOrBlank()) {
                    return catId == gameId
                }
                if (!gameName.isNullOrBlank() && !catName.isNullOrBlank()) {
                    return catName.equals(gameName, ignoreCase = true)
                }
                return false
            }
            val streamDrops = if (hasStreamCategory) visibleDrops.filter(::matchesStreamCategory) else visibleDrops
            val otherDrops = if (hasStreamCategory) visibleDrops.filterNot(::matchesStreamCategory) else emptyList()

            val rewardsList: List<ChannelPointReward> = if (!channelLogin.isNullOrBlank()) currentStore?.rewards.orEmpty() else emptyList()
            val claimableDropsCount = streamDrops.count(::isDropClaimable) + otherDrops.count(::isDropClaimable)
            val totalInteractive = rewardsList.size + claimableDropsCount

            SidePanel(
                title = context.getString(R.string.tv_points_and_drops),
                width = 480.dp,
                scrollable = true,
                scrollState = scrollState,
                footer = {
                    ButtonRow(
                        label = context.getString(R.string.close_player),
                        modifier = Modifier
                            .focusRequester(closeRequester)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.DirectionDown -> {
                                        if (scrollState.value < scrollState.maxValue - 4) {
                                            scope.launch {
                                                scrollState.animateScrollTo((scrollState.value + 220).coerceAtMost(scrollState.maxValue))
                                            }
                                            true
                                        } else {
                                            true
                                        }
                                    }
                                    Key.DirectionUp -> {
                                        if (totalInteractive == 0) {
                                            if (scrollState.value > 0) {
                                                scope.launch {
                                                    scrollState.animateScrollTo((scrollState.value - 220).coerceAtLeast(0))
                                                }
                                            }
                                            true
                                        } else if (manualTailScrollAnchor >= 0) {
                                            val targetAnchor = manualTailScrollAnchor
                                            val prev = (scrollState.value - 220).coerceAtLeast(targetAnchor)
                                            if (prev <= targetAnchor + 4) {
                                                manualTailScrollAnchor = -1
                                                runCatching { lastRequester.requestFocus() }
                                                scope.launch {
                                                    androidx.compose.runtime.withFrameNanos { }
                                                    scrollState.animateScrollTo(targetAnchor)
                                                }
                                            } else {
                                                scope.launch { scrollState.animateScrollTo(prev) }
                                            }
                                            true
                                        } else {
                                            runCatching { lastRequester.requestFocus() }
                                            true
                                        }
                                    }
                                    else -> false
                                }
                            },
                        onClick = dismiss,
                    )
                },
            ) {
                var interactiveCursor = 0
                fun nextInteractiveModifier(): Modifier {
                    val idx = interactiveCursor++
                    val isFirst = idx == 0
                    val isLast = idx == totalInteractive - 1
                    var m: Modifier = Modifier
                    if (isFirst) m = m.focusRequester(firstRequester)
                    if (isLast) m = m.focusRequester(lastRequester)
                    if (isFirst || isLast) {
                        m = m.onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionDown -> {
                                    if (isLast) {
                                        if (scrollState.value < scrollState.maxValue - 4) {
                                            manualTailScrollAnchor = scrollState.value
                                            val next = (scrollState.value + 220).coerceAtMost(scrollState.maxValue)
                                            runCatching { closeRequester.requestFocus() }
                                            scope.launch { scrollState.animateScrollTo(next) }
                                        } else {
                                            manualTailScrollAnchor = -1
                                            runCatching { closeRequester.requestFocus() }
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                Key.DirectionUp -> {
                                    if (isFirst && scrollState.value > 0) {
                                        scope.launch {
                                            scrollState.animateScrollTo((scrollState.value - 220).coerceAtLeast(0))
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                else -> false
                            }
                        }
                    }
                    return m
                }

                if (!channelLogin.isNullOrBlank()) {
                    val pointsTitle = context.getString(R.string.tv_points_default_name)
                    val balanceText = currentStore?.balance?.let { nf.format(it) } ?: "—"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_diamond),
                            contentDescription = null,
                            tint = TvColors.accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = context.getString(R.string.tv_points_balance, pointsTitle, balanceText),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = ComposeColor.White,
                        )
                    }

                    Spacer(Modifier.height(6.dp))
                    if (!loading && rewardsList.isEmpty()) {
                        Text(
                            text = context.getString(R.string.tv_points_no_rewards),
                            fontSize = 14.sp,
                            color = TvColors.secondaryText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    } else {
                        val balance = currentStore?.balance ?: Int.MAX_VALUE
                        rewardsList.forEach { reward ->
                            val rewardCost = reward.cost ?: 0
                            val rewardEnabled = reward.isEnabled != false
                            val rewardTitle = reward.title ?: context.getString(R.string.tv_points_default_name)
                            val affordable = balance >= rewardCost
                            val canRedeem = rewardEnabled && affordable && !reward.id.isNullOrBlank()
                            val costFormatted = nf.format(rewardCost)
                            val statusNote = when {
                                !rewardEnabled -> context.getString(R.string.tv_points_paused)
                                !affordable -> context.getString(R.string.tv_points_insufficient)
                                else -> null
                            }

                            FocusRow(
                                modifier = nextInteractiveModifier(),
                                onClick = {
                                    if (busy) return@FocusRow
                                    if (!canRedeem) {
                                        statusNote?.let {
                                            TvToast.makeText(context, it, Toast.LENGTH_SHORT).show()
                                        }
                                        return@FocusRow
                                    }
                                    val targetRewardId = reward.id ?: return@FocusRow
                                    if (reward.isUserInputRequired == true) {
                                        TvDialogs.show(context) { dismissInput ->
                                            ChatComposer(
                                                title = rewardTitle,
                                                hint = reward.prompt?.takeIf { it.isNotBlank() }
                                                    ?: context.getString(R.string.tv_points_input_hint),
                                                sendLabel = context.getString(R.string.tv_points_redeem_action, costFormatted),
                                            ) { inputText ->
                                                val trimmed = inputText.trim()
                                                if (trimmed.isNotEmpty()) {
                                                    dismissInput()
                                                    busy = true
                                                    scope.launch {
                                                        val err = runCatching {
                                                            kickRepo.redeemKickWebReward(
                                                                channelSlug = channelLogin,
                                                                rewardId = targetRewardId,
                                                                userInput = trimmed,
                                                            )
                                                        }.exceptionOrNull()
                                                        TvToast.makeText(
                                                            context,
                                                            if (err == null) {
                                                                context.getString(R.string.tv_points_redeemed_ok, rewardTitle)
                                                            } else {
                                                                context.getString(R.string.tv_points_redeem_failed, err.message ?: "ERROR")
                                                            },
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                        busy = false
                                                        refreshTick++
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        TvDialogs.show(context) { dismissConfirm ->
                                            val confirmReq = remember { FocusRequester() }
                                            SidePanel(
                                                title = context.getString(R.string.tv_points_redeem_confirm, rewardTitle, costFormatted),
                                                subtitle = reward.prompt?.takeIf { it.isNotBlank() },
                                                scrollable = true,
                                            ) {
                                                ButtonRow(
                                                    label = context.getString(R.string.tv_points_redeem_action, costFormatted),
                                                    modifier = Modifier.focusRequester(confirmReq),
                                                ) {
                                                    dismissConfirm()
                                                    busy = true
                                                    scope.launch {
                                                        val err = runCatching {
                                                            kickRepo.redeemKickWebReward(
                                                                channelSlug = channelLogin,
                                                                rewardId = targetRewardId,
                                                                userInput = null,
                                                            )
                                                        }.exceptionOrNull()
                                                        TvToast.makeText(
                                                            context,
                                                            if (err == null) {
                                                                context.getString(R.string.tv_points_redeemed_ok, rewardTitle)
                                                            } else {
                                                                context.getString(R.string.tv_points_redeem_failed, err.message ?: "ERROR")
                                                            },
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                        busy = false
                                                        refreshTick++
                                                    }
                                                }
                                                ButtonRow(label = context.getString(android.R.string.cancel)) {
                                                    dismissConfirm()
                                                }
                                                LaunchedEffect(Unit) {
                                                    runCatching { confirmReq.requestFocus() }
                                                }
                                            }
                                        }
                                    }
                                },
                            ) { focused ->
                                val fg = if (focused) TvColors.onFocused else if (canRedeem) ComposeColor.White else TvColors.secondaryText
                                val sub = if (focused) TvColors.onFocused.copy(alpha = 0.78f) else TvColors.secondaryText
                                Column(Modifier.fillMaxWidth()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = rewardTitle,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = fg,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = "💎 $costFormatted",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (focused) TvColors.onFocused else if (affordable) TvColors.accent else TvColors.secondaryText,
                                        )
                                    }
                                    val secondLine = buildString {
                                        if (!reward.prompt.isNullOrBlank()) {
                                            append(reward.prompt)
                                        }
                                        if (!statusNote.isNullOrBlank()) {
                                            if (isNotEmpty()) append(" · ")
                                            append(statusNote)
                                        }
                                    }
                                    if (secondLine.isNotEmpty()) {
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = secondLine,
                                            fontSize = 13.sp,
                                            color = sub,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }

                // Kick Drops Section (current stream category)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.tv_ic_gift),
                        contentDescription = null,
                        tint = TvColors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = context.getString(R.string.tv_drops_section),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = ComposeColor.White,
                    )
                }

                val claimDrop: (TvDropEntry) -> Unit = { entry ->
                    if (!busy && isDropClaimable(entry)) {
                        busy = true
                        scope.launch {
                            val ok = runCatching {
                                rewardsRepo.claimDropReward(entry.reward.id, entry.campaign.id)
                            }.isSuccess
                            if (ok) {
                                claimedKeys = claimedKeys + entry.reward.id
                                TvToast.makeText(
                                    context,
                                    context.getString(R.string.tv_points_redeemed_ok, entry.reward.name),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            busy = false
                            refreshTick++
                        }
                    }
                }

                if (!loading && streamDrops.isEmpty()) {
                    Text(
                        text = context.getString(
                            if (hasStreamCategory && otherDrops.isNotEmpty()) R.string.tv_drops_none_stream else R.string.tv_drops_none,
                        ),
                        fontSize = 14.sp,
                        color = TvColors.secondaryText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                } else {
                    streamDrops.forEach { drop ->
                        val claimable = isDropClaimable(drop)
                        DropItemRow(
                            context = context,
                            drop = drop,
                            modifier = if (claimable) nextInteractiveModifier() else Modifier,
                            onClaim = { claimDrop(drop) },
                        )
                    }
                }

                if (otherDrops.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.tv_ic_gift),
                            contentDescription = null,
                            tint = TvColors.secondaryText,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = context.getString(R.string.tv_drops_other_section),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = ComposeColor.White,
                        )
                    }
                    otherDrops.forEach { drop ->
                        val claimable = isDropClaimable(drop)
                        DropItemRow(
                            context = context,
                            drop = drop,
                            modifier = if (claimable) nextInteractiveModifier() else Modifier,
                            onClaim = { claimDrop(drop) },
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                val hasTopFocusable = totalInteractive > 0 && rewardsList.isNotEmpty()
                LaunchedEffect(loading, totalInteractive) {
                    if (loading && !initialFocusDone) {
                        runCatching { closeRequester.requestFocus() }
                    } else if (!loading && !initialFocusDone) {
                        initialFocusDone = true
                        manualTailScrollAnchor = -1
                        androidx.compose.runtime.withFrameNanos { }
                        scrollState.scrollTo(0)
                        if (hasTopFocusable) {
                            runCatching { firstRequester.requestFocus() }
                            scrollState.scrollTo(0)
                        } else if (totalInteractive > 0 && scrollState.maxValue == 0) {
                            runCatching { firstRequester.requestFocus() }
                        } else {
                            runCatching { closeRequester.requestFocus() }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DropItemRow(
        context: Context,
        drop: TvDropEntry,
        modifier: Modifier,
        onClaim: () -> Unit,
    ) {
        val reqMin = ((drop.reward.requiredUnits + 59L) / 60L).toInt().coerceAtLeast(1)
        val curMin = (drop.reward.currentUnits / 60L).toInt().coerceIn(0, reqMin)
        val progress = drop.reward.progressFraction.toFloat().coerceIn(0f, 1f)
        val pct = (progress * 100f).toInt()
        val remaining = (reqMin - curMin).coerceAtLeast(0)
        val claimable = drop.reward.isClaimable
        val statusText = if (claimable) {
            context.getString(R.string.tv_drops_ready_claim)
        } else {
            context.getString(R.string.tv_drops_remaining, pct, remaining)
        }

        @Composable
        fun DropContent(focused: Boolean) {
            val fg = if (focused) TvColors.onFocused else ComposeColor.White
            val sub = if (focused) TvColors.onFocused.copy(alpha = 0.8f) else TvColors.secondaryText
            val catName = drop.campaign.category?.name
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = buildString {
                        if (!catName.isNullOrBlank()) {
                            append(catName)
                            append(" · ")
                        }
                        append(drop.reward.name)
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (focused) TvColors.onFocused.copy(alpha = 0.22f) else ComposeColor(0x33FFFFFF)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (focused) TvColors.onFocused else TvColors.accent),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = statusText,
                    fontSize = 13.sp,
                    fontWeight = if (claimable) FontWeight.Bold else FontWeight.Normal,
                    color = if (claimable && !focused) TvColors.accent else sub,
                )
            }
        }

        if (claimable) {
            FocusRow(
                modifier = modifier,
                onClick = onClaim,
            ) { focused ->
                DropContent(focused = focused)
            }
        } else {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(ComposeColor(0x14FFFFFF))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                DropContent(focused = false)
            }
        }
    }
}
