package com.trainingapp.feature.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.trainingapp.contract.money.Money
import com.trainingapp.contract.policy.CancellationPolicy
import com.trainingapp.designsystem.component.AppBottomSheet
import com.trainingapp.designsystem.component.AppTextButton
import com.trainingapp.designsystem.component.DestructiveButton
import com.trainingapp.designsystem.component.InlineMessage
import com.trainingapp.designsystem.component.MessageTone
import com.trainingapp.designsystem.component.MonthCalendar
import com.trainingapp.designsystem.component.PersonPortrait
import com.trainingapp.designsystem.component.PrimaryButton
import com.trainingapp.designsystem.component.TonalButton
import com.trainingapp.designsystem.theme.AppShapes
import com.trainingapp.designsystem.theme.AppTheme
import com.trainingapp.designsystem.theme.Sizes
import com.trainingapp.designsystem.theme.Spacing
import com.trainingapp.feature.client.presentation.BookingSheetState
import com.trainingapp.feature.client.presentation.CancellationSheetState
import com.trainingapp.feature.client.presentation.RescheduleSheetState
import com.trainingapp.feature.client.resources.*
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import pl.trainer.domain.AvailableSlot
import pl.trainer.domain.ChargeKind
import pl.trainer.domain.Failure
import pl.trainer.domain.TrainerRef
import pl.trainer.ui.CancellationPolicySummary
import pl.trainer.ui.DateFormats

/* B2 sheets: booking request, reschedule request, cancellation with a server quote, and the read-only policy. */

@Composable
private fun SheetProgress() {
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.l), horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), color = AppTheme.colors.brandStrong)
    }
}

/** Working days as chips: "Mon 2", "Tue 3". */
@Composable
private fun DayChips(dates: List<LocalDate>, selected: LocalDate?, onSelect: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        dates.forEach { date ->
            FilterChip(
                selected = date == selected,
                onClick = { onSelect(date) },
                label = { Text(DateFormats.date(date, language(), "EEE d").replaceFirstChar { it.titlecase() }) },
                modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
                colors = chipColors(),
            )
        }
    }
}

@Composable
private fun SlotChips(slots: List<AvailableSlot>, loading: Boolean, selected: AvailableSlot?, zone: String, onSelect: (AvailableSlot) -> Unit) {
    Text(stringResource(Res.string.free_slots), style = AppTheme.type.label, color = AppTheme.colors.textSecondary)
    when {
        loading -> SheetProgress()
        slots.isEmpty() -> Text(stringResource(Res.string.no_free_slots), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
        else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            slots.forEach { slot ->
                FilterChip(
                    selected = slot == selected,
                    onClick = { onSelect(slot) },
                    label = { Text(DateFormats.time(slot.start, zone, language())) },
                    modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
                    colors = chipColors(),
                )
            }
        }
    }
}

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = AppTheme.colors.softAccent,
    selectedLabelColor = AppTheme.colors.onSoftAccent,
)

data class BookingSheetActions(
    val onTrainer: (String) -> Unit,
    val onChangeTrainer: () -> Unit,
    val onDate: (LocalDate) -> Unit,
    val onSlot: (AvailableSlot) -> Unit,
    val onPlace: (String) -> Unit,
    val onPolicyAccepted: (Boolean) -> Unit,
    val onShowPolicy: (CancellationPolicy) -> Unit,
    val onSend: () -> Unit,
    val onDismiss: () -> Unit,
    val onPayNow: (Boolean) -> Unit = {},
)

/**
 * "Request a session" in two steps: the client's trainers as round portraits, then the chosen trainer's details with
 * a month calendar, the free times of the picked day and the place. The client ticks the trainer's current policy
 * (never pre-ticked). Sending creates a request, not a booking.
 */
