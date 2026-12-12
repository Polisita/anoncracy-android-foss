package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun EditProfile(api: PublicReader, member: Member, saved: () -> Unit) {
    DataPage(api, "auth/me") { account ->
        if (account.optInt("user_id") != member.id) {
            Text("Sign in again to edit your profile.")
            return@DataPage
        }
        var name by rememberSaveable(member.id) { mutableStateOf(account.string("display_name")) }
        var bio by rememberSaveable(member.id) { mutableStateOf(account.string("bio")) }
        var nominations by rememberSaveable(member.id) {
            mutableStateOf(account.optBoolean("accepts_nominations", true))
        }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Edit profile", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy,
                singleLine = true, label = { Text("Display name") },
                isError = name.codePointCount(0, name.length) > 80)
            OutlinedTextField(bio, { bio = it }, Modifier.fillMaxWidth(), enabled = !busy,
                minLines = 3, label = { Text("Bio") }, isError = bio.codePointCount(0, bio.length) > 2000)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(nominations, { nominations = it }, enabled = !busy)
                Text("Accept nominations")
            }
            if (failed) Text("Couldn’t save your profile. Try again.")
            Button(enabled = !busy && name.codePointCount(0, name.length) <= 80 &&
                bio.codePointCount(0, bio.length) <= 2000, onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val updated = api.call("auth/me", method = "PATCH", body = JSONObject()
                                .put("display_name", name.trim()).put("bio", bio)
                                .put("accepts_nominations", nominations))
                            check(updated.optInt("user_id") == member.id)
                            saved()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text("Save profile") }
        }
    }
}
