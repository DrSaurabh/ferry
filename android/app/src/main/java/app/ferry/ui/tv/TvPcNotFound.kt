package app.ferry.ui.tv

import app.ferry.ui.common.onClickLogged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.HostPort
import app.ferry.net.BroadcastAddress
import app.ferry.net.ConnectionState
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.common.statusText
import app.ferry.ui.common.LogError
import app.ferry.ui.common.tvFocusRing
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.theme.FerryTokens

/**
 * Ph17b (T9, H73): now a card on the TV home without a PC ("Ready for your phone" above it, `TvRoot`).
 * "Can't find your PC" on the TV (design §5.1 [A18], plan §4.9): Try again, the PCs that answered, Enter
 * address with the number keyboard prefilled with the TV's first three octets. Also shows "not on Wi-Fi" and
 * "older Ferry" in the same place.
 *
 * Audit O3: **Enter address** moves the focus into the field, with the cursor **after** the prefilled
 * "192.168.1." (a `TextFieldValue` with its selection at the end) and the keyboard asked for, so the digits typed
 * with the remote land at the end. Audit O2: the last line tells this TV's own address, for the phone's
 * "Enter the TV's address" when the phone can't find the TV by itself.
 */
@Composable
fun TvPcNotFound(vm: TvViewModel, conn: ConnectionState, takeFocus: Boolean = true) {
    val first = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var bad by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun save() {
        val hp = HostPort.parse(field.text)
        if (hp == null) {
            bad = true
            return
        }
        AppGraph.prefs.manual = hp
        AppGraph.log("tv", "manual address: $hp")
        keyboard?.hide() // Ph16: also when the phone submitted the address (text action)
        editing = false
        AppGraph.connection.refresh()
    }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        onDispose {
            // B253: the PC was found (by itself, every 10 s) while the address keyboard was up: this card goes away
            // with its field, so take the keyboard down too, or it would stay over Home and take the remote's keys.
            if (editing) {
                keyboard?.hide()
                runCatching {
                    view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(view.windowToken, 0)
                }
                AppGraph.log("tv", "address keyboard hidden: the card closed while typing")
            }
            vm.pcNotFoundFocus = null
            vm.addressDraft = null
            vm.addressFieldFocused = false
        }
    }
    LaunchedEffect(editing) {
        if (editing) {
            requestFocusSoon(fieldFocus) { vm.addressFieldFocused }
            keyboard?.show()
        }
    }
    LaunchedEffect(Unit) { if (takeFocus) requestFocusSoon(first) { vm.pcNotFoundFocus == "try" } }
    TvStates.Publish("pc_not_found", PC_NOT_FOUND_STATE) // state v2 (design §1.3)
    TvMenu.Items("tv_pc_not_found", TvMenuKind.PC_NOT_FOUND, first = { TvMenuItem.SEND.takeIf { TvSend.focused != null } }) // M22: Feedback
    // The phone can type the address (design §1.4, `text` action) while the field is shown.
    if (editing) {
        val label = stringResource(R.string.tv_text_pc_address)
        TvTextTargets.Register(
            label,
            value = { field.text },
            set = { v ->
                field = TextFieldValue(v, TextRange(v.length))
                vm.addressDraft = v
                bad = false
            },
            submit = { save() },
        )
    }
    val pill = RoundedCornerShape(50)
    fun ring(name: String) = Modifier.tvFocusRing(pill) { has ->
        if (has) vm.pcNotFoundFocus = name else if (vm.pcNotFoundFocus == name) vm.pcNotFoundFocus = null
    }
    // Ph17b (T9, H73): one card under "Ready for your phone" (TvRoot), not a full screen. 2.2 (CO19, Ph28a): a small
    // tile — content-wide, tighter, the title at the status line's size — no longer the prominent card.
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = FerryTokens.shapeM,
        modifier = Modifier.testTag("tv-pc-card"),
    ) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(16.dp).testTag("tv-pc-not-found")) {
        Text(stringResource(R.string.tv_pc_not_found), style = MaterialTheme.typography.titleMedium)
        Text(statusText(conn), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LogError(statusText(conn))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FerryButton(onClick = onClickLogged("tv_pc_not_found.try_again") { AppGraph.connection.refresh() }, modifier = ring("try").focusRequester(first)) {
                Text(stringResource(R.string.try_again))
            }
            FerryTonalButton(onClick = onClickLogged("tv_pc_not_found.enter_address") {
                val prefill = BroadcastAddress.firstThreeOctets(AppGraph.network.ownIpv4)
                field = TextFieldValue(prefill, TextRange(prefill.length)) // cursor after the last dot (O3)
                vm.addressDraft = prefill
                bad = false
                editing = true
            }, modifier = ring("enter")) { Text(stringResource(R.string.enter_address)) }
        }
        val candidates = (conn as? ConnectionState.NotFound)?.candidates.orEmpty()
        if (candidates.isNotEmpty()) {
            Text(stringResource(R.string.tv_found_pcs), style = MaterialTheme.typography.titleMedium)
            for (p in candidates) {
                FerryTonalButton(onClick = onClickLogged("tv_pc_not_found.choose_pc") {
                    AppGraph.prefs.manual = HostPort(p.host, p.port)
                    AppGraph.connection.refresh()
                }, modifier = ring("pc-${p.host}")) { Text("${p.name}  ${p.host}:${p.port}") }
            }
        }
        if (editing) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    value = field,
                    onValueChange = {
                        field = it
                        vm.addressDraft = it.text
                        bad = false
                    },
                    isError = bad,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.width(420.dp).focusRequester(fieldFocus)
                        .onFocusChanged { vm.addressFieldFocused = it.isFocused }.testTag("tv-address-field"),
                )
                FerryButton(onClick = onClickLogged("tv_pc_not_found.save") { save() }, modifier = ring("save")) { Text(stringResource(R.string.settings_save)) }
            }
            if (bad) Text(stringResource(R.string.settings_address_bad), color = MaterialTheme.colorScheme.error)
        }
    }
    }
    // Casting needs no PC (P9): the header says "Ready for your phone" with this TV's address (O2, TvRoot).
    Text(stringResource(R.string.tv_ready), style = MaterialTheme.typography.titleMedium)
}

private val PC_NOT_FOUND_STATE = app.ferry.core.model.TvStateV2(screen = app.ferry.core.model.TvStateV2.SCREEN_PC_NOT_FOUND)

/** "This TV: Fire TV Stick · address 192.168.1.30" (audit O2): what the phone's "Enter the TV's address" needs. */
@Composable
fun TvIdentityLine() {
    val net by AppGraph.network.chosen.collectAsState()
    val ip = net?.ipv4?.hostAddress
    TvName.changes.collectAsState().value // 2.3 Ph53: a new name counts at once
    Text(
        if (ip != null) stringResource(R.string.tv_this_tv, AppGraph.deviceName, ip) else AppGraph.deviceName,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag("tv-identity"),
    )
}