@Composable
fun BookingRequestSheet(
    state: BookingSheetState,
    trainers: List<TrainerRef>,
    today: LocalDate?,
    submitting: Boolean,
    offline: Boolean,
    actions: BookingSheetActions,
) {
    AppBottomSheet(onDismiss = actions.onDismiss, title = stringResource(Res.string.request_session)) {
        val trainerId = state.trainerId
        if (trainerId == null) {
            TrainerPicker(trainers, actions.onTrainer)
            return@AppBottomSheet
        }
        val options = state.options
        val trainer = options?.trainer ?: trainers.firstOrNull { it.id == trainerId }
        TrainerHeader(trainer, price = options?.price, canChange = state.canChangeTrainer && !submitting, onChange = actions.onChangeTrainer)
        when {
            state.loadingOptions -> SheetProgress()
            options == null -> InlineMessage(failureMessage(state.failure ?: Failure.Load), tone = MessageTone.Error)
            else -> {
                Text(stringResource(Res.string.choose_day), style = AppTheme.type.label, color = AppTheme.colors.textSecondary)
                val first = state.dates.firstOrNull()
                val last = state.dates.lastOrNull()
                if (first != null && last != null) {
                    val bookable = state.dates.toSet()
                    MonthCalendar(
                        selected = state.date,
                        today = today ?: first,
                        firstDate = first,
                        lastDate = last,
                        isSelectable = { it in bookable },
                        onSelect = actions.onDate,
                        language = language(),
                    )
                }
                val date = state.date
                if (date == null) {
                    Text(stringResource(Res.string.choose_day_hint), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
                } else {
                    Text(dayTitle(date), style = AppTheme.type.itemTitle, color = AppTheme.colors.text)
                    SlotChips(state.slots, state.loadingSlots, state.slot, options.timeZone, actions.onSlot)
                }
                if (options.places.size > 1) {
                    Text(stringResource(Res.string.place), style = AppTheme.type.label, color = AppTheme.colors.textSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        options.places.forEach { place ->
                            FilterChip(
                                selected = place == state.place,
                                onClick = { actions.onPlace(place) },
                                label = { Text(place) },
                                modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
                                colors = chipColors(),
                            )
                        }
                    }
                } else {
                    state.place?.let { Text(stringResource(Res.string.place_line, it), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary) }
                }
                Text(stringResource(Res.string.policy_heading, options.policy.version), style = AppTheme.type.label, color = AppTheme.colors.textSecondary)
                CancellationPolicySummary(options.policy.rules, price = options.price)
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = Sizes.minTouchTarget)
                        .toggleable(value = state.policyAccepted, role = Role.Checkbox, onValueChange = actions.onPolicyAccepted),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    Checkbox(checked = state.policyAccepted, onCheckedChange = null)
                    Text(stringResource(Res.string.accept_policy, options.trainer.name), style = AppTheme.type.body, color = AppTheme.colors.text, modifier = Modifier.weight(1f))
                }
                AppTextButton(stringResource(Res.string.show_policy), onClick = { actions.onShowPolicy(options.policy) })
                Text(stringResource(Res.string.booking_payment_heading), style = AppTheme.type.label, color = AppTheme.colors.textSecondary)
                Column(Modifier.selectableGroup()) {
                    listOf(true to Res.string.booking_pay_now, false to Res.string.booking_pay_cash).forEach { (payNow, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = Sizes.minTouchTarget)
                                .selectable(selected = state.payNow == payNow, role = Role.RadioButton, onClick = { actions.onPayNow(payNow) }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                        ) {
                            RadioButton(selected = state.payNow == payNow, onClick = null)
                            Text(stringResource(label), style = AppTheme.type.body, color = AppTheme.colors.text)
                        }
                    }
                }
                if (offline) InlineMessage(stringResource(Res.string.offline_action), tone = MessageTone.Offline)
                state.failure?.let { InlineMessage(failureMessage(it), tone = MessageTone.Error) }
                Text(
                    stringResource(if (state.payNow) Res.string.booking_pay_now_info else Res.string.request_not_booking),
                    style = AppTheme.type.compactBody,
                    color = AppTheme.colors.textSecondary,
                )
                PrimaryButton(
                    if (state.payNow) stringResource(Res.string.continue_to_payment, money(options.price)) else stringResource(Res.string.send_request),
                    onClick = actions.onSend,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.canSend,
                    loading = submitting,
                )
            }
        }
    }
}

