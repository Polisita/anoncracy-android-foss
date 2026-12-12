package com.anoncracy.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.ids(key: String): List<Int> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).map { array.getInt(it) }.filter { it > 0 }.distinct()
}

@Composable
internal fun Elections(api: PublicReader) {
    var segment by rememberSaveable { mutableStateOf("Open") }
    var id by rememberSaveable { mutableIntStateOf(0) }
    Text(
        "Elections",
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.headlineSmall,
    )
    if (id == 0) {
        TabStrip(listOf("Open", "Upcoming", "Past"), segment) { segment = it }
        Pages(
            api,
            "elections",
            mapOf("segment" to segment.lowercase(), "limit" to "30"),
            "No elections",
            filter = { !it.optBoolean("community_is_sensitive") },
        ) {
            Column(Modifier.fillMaxWidth().clickable { id = it.getInt("id") }.padding(16.dp)) {
                Text("a/" + it.string("community_name"))
                Text(it.string("phase").ifBlank { it.string("status") })
            }
        }
    } else {
        BackHandler { id = 0 }
        TextButton(onClick = { id = 0 }) { Text("All elections") }
        DataPage(api, "elections/$id") { initial ->
            if (initial.optBoolean("community_is_sensitive")) Text("Election unavailable")
            else Ballot(api, id, initial)
        }
    }
}

@Composable
private fun Ballot(api: PublicReader, id: Int, initial: JSONObject) {
    var election by remember(initial) { mutableStateOf(initial) }
    val saved = election.ids("my_ballot")
    var ranks by rememberSaveable { mutableStateOf(ArrayList(saved)) }
    var choice by rememberSaveable { mutableIntStateOf(-1) }
    var issue by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val candidates = election.items("candidates")
    val tie = election.ids("tie_order")
    val eligible =
        candidates
            .filter {
                it.string("status") != "withdrawn" && (tie.isEmpty() || it.getInt("user_id") in tie)
            }
            .map { it.getInt("user_id") }
    val viewer = election.optJSONObject("me")
    val options = viewer?.items("declare_options").orEmpty()
    val allowed =
        election.string("status") == "voting" &&
            election.optJSONObject("eligibility")?.optBoolean("can_vote") == true
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text("a/" + election.string("community_name"), style = MaterialTheme.typography.titleLarge)
        Text(election.string("status"))
        candidates.forEach { c ->
            val user = c.getInt("user_id")
            Text("u/" + c.string("user_name"), style = MaterialTheme.typography.titleMedium)
            c.string("statement").takeIf { it.isNotBlank() }?.let { Text(it) }
            if (allowed && user in eligible && user !in ranks)
                TextButton(enabled = !busy, onClick = { ranks = ArrayList(ranks + user) }) {
                    Text("Rank " + c.string("user_name"))
                }
        }
        if (allowed) {
            Text("Private ballot", style = MaterialTheme.typography.titleMedium)
            ranks.forEachIndexed { index, user ->
                val name =
                    candidates.firstOrNull { it.optInt("user_id") == user }?.string("user_name")
                        ?: "Former member"
                Row {
                    Text("${index+1}. $name", Modifier.weight(1f))
                    if (index > 0)
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                ranks =
                                    ArrayList(ranks).apply {
                                        removeAt(index)
                                        add(index - 1, user)
                                    }
                            },
                        ) {
                            Text("Up")
                        }
                    TextButton(enabled = !busy, onClick = { ranks = ArrayList(ranks - user) }) {
                        Text("Remove")
                    }
                }
            }
            if (viewer?.optBoolean("needs_side") == true) {
                Text("Choose your voting affiliation")
                options.forEachIndexed { i, option ->
                    val label =
                        option.string("political_affiliation").ifBlank {
                            "Choose this voting community"
                        }
                    TextButton(enabled = !busy, onClick = { choice = i }) {
                        Text((if (i == choice) "✓ " else "") + label)
                    }
                }
            }
            TextButton(
                enabled =
                    !busy &&
                        ranks.isNotEmpty() &&
                        ranks != saved &&
                        ranks.all { it in eligible } &&
                        (viewer?.optBoolean("needs_side") != true || choice in options.indices),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val input = JSONObject().put("rankings", JSONArray(ranks))
                            options.getOrNull(choice)?.let { input.put("declare", it) }
                            election =
                                api.call("elections/$id/ballot", body = input, method = "PUT")
                            ranks = ArrayList(election.ids("my_ballot"))
                            issue = "Ballot recorded"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            issue = "Couldn’t save ballot"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(if (saved.isEmpty()) "Submit ballot" else "Update ballot")
            }
        } else Text(viewer?.string("vote_reason").orEmpty().ifBlank { "Voting is unavailable" })
        if (issue.isNotBlank()) Text(issue)
    }
}
