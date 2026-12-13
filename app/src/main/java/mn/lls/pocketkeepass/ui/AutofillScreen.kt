package mn.lls.pocketkeepass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import mn.lls.pocketkeepass.R
import mn.lls.pocketkeepass.core.EntryItem
import mn.lls.pocketkeepass.core.ItemIcon
import mn.lls.pocketkeepass.core.SearchResult
import mn.lls.pocketkeepass.security.AccessibleToToolsOnly
import mn.lls.pocketkeepass.ui.theme.PocketKeePassTheme

/**
 * Where an entry will be filled in. [kind] says whether it's a verified website or an app, and
 * [name] is the site's host or the app's package name: the part nobody can fake. An app's own
 * [label] is shown only as a hint, since the app chooses it.
 */
data class FillDestination(val kind: String, val name: String, val label: String?, val isWebsite: Boolean)

/**
 * Choosing the entry to fill into another app's login form: the entries linked to that app or
 * website, or any entry the search finds. The top of the screen always says where the username
 * and password will go, since that's the one thing the user has to check.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutofillScreen(
    /** The website or app that will receive the entry. */
    destination: FillDestination,
    /** The website an app that isn't a verified browser says it shows, or null. */
    claimedDomain: String?,
    linked: List<SearchResult>,
    searchQuery: TextFieldState,
    results: List<SearchResult>,
    onPick: (EntryItem) -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    val searching = searchQuery.text.isNotBlank()
    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets)) {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onCancel) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(
                                stringResource(R.string.autofill_fill_in, destination.kind),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (destination.isWebsite) {
                                // Cut at the start if it's too long: the end of a host name is
                                // the part that says whose site it is.
                                Text(destination.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                            } else {
                                // A package name is shown whole: it's what can't be faked.
                                Text(destination.name, style = MaterialTheme.typography.titleMedium)
                                destination.label?.let { label ->
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.padding(12.dp)) {
                            Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // With linked entries to choose from, the keyboard stays out of their way.
                        SearchField(searchQuery, Modifier.weight(1f).padding(start = 12.dp), focusAtOnce = linked.isEmpty())
                        if (searchQuery.text.isNotEmpty()) {
                            IconButton(onClick = { searchQuery.clearText() }) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "note") {
                val note = when {
                    searching && results.isEmpty() -> stringResource(R.string.search_no_results)
                    // Picking by hand is the user vouching for the app or site, so say what happens.
                    searching -> stringResource(R.string.autofill_pick_explained, destination.name)
                    claimedDomain != null -> stringResource(R.string.autofill_unverified_browser, claimedDomain)
                    linked.isEmpty() -> stringResource(R.string.autofill_none_linked, destination.name)
                    else -> stringResource(R.string.autofill_linked)
                }
                Text(
                    note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            items(if (searching) results else linked, key = { it.entry.id }) { result ->
                EntryRow(
                    result.entry,
                    location = result.groupPath.joinToString(PATH_SEPARATOR),
                    onClick = { onPick(result.entry) },
                )
            }
        }
    }
}

/**
 * Asked after an entry was picked from search: whether to remember it for this app or site, so
 * autofill offers it there by itself next time. Either way the entry is filled in.
 */
@Composable
fun RememberForAutofillDialog(
    entryTitle: String,
    destination: FillDestination,
    needsUpgrade: Boolean,
    onRemember: () -> Unit,
    onJustFill: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.autofill_remember_title)) },
        text = {
            AccessibleToToolsOnly() // a dialog is a window of its own
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.autofill_remember_explained, entryTitle))
                Text(destination.name, style = MaterialTheme.typography.titleSmall)
                destination.label?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (needsUpgrade) {
                    Text(
                        stringResource(R.string.autofill_remember_upgrade),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onRemember) { Text(stringResource(R.string.autofill_remember)) } },
        dismissButton = { TextButton(onClick = onJustFill) { Text(stringResource(R.string.autofill_just_fill)) } },
    )
}

@Preview(showBackground = true)
@Composable
private fun AutofillScreenPreview() {
    PocketKeePassTheme {
        AutofillScreen(
            destination = FillDestination("Website", "login.example.com", label = null, isWebsite = true),
            claimedDomain = null,
            linked = listOf(
                SearchResult(EntryItem("01", "Example", "me@example.com", "https://example.com", ItemIcon(1u, null)), listOf("Sites")),
                SearchResult(EntryItem("02", "Example (work)", "", "https://example.com", ItemIcon(0u, null)), emptyList()),
            ),
            searchQuery = TextFieldState(),
            results = emptyList(),
            onPick = {},
            onCancel = {},
        )
    }
}
