package com.anoncracy.android

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private val tokenPattern = Regex("[A-Za-z0-9_-]{20,256}")

internal fun accountToken(input: String, path: String): String? {
    val clean = input.trim()
    if (tokenPattern.matches(clean)) return clean
    val link = Uri.parse(clean)
    if (
        !link.scheme.equals("https", true) ||
            link.encodedAuthority?.lowercase() !in
                setOf(
                    "anoncracy.com",
                    "www.anoncracy.com",
                    "anoncracy.com:443",
                    "www.anoncracy.com:443",
                ) ||
            link.encodedPath != path
    )
        return null
    return link.getQueryParameters("token").singleOrNull()?.takeIf(tokenPattern::matches)
}

@Composable
internal fun AccountRecovery(api: PublicReader, back: () -> Unit) {
    var enteringCode by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val token = remember(source) { accountToken(source, "/reset-password") }
    val valid =
        if (enteringCode)
            token != null &&
                password.codePointCount(0, password.length) in 12..128 &&
                password == confirmation
        else email.isNotBlank()
    AlertDialog(
        onDismissRequest = { if (!busy) back() },
        title = { Text("Reset password") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (changed) Text("Password changed")
                else if (enteringCode) {
                    RecoveryField("Reset link or code", source, !busy) { source = it }
                    RecoveryField("New password", password, !busy) { password = it }
                    RecoveryField("Confirm new password", confirmation, !busy) { confirmation = it }
                    Text("Use 12 to 128 characters.")
                    if (confirmation.isNotEmpty() && password != confirmation)
                        Text("Passwords don’t match.")
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            enteringCode = false
                            notice = ""
                            source = ""
                            password = ""
                            confirmation = ""
                        },
                    ) {
                        Text("Request a new link")
                    }
                } else {
                    OutlinedTextField(
                        email,
                        { email = it },
                        enabled = !busy,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        label = { Text("Email") },
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            enteringCode = true
                            notice = ""
                        },
                    ) {
                        Text("I already have a reset link")
                    }
                }
                if (notice.isNotEmpty()) Text(notice)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (changed || valid),
                onClick = {
                    if (changed) back()
                    else if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                if (enteringCode) {
                                    api.call(
                                        "auth/reset-password",
                                        body =
                                            JSONObject()
                                                .put("token", token)
                                                .put("password", password),
                                    )
                                    api.jar.clear()
                                    source = ""
                                    password = ""
                                    confirmation = ""
                                    notice = ""
                                    changed = true
                                } else {
                                    api.call(
                                        "auth/forgot-password",
                                        body = JSONObject().put("email", email.trim()),
                                    )
                                    notice =
                                        "If an account uses that address, Anoncracy will send a reset link."
                                    enteringCode = true
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                notice =
                                    if (e is HttpFailure && e.status == 429)
                                        "Too many attempts. Try again later."
                                    else
                                        "Couldn’t complete the request. Check your details and try again."
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
            ) {
                Text(
                    if (changed) "Back to sign in"
                    else if (enteringCode) "Change password" else "Send reset link"
                )
            }
        },
        dismissButton = {
            if (!changed) TextButton(enabled = !busy, onClick = back) { Text("Cancel") }
        },
    )
}

@Composable
private fun RecoveryField(label: String, value: String, enabled: Boolean, edit: (String) -> Unit) {
    OutlinedTextField(
        value,
        edit,
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
}
