package com.earhaven.rebuild

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private const val ADDRESS_PREVIEW_FLAG = "com.earhaven.rebuild.PREVIEW_WEBDAV_ADDRESS"

private fun Context.addressPreviewEnabled(): Boolean =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()?.intent?.getBooleanExtra(ADDRESS_PREVIEW_FLAG, false) == true

@Composable
internal fun WebDavAddressPreview() {
    val context = LocalContext.current
    if (!remember(context) { context.addressPreviewEnabled() }) return

    var expanded by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    // Store only a localized status ID, not a URI or platform error in the composition result.
    var result by remember { mutableStateOf<Int?>(null) }
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = {
                if (expanded) {
                    address = ""
                    result = null
                    focus.clearFocus()
                }
                expanded = !expanded
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (expanded) R.string.webdav_check_close else R.string.webdav_check_open))
        }
        if (expanded) {
            Text(stringResource(R.string.webdav_check_notice))
            OutlinedTextField(
                value = address,
                onValueChange = {
                    // Do not truncate and silently validate the wrong endpoint.
                    if (it.length <= DAV_URI_LIMIT) {
                        address = it
                        result = null
                    } else {
                        address = ""
                        result = R.string.webdav_check_too_long
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.webdav_check_field)) },
                // A fixed, reserved example, not a default server.
                placeholder = { Text("https://music.example.invalid/share/") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
            TextButton(
                onClick = {
                    focus.clearFocus()
                    result = when (checkWebDavAddress(address)) {
                        is WebDavAddressCheck.Valid -> R.string.webdav_check_valid
                        WebDavAddressCheck.Invalid.Missing -> R.string.webdav_check_missing
                        WebDavAddressCheck.Invalid.TooLong -> R.string.webdav_check_too_long
                        WebDavAddressCheck.Invalid.RequiresHttps -> R.string.webdav_check_https
                        WebDavAddressCheck.Invalid.AddressExtras -> R.string.webdav_check_extras
                        WebDavAddressCheck.Invalid.HostOrFolder -> R.string.webdav_check_invalid
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.webdav_check_run))
            }
            result?.let {
                Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}
