package com.lastwave.app.ui.sources

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lastwave.app.R
import com.lastwave.app.data.accounts.MusicAccountClient
import com.lastwave.app.data.accounts.MusicAccountException
import com.lastwave.app.data.accounts.MusicAccountPlaylists
import com.lastwave.app.data.accounts.MusicAccountProblem
import com.lastwave.app.data.accounts.MusicAccountProfile
import com.lastwave.app.data.accounts.MusicAccountProvider
import com.lastwave.app.data.accounts.MusicAccountSession
import com.lastwave.app.data.accounts.MusicAccountStore
import com.lastwave.app.data.accounts.MusicQrStatus
import com.lastwave.app.data.accounts.QrChannel
import com.lastwave.app.data.accounts.musicAccountEndpoint
import com.lastwave.app.ui.common.LiquidGlassBottomSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private sealed interface AccountPanel {
    data object Loading : AccountPanel
    data object Disconnected : AccountPanel
    class Scan(val image: Bitmap, val channel: QrChannel, val confirmedOnPhone: Boolean = false) : AccountPanel
    class Connected(val account: MusicAccountProfile, val playlists: MusicAccountPlaylists?) : AccountPanel
    class Error(@StringRes val message: Int) : AccountPanel
}

private enum class AccountAction { LOAD, CONNECT, DISCONNECT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicAccountSheet(provider: MusicAccountProvider, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { MusicAccountStore(context) }
    val client = remember { MusicAccountClient() }
    var endpointText by remember(provider) { mutableStateOf("") }
    var session by remember(provider) { mutableStateOf<MusicAccountSession?>(null) }
    var panel by remember(provider) { mutableStateOf<AccountPanel>(AccountPanel.Loading) }
    var action by remember(provider) { mutableStateOf(AccountAction.LOAD) }
    var revision by remember(provider) { mutableIntStateOf(0) }
    LaunchedEffect(provider, revision) {
        suspend fun loadConnected(confirmed: MusicAccountSession) {
            val account = client.profile(provider, confirmed)
            val playlists = try {
                client.playlists(provider, confirmed, account)
            } catch (error: CancellationException) {
                throw error
            } catch (error: MusicAccountException) {
                if (error.problem == MusicAccountProblem.EXPIRED) throw error
                null
            } catch (_: Exception) {
                null
            }
            panel = AccountPanel.Connected(account, playlists)
        }
        val currentAction = action
        panel = AccountPanel.Loading
        try {
            when (currentAction) {
                AccountAction.LOAD -> {
                    val saved = store.load(provider)
                    session = saved
                    if (saved == null) {
                        panel = AccountPanel.Disconnected
                    } else {
                        endpointText = saved.endpoint.toString()
                        loadConnected(saved)
                    }
                }
                AccountAction.CONNECT -> {
                    val endpoint = requireNotNull(musicAccountEndpoint(endpointText))
                    var pendingKey: String? = null
                    try {
                        val qr = client.beginQr(provider, endpoint) { pendingKey = it }
                        val image = decodeAccountQr(qr.image)
                        panel = AccountPanel.Scan(image, qr.channel)
                        val signedIn = withTimeoutOrNull(180_000) {
                            var status: MusicQrStatus = MusicQrStatus.Waiting
                            while (status !is MusicQrStatus.Confirmed) {
                                delay(1800)
                                status = client.pollQr(provider, endpoint, qr.key)
                                if (status == MusicQrStatus.Scanned) panel = AccountPanel.Scan(image, qr.channel, true)
                            }
                            status.session
                        } ?: throw MusicAccountException(MusicAccountProblem.EXPIRED)
                        // Preserve a confirmed session if the profile service is temporarily unavailable.
                        withContext(NonCancellable) {
                            try {
                                store.save(provider, signedIn)
                            } catch (error: Exception) {
                                withTimeoutOrNull(2_500) { runCatching { client.logout(provider, signedIn) } }
                                throw error
                            }
                            session = signedIn
                            pendingKey = null
                        }
                        panel = AccountPanel.Loading
                        loadConnected(signedIn)
                    } finally {
                        pendingKey?.let { key ->
                            withContext(NonCancellable) {
                                withTimeoutOrNull(2500) { runCatching { client.cancelQr(provider, endpoint, key) } }
                            }
                        }
                    }
                }
                AccountAction.DISCONNECT -> {
                    val previous = session
                    val remotelySignedOut = withContext(NonCancellable) {
                        store.clear(provider)
                        session = null
                        // Closing the sheet must not cancel an in-flight sign-out.
                        if (previous == null) true else withTimeoutOrNull(8_000) {
                            try {
                                client.logout(provider, previous)
                                true
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                false
                            }
                        } == true
                    }
                    panel = if (remotelySignedOut) AccountPanel.Disconnected
                    else AccountPanel.Error(R.string.platform_account_logout_remote_error)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val problem = (error as? MusicAccountException)?.problem
            if (problem == MusicAccountProblem.EXPIRED && session != null) {
                try {
                    store.clear(provider)
                    session = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    panel = AccountPanel.Error(R.string.platform_account_failure)
                    return@LaunchedEffect
                }
            }
            panel = AccountPanel.Error(when (problem) {
                MusicAccountProblem.EXPIRED -> if (currentAction == AccountAction.CONNECT) {
                    R.string.platform_account_qr_expired
                } else R.string.platform_account_session_expired
                MusicAccountProblem.INVALID_SERVICE -> R.string.platform_account_invalid_service
                MusicAccountProblem.REJECTED -> R.string.platform_account_rejected
                MusicAccountProblem.INVALID_RESPONSE -> R.string.platform_account_invalid_response
                null -> R.string.platform_account_failure
            })
        }
    }

    fun run(next: AccountAction) {
        panel = AccountPanel.Loading
        action = next
        revision++
    }

    val providerName = stringResource(if (provider == MusicAccountProvider.QQ) {
        R.string.platform_account_qq
    } else R.string.platform_account_netease)
    LiquidGlassBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(providerName, style = MaterialTheme.typography.titleLarge)
            when (val state = panel) {
                AccountPanel.Loading -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.CenterHorizontally))
                is AccountPanel.Scan -> {
                    Text(stringResource(when (state.channel) {
                        QrChannel.NETEASE -> R.string.platform_account_scan_netease
                        QrChannel.QQ_MUSIC -> R.string.platform_account_scan_qq_music
                        QrChannel.QQ -> R.string.platform_account_scan_qq
                        QrChannel.WECHAT -> R.string.platform_account_scan_wechat
                    }))
                    Image(state.image.asImageBitmap(), stringResource(R.string.platform_account_qr),
                        modifier = Modifier.size(200.dp).align(Alignment.CenterHorizontally)
                            .background(Color.White, RoundedCornerShape(8.dp)).padding(8.dp),
                        filterQuality = FilterQuality.None,
                    )
                    Text(stringResource(if (state.confirmedOnPhone) R.string.platform_account_scan_confirm else R.string.platform_account_scan_wait),
                        modifier = Modifier.align(Alignment.CenterHorizontally))
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
                is AccountPanel.Connected -> {
                    Text(stringResource(R.string.platform_account_connected, state.account.name.ifBlank { providerName }))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { run(AccountAction.LOAD) }) { Text(stringResource(R.string.platform_account_refresh)) }
                        TextButton(onClick = { run(AccountAction.DISCONNECT) }) { Text(stringResource(R.string.platform_account_disconnect)) }
                    }
                    AccountPlaylistList(provider, state.playlists)
                }
                AccountPanel.Disconnected, is AccountPanel.Error -> {
                    if (state is AccountPanel.Error) {
                        Text(stringResource(state.message), color = MaterialTheme.colorScheme.error)
                    }
                    if (session != null) {
                        TextButton(onClick = { run(AccountAction.LOAD) }) { Text(stringResource(R.string.platform_account_refresh)) }
                        TextButton(onClick = { run(AccountAction.DISCONNECT) }) { Text(stringResource(R.string.platform_account_disconnect)) }
                    } else {
                        Text(stringResource(R.string.platform_account_service_description, providerName),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            value = endpointText,
                            onValueChange = { endpointText = it.take(512) },
                            label = { Text(stringResource(R.string.platform_account_service_url)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(onClick = { run(AccountAction.CONNECT) }, enabled = musicAccountEndpoint(endpointText) != null) {
                            Text(stringResource(R.string.platform_account_start_scan))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountPlaylistList(provider: MusicAccountProvider, playlists: MusicAccountPlaylists?) {
    if (playlists == null) {
        Text(stringResource(R.string.platform_account_playlists_error))
        return
    }
    if (playlists.items.isEmpty()) {
        Text(stringResource(R.string.platform_account_playlists_empty))
        return
    }
    val uriHandler = LocalUriHandler.current
    var limit by remember { mutableIntStateOf(25) }
    Text(stringResource(R.string.platform_account_playlists), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.platform_account_open_playlist), style = MaterialTheme.typography.bodySmall)
    playlists.items.take(limit).forEach { playlist ->
        HorizontalDivider()
        Text(playlist.name, Modifier.fillMaxWidth().clickable(role = Role.Button) {
            val url = when (provider) {
                MusicAccountProvider.QQ -> "https://y.qq.com/n/ryqq/playlist/${playlist.id}"
                MusicAccountProvider.NETEASE -> "https://music.163.com/#/playlist?id=${playlist.id}"
            }
            runCatching { uriHandler.openUri(url) }
        }.padding(vertical = 14.dp), style = MaterialTheme.typography.bodyLarge)
    }
    if (playlists.items.size > limit) TextButton(onClick = { limit += 25 }) {
        Text(stringResource(R.string.platform_account_show_more))
    }
    if (!playlists.complete) Text(stringResource(R.string.platform_account_playlists_incomplete))
}

private fun decodeAccountQr(image: String): Bitmap {
    val bytes = try {
        Base64.decode(image.substringAfter(','), Base64.DEFAULT)
    } catch (_: IllegalArgumentException) {
        throw MusicAccountException(MusicAccountProblem.INVALID_RESPONSE)
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 64..1024 || bounds.outHeight !in 64..1024) throw MusicAccountException(MusicAccountProblem.INVALID_RESPONSE)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw MusicAccountException(MusicAccountProblem.INVALID_RESPONSE)
}
