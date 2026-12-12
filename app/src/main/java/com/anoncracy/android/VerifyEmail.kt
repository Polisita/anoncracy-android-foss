package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun VerifyEmail(api: PublicReader, member: Member) {
    var verified by remember(member.id) { mutableStateOf(member.emailVerified) }
    var source by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val token = remember(source) { accountToken(source, "/verify-email") }
    val scope = rememberCoroutineScope()
    suspend fun refresh() {
        val current = api.restore()
        check(current.id == member.id && current.verifiedSession)
        verified = current.emailVerified
    }
    fun submit(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                notice = ""
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice =
                    if (e is HttpFailure && e.status == 429) "Too many requests. Try again later."
                    else
                        "Couldn’t complete the request. Check your verification link and try again."
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(member.id) { submit { refresh() } }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Verify email", style = MaterialTheme.typography.headlineSmall)
        if (verified) Text("Email verified")
        else {
            Text("Open the link in your verification email or paste it here.")
            OutlinedTextField(
                source,
                { source = it },
                enabled = !busy,
                singleLine = true,
                label = { Text("Verification link or code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
            Button(
                enabled = !busy && token != null,
                onClick = {
                    submit {
                        api.call("auth/verify-email", body = JSONObject().put("token", token))
                        source = ""
                        refresh()
                        if (!verified) notice = "Check the verification status for this account."
                    }
                },
            ) {
                Text("Verify address")
            }
            TextButton(
                enabled = !busy,
                onClick = {
                    submit {
                        api.call("auth/resend-verification", body = JSONObject())
                        notice = "Check your email for the verification link."
                    }
                },
            ) {
                Text("Send another verification email")
            }
            TextButton(
                enabled = !busy,
                onClick = {
                    submit {
                        refresh()
                        if (!verified) notice = "Your email hasn’t been verified yet."
                    }
                },
            ) {
                Text("Check verification status")
            }
        }
        if (notice.isNotBlank()) Text(notice)
    }
}