/** The first step: the client's trainers as round portraits with the name below. Tapping one opens its details. */
@Composable
private fun TrainerPicker(trainers: List<TrainerRef>, onTrainer: (String) -> Unit) {
    if (trainers.isEmpty()) {
        Text(stringResource(Res.string.booking_no_trainer), style = AppTheme.type.body, color = AppTheme.colors.text)
        return
    }
    Text(stringResource(Res.string.choose_trainer_hint), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
    val chooseLabel = stringResource(Res.string.choose_trainer)
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        trainers.forEach { trainer ->
            Column(
                Modifier
                    .width(TrainerTileWidth)
                    .clip(AppShapes.card)
                    .clickable(role = Role.Button, onClickLabel = chooseLabel) { onTrainer(trainer.id) }
                    .padding(vertical = Spacing.s),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                PersonPortrait(trainer.initials, size = 72.dp, photoOf = trainer.id)
                Text(
                    trainer.name,
                    style = AppTheme.type.compactBody.copy(fontWeight = FontWeight.SemiBold),
                    color = AppTheme.colors.text,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val TrainerTileWidth = 96.dp

/** The chosen trainer at the top of the details: portrait, name and price, with a way back to the list. */
@Composable
private fun TrainerHeader(trainer: TrainerRef?, price: Money?, canChange: Boolean, onChange: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        PersonPortrait(trainer?.initials.orEmpty(), size = 64.dp, selected = true, photoOf = trainer?.id)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(trainer?.name.orEmpty(), style = AppTheme.type.itemTitle, color = AppTheme.colors.text)
            price?.let { Text(stringResource(Res.string.session_price, money(it)), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary) }
        }
        if (canChange) AppTextButton(stringResource(Res.string.change_trainer), onClick = onChange)
    }
}

data class RescheduleSheetActions(
    val onDate: (LocalDate) -> Unit,
    val onSlot: (AvailableSlot) -> Unit,
    val onSend: () -> Unit,
    val onDismiss: () -> Unit,
)

/** "Zmień termin": a free slot from the trainer's availability. The original session stays confirmed. */
@Composable
fun RescheduleSheet(state: RescheduleSheetState, submitting: Boolean, offline: Boolean, actions: RescheduleSheetActions) {
    val session = state.session
    AppBottomSheet(onDismiss = actions.onDismiss, title = stringResource(Res.string.reschedule)) {
        Text(
            stringResource(Res.string.current_time_line, shortDateTime(session.session.start, session.zone)),
            style = AppTheme.type.compactBody,
            color = AppTheme.colors.textSecondary,
        )
        DayChips(state.dates, state.date, actions.onDate)
        SlotChips(state.slots, state.loadingSlots, state.slot, session.zone, actions.onSlot)
        state.fee?.let { preview ->
            InlineMessage(
                stringResource(Res.string.late_reschedule_fee, "${preview.fee.policyPercent}%", money(preview.fee.amount)),
                tone = MessageTone.Warning,
            )
        }
        Text(stringResource(Res.string.original_stays_confirmed), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
        if (offline) InlineMessage(stringResource(Res.string.offline_action), tone = MessageTone.Offline)
        state.failure?.let { InlineMessage(failureMessage(it), tone = MessageTone.Error) }
        PrimaryButton(
            stringResource(Res.string.send_reschedule),
            onClick = actions.onSend,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.slot != null,
            loading = submitting,
        )
    }
}

data class CancellationSheetActions(
    val onConfirm: () -> Unit,
    val onRefreshQuote: () -> Unit,
    val onShowPolicy: (versionId: String) -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * "Odwołaj sesję" with a fresh server quote. The amount, its settlement and the quote's expiry are shown before
 * confirming; the session is never shown as cancelled before the server confirms.
 */
@Composable
fun CancellationSheet(state: CancellationSheetState, submitting: Boolean, actions: CancellationSheetActions) {
    val session = state.session
    AppBottomSheet(onDismiss = actions.onDismiss, title = stringResource(Res.string.cancel_title)) {
        Text(
            dayTitle(session.session.start.dateIn(session.zone)) + " · " + hours(session.session.start, session.session.end, session.zone),
            style = AppTheme.type.itemTitle,
            color = AppTheme.colors.text,
        )
        Text(session.trainer.name + " · " + session.session.location, style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
        val quote = state.quote
        when {
            state.loadingQuote -> {
                SheetProgress()
                Text(stringResource(Res.string.quote_loading), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
            }
            quote == null -> InlineMessage(failureMessage(state.failure ?: Failure.Load), tone = MessageTone.Error, action = {
                AppTextButton(stringResource(Res.string.retry), onClick = actions.onRefreshQuote)
            })
            else -> {
                val fee = quote.fee
                when {
                    fee.usesFreeCancellation -> InlineMessage(stringResource(Res.string.quote_free_late, "${fee.policyPercent}%"), tone = MessageTone.Info)
                    fee.late && !fee.free -> InlineMessage(stringResource(Res.string.quote_late, "${fee.policyPercent}%", money(fee.amount)), tone = MessageTone.Warning)
                    else -> InlineMessage(stringResource(Res.string.quote_free), tone = MessageTone.Success)
                }
                val prepaid = session.session.payment?.prepaid == true
                val price = session.session.price
                if (prepaid && price != null) {
                    val back = com.trainingapp.contract.money.Money((price.minor - (if (fee.free) 0 else fee.amount.minor)).coerceAtLeast(0), price.currency)
                    Text(
                        when {
                            fee.free || fee.amount.minor == 0L -> stringResource(Res.string.settle_prepaid_full, money(price))
                            back.minor > 0 -> stringResource(Res.string.settle_prepaid_partial, money(fee.amount), money(back))
                            else -> stringResource(Res.string.settle_prepaid_none, money(fee.amount))
                        },
                        style = AppTheme.type.body,
                        color = AppTheme.colors.text,
                    )
                } else if (!fee.free) {
                    Text(
                        when (quote.chargeKind) {
                            ChargeKind.Online -> stringResource(Res.string.settle_online, money(fee.amount))
                            ChargeKind.Cash -> stringResource(Res.string.settle_cash, money(fee.amount))
                            ChargeKind.PackageCredit -> stringResource(Res.string.settle_package, "${fee.policyPercent}%")
                        },
                        style = AppTheme.type.body,
                        color = AppTheme.colors.text,
                    )
                }
                Text(
                    stringResource(Res.string.free_late_left, quote.freeLateCancellationsLeft),
                    style = AppTheme.type.compactBody,
                    color = AppTheme.colors.textSecondary,
                )
                if (state.quoteUsable) {
                    val minutes = state.secondsLeft / 60
                    val seconds = state.secondsLeft % 60
                    Text(
                        stringResource(Res.string.quote_valid_for, "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"),
                        style = AppTheme.type.compactBody,
                        color = AppTheme.colors.textSecondary,
                    )
                } else {
                    InlineMessage(
                        stringResource(if (state.stale) Res.string.quote_stale else Res.string.quote_expired),
                        tone = MessageTone.Warning,
                    )
                    TonalButton(stringResource(Res.string.refresh_quote), onClick = actions.onRefreshQuote, modifier = Modifier.fillMaxWidth(), enabled = !submitting)
                }
                AppTextButton(stringResource(Res.string.policy_link, session.trainer.name), onClick = { actions.onShowPolicy(quote.policyVersionId) })
                state.failure?.let { failure ->
                    if (failure != Failure.QuoteExpired) InlineMessage(failureMessage(failure), tone = MessageTone.Error)
                }
                DestructiveButton(
                    if (fee.free) stringResource(Res.string.confirm_cancel_free) else stringResource(Res.string.confirm_cancel_fee, money(fee.amount)),
                    onClick = actions.onConfirm,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.quoteUsable,
                    loading = submitting,
                )
            }
        }
        AppTextButton(stringResource(Res.string.back_to_session), onClick = actions.onDismiss, modifier = Modifier.fillMaxWidth(), enabled = !submitting)
    }
}

/** A policy version, read-only: the version the client accepted at booking, or the current one when booking. */
@Composable
fun PolicySheet(policy: CancellationPolicy, onDismiss: () -> Unit) {
    AppBottomSheet(onDismiss = onDismiss, title = stringResource(Res.string.policy_title)) {
        Text(
            stringResource(
                Res.string.policy_version_line,
                policy.version,
                DateFormats.date(policy.createdAt.dateIn("Europe/Warsaw"), language(), "d MMMM yyyy"),
            ),
            style = AppTheme.type.compactBody,
            color = AppTheme.colors.textSecondary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) { CancellationPolicySummary(policy.rules) }
        Text(stringResource(Res.string.policy_server_note), style = AppTheme.type.compactBody, color = AppTheme.colors.textSecondary)
    }
}
