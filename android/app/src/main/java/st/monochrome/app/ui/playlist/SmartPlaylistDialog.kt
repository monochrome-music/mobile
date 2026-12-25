package st.monochrome.app.ui.playlist

import st.monochrome.app.ui.components.Quiet
import st.monochrome.app.ui.components.GlassItem
import st.monochrome.app.ui.components.GlassMenu
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import st.monochrome.app.R
import st.monochrome.app.data.UserPlaylist
import st.monochrome.app.ui.LocalMono
import st.monochrome.app.ui.components.MonoTextField
import st.monochrome.app.ui.theme.Mono
import st.monochrome.core.SmartRule
import st.monochrome.core.SmartRules
import st.monochrome.core.smartFields
import st.monochrome.core.smartNewRule
import st.monochrome.core.smartOps
import st.monochrome.core.smartSorts
import st.monochrome.core.smartSupported

private val RulesSaver = listSaver<List<SmartRule>, String>(
    save = { l -> l.flatMap { listOf(it.field, it.op, it.value) } },
    restore = { l -> l.chunked(3) { SmartRule(it[0], it[1], it[2]) } },
)

private fun fieldLabel(field: String): Int = when (field) {
    "liked" -> R.string.smart_field_liked
    "artist" -> R.string.smart_field_artist
    "album" -> R.string.smart_field_album
    "title" -> R.string.smart_field_title
    "year" -> R.string.smart_field_year
    "playCount" -> R.string.smart_field_play_count
    "skipCount" -> R.string.smart_field_skip_count
    "likedAt" -> R.string.smart_field_liked_at
    "lastPlayed" -> R.string.smart_field_last_played
    else -> R.string.smart_field_last_skipped
}

private fun opLabel(op: String): Int = when (op) {
    "is" -> R.string.smart_op_is
    "isNot" -> R.string.smart_op_is_not
    "contains" -> R.string.smart_op_contains
    "notContains" -> R.string.smart_op_not_contains
    "atLeast" -> R.string.smart_op_at_least
    "atMost" -> R.string.smart_op_at_most
    "inLast" -> R.string.smart_op_in_last
    else -> R.string.smart_op_not_in_last
}

private fun sortLabel(sort: String): Int = when (sort) {
    "recentlyLiked" -> R.string.smart_sort_recently_liked
    "mostPlayed" -> R.string.smart_sort_most_played
    "leastPlayed" -> R.string.smart_sort_least_played
    "recentlyPlayed" -> R.string.smart_sort_recently_played
    "leastRecentlyPlayed" -> R.string.smart_sort_least_recently_played
    "newest" -> R.string.smart_sort_newest
    "oldest" -> R.string.smart_sort_oldest
    "title" -> R.string.smart_sort_title
    "artist" -> R.string.smart_sort_artist
    else -> R.string.smart_sort_random
}

private fun matchLabel(mode: String): Int = if (mode == "any") R.string.smart_match_any else R.string.smart_match_all

private fun flagLabel(value: String): Int = if (value == "true") R.string.smart_yes else R.string.smart_no

@Composable
private fun Choice(value: String, options: List<String>, label: (String) -> Int, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Quiet {
        Box(modifier) {
            Row(
                Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp)).background(Mono.Elevated)
                    .clickable(enabled = options.size > 1) { open = true }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(label(value)),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mono.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (options.size > 1) Icon(Icons.Rounded.ExpandMore, null, tint = Mono.Muted, modifier = Modifier.size(18.dp))
            }
            GlassMenu(open, onDismissRequest = { open = false }) {
                options.forEach { o ->
                    GlassItem(
                        text = { Text(stringResource(label(o))) },
                        trailingIcon = { if (o == value) Icon(Icons.Rounded.Check, null, tint = Mono.Text) },
                        onClick = { open = false; onPick(o) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleRow(rule: SmartRule, onChange: (SmartRule) -> Unit, onRemove: () -> Unit) {
    val ops = remember(rule.field) { smartOps(rule.field) }
    val date = "inLast" in ops
    val number = date || "atLeast" in ops
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Choice(rule.field, remember { smartFields() }, ::fieldLabel, Modifier.weight(1f)) { onChange(smartNewRule(it)) }
                Choice(rule.op, ops, ::opLabel, Modifier.weight(1f)) { onChange(rule.copy(op = it)) }
            }
            if (rule.field == "liked") Choice(rule.value, listOf("true", "false"), ::flagLabel) { onChange(rule.copy(value = it)) }
            else MonoTextField(
                rule.value,
                { v -> onChange(rule.copy(value = if (number) v.filter(Char::isDigit).take(6) else v.take(200))) },
                stringResource(if (date) R.string.smart_days else R.string.smart_value),
                Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Next),
            )
        }
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, stringResource(R.string.smart_remove_rule), tint = Mono.Muted, modifier = Modifier.size(20.dp)) }
    }
}

@Composable
fun SmartPlaylistDialog(initial: UserPlaylist?, onDismiss: () -> Unit, onSave: (name: String, rules: SmartRules) -> Unit) {
    val mono = LocalMono.current
    val from = initial?.smart
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var mode by rememberSaveable { mutableStateOf(from?.mode ?: "all") }
    var sort by rememberSaveable { mutableStateOf(from?.sort ?: "recentlyLiked") }
    var limit by rememberSaveable { mutableStateOf(from?.limit?.takeIf { it > 0u }?.toString() ?: "") }
    var rows by rememberSaveable(stateSaver = RulesSaver) { mutableStateOf(from?.rules ?: listOf(smartNewRule("liked"))) }
    val rules = SmartRules(mode, rows, sort, limit.toUIntOrNull()?.takeIf { it > 0u })
    val complete = remember(rules) { smartSupported(rules) }
    val canSave = name.isNotBlank() && complete
    var count by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(rules) { count = if (complete) mono.playlists.smartCount(rules) else null }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Mono.Raised,
        titleContentColor = Mono.Text,
        title = { Text(stringResource(if (initial == null) R.string.smart_new else R.string.smart_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.smart_description), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                MonoTextField(
                    name, { name = it.take(100) }, stringResource(R.string.folders_field_name),
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                )
                if (rows.size > 1) Choice(mode, listOf("all", "any"), ::matchLabel) { mode = it }
                rows.forEachIndexed { i, r ->
                    RuleRow(
                        r,
                        onChange = { next -> rows = rows.mapIndexed { j, old -> if (i == j) next else old } },
                        onRemove = { rows = rows.filterIndexed { j, _ -> i != j } },
                    )
                }
                TextButton(onClick = { rows = rows + smartNewRule("artist") }) {
                    Icon(Icons.Rounded.Add, null, tint = Mono.Text, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.smart_add_rule), color = Mono.Text, modifier = Modifier.padding(start = 6.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.smart_sort_by), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
                    Choice(sort, remember { smartSorts() }, ::sortLabel) { sort = it }
                }
                MonoTextField(
                    limit, { v -> limit = v.filter(Char::isDigit).take(6) }, stringResource(R.string.smart_limit),
                    Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    supportingText = if (rules.limit == null) stringResource(R.string.smart_no_limit) else null,
                )
                count?.let { Text(pluralStringResource(R.plurals.smart_matching, it, it), style = MaterialTheme.typography.bodyMedium, color = Mono.Text) }
                Text(stringResource(R.string.smart_device_note), style = MaterialTheme.typography.bodySmall, color = Mono.Muted)
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = { onSave(name, rules) }) {
                Text(stringResource(if (initial == null) R.string.folders_create else R.string.action_save), color = if (canSave) Mono.Text else Mono.Faint)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Mono.Muted) } },
    )
}
