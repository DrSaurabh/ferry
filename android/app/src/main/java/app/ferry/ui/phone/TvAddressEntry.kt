package app.ferry.ui.phone

import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.R
import app.ferry.net.ConnectionManager
import app.ferry.net.RetrySchedule
import kotlinx.coroutines.delay
import app.ferry.cast.CastPhase
import app.ferry.media.PickerMode
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen

/**
 * "Enter the TV's address" (audit O2): shown when no TV was found. The TV's home screen shows its address
 * ("This TV: … · address 192.168.1.30"); number keyboard, prefilled with the phone's own first three numbers.
 */
@Composable
fun TvAddressEntry(vm: CastViewModel) {
    if (!vm.addressEditing) {
        TextButton(onClick = onClickLogged("controller.enter_address") { vm.beginAddress() }, modifier = Modifier.testTag("cast-enter-address")) {
            Text(stringResource(R.string.cast_enter_address))
        }
        return
    }
    Text(stringResource(R.string.cast_address_hint), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = vm.address,
        onValueChange = {
            vm.address = it
            vm.addressProblem = null
        },
        isError = vm.addressProblem != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { vm.tryAddress() }),
        modifier = Modifier.fillMaxWidth().testTag("cast-address-field"),
    )
    vm.addressProblem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("cast-address-problem")) }
    Button(onClick = onClickLogged("controller.use_address") { vm.tryAddress() }, modifier = Modifier.testTag("cast-use-address")) { Text(stringResource(R.string.cast_use_address)) }
}

