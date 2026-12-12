package com.anoncracy.android

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun inviteCode(value: String): String? {
    val link = Uri.parse(value.trim())
    if (
        !link.scheme.equals("https", true) ||
            link.encodedPath != "/signup" ||
            link.encodedAuthority?.lowercase() !in
                setOf(
                    "anoncracy.com",
                    "www.anoncracy.com",
                    "anoncracy.com:443",
                    "www.anoncracy.com:443",
                )
    )
        return null
    return link.getQueryParameters("ref").singleOrNull()?.takeIf {
        it.matches(Regex("[a-f0-9]{32}"))
    }
}

@Composable
internal fun Registration(api: PublicReader, onMember: (Member) -> Unit, back: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var details by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var birth by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var showInvite by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var available by remember(name) { mutableStateOf<Boolean?>(null) }
    val username = name.trim()
    val validName = username.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{1,18}[A-Za-z0-9]"))
    LaunchedEffect(username) {
        if (validName) {
            delay(300)
            try {
                available =
                    api.call("auth/username-available", mapOf("name" to username))
                        .getBoolean("available")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                available = null
            }
        }
    }
    val birthValid =
        birth.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) &&
            runCatching {
                    !LocalDate.parse(birth).isAfter(LocalDate.now(ZoneOffset.UTC).minusYears(13))
                }
                .getOrDefault(false)
    val ref = remember(invite) { inviteCode(invite) }
    val valid =
        validName &&
            available != false &&
            email.isNotBlank() &&
            password.codePointCount(0, password.length) in 12..128 &&
            birthValid &&
            accepted &&
            (invite.isBlank() || ref != null)
    val links = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    Dialog(
        onDismissRequest = { if (!busy) back() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.safeDrawingPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Create your account", style = MaterialTheme.typography.headlineSmall)
                if (!details) {
                    OutlinedTextField(
                        name,
                        { name = it },
                        singleLine = true,
                        label = { Text("Username") },
                    )
                    Text(
                        when {
                            available == false -> "That username is unavailable."
                            available == true -> "Username available"
                            else ->
                                "Use 3 to 20 letters, numbers, underscores or hyphens. Start and end with a letter or number."
                        }
                    )
                    Button(
                        enabled = validName && available != false,
                        onClick = { details = true },
                    ) {
                        Text("Next")
                    }
                } else {
                    Text("Your username is " + username)
                    OutlinedTextField(
                        email,
                        { email = it },
                        enabled = !busy,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        label = { Text("Email address") },
                    )
                    OutlinedTextField(
                        password,
                        { password = it },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("Password") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation =
                            if (reveal) VisualTransformation.None
                            else PasswordVisualTransformation(),
                    )
                    TextButton(onClick = { reveal = !reveal }) {
                        Text(if (reveal) "Hide password" else "Show password")
                    }
                    Text("Use 12 to 128 characters.")
                    OutlinedTextField(
                        birth,
                        { birth = it },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("Birth date (YYYY-MM-DD)") },
                    )
                    if (birth.length >= 10 && !birthValid)
                        Text("Enter a valid birth date. You must be at least 13.")
                    if (showInvite) {
                        OutlinedTextField(
                            invite,
                            { invite = it },
                            enabled = !busy,
                            singleLine = true,
                            label = { Text("Member invite link") },
                        )
                        if (invite.isNotBlank() && ref == null)
                            Text("Enter an Anoncracy signup link.")
                    } else
                        TextButton(onClick = { showInvite = true }) {
                            Text("Have a member invite link?")
                        }
                    Row {
                        TextButton(onClick = { links.openUri("https://anoncracy.com/terms") }) {
                            Text("Terms of Use")
                        }
                        TextButton(onClick = { links.openUri("https://anoncracy.com/privacy") }) {
                            Text("Privacy Policy")
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(accepted, { accepted = it }, enabled = !busy)
                        Text("I’m 13 or older and agree to the Terms of Use and Privacy Policy")
                    }
                    if (error.isNotBlank()) Text(error)
                    Button(
                        enabled = valid && !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    val data =
                                        JSONObject()
                                            .put("user_name", username)
                                            .put("email", email.trim())
                                            .put("password", password)
                                            .put("birth_date", birth)
                                            .put("accept_terms", accepted)
                                    ref?.let { data.put("referral_code", it) }
                                    onMember(api.register(data))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error =
                                        if (e is HttpFailure && e.status == 409)
                                            "Account details are already in use."
                                        else
                                            "Couldn’t create the account. Check your details and try again."
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        Text("Create account")
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            details = false
                            error = ""
                        },
                    ) {
                        Text("Change username")
                    }
                }
                TextButton(enabled = !busy, onClick = back) { Text("Back to sign in") }
            }
        }
    }
}
