package com.lastwave.app.ui.playlist

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalCategory
import com.lastwave.app.data.localmusic.LocalCategoryEdit
import com.lastwave.app.data.localmusic.LocalCategoryKind
import com.lastwave.app.data.localmusic.LocalLibraryCategories
import com.lastwave.app.ui.common.ExpressiveGroupTrackRow
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.common.groupPositionFor
import com.lastwave.app.ui.theme.ExpressivePillShape
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

internal fun LazyListScope.localCategoryCatalog(
    kind: LocalCategoryKind,
    groups: List<LocalCategory>,
    tracksByGroup: Map<String?, List<GeneratedTrack>>,
    query: String,
    onCreate: () -> Unit,
    onOpen: (String?) -> Unit,
    onFilterTags: (() -> Unit)?,
) {
    val matched = groups.filter { it.kind == kind && it.name.contains(query, ignoreCase = true) }
        .sortedBy { it.name.lowercase() }
    val rows = if (kind == LocalCategoryKind.CREATOR && query.isBlank() && !tracksByGroup[null].isNullOrEmpty()) {
        matched + listOf(null)
    } else matched
    item(key = "category_controls") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(onClick = onCreate, shape = ExpressivePillShape) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(kind.createLabel))
            }
            if (onFilterTags != null) {
                FilledTonalButton(onClick = onFilterTags, shape = ExpressivePillShape) {
                    Text(stringResource(R.string.local_filter_tags))
                }
            }
        }
    }
    if (rows.isEmpty()) {
        item(key = "category_empty") {
            Text(
                stringResource(if (query.isBlank()) R.string.local_empty_categories else R.string.local_empty_filtered),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
    itemsIndexed(rows, key = { _, group -> "category_${group?.id.orEmpty()}" }) { index, group ->
        val title = group?.name ?: stringResource(R.string.local_uncategorized)
        val tracks = tracksByGroup[group?.id].orEmpty()
        ExpressiveGroupTrackRow(
            title = title,
            subtitle = pluralStringResource(R.plurals.local_count_songs, tracks.size, tracks.size),
            position = groupPositionFor(index, rows.size),
            onClick = { onOpen(group?.id) },
            leading = {
                LocalOrganizationCover(
                    tracks = tracks,
                    customUri = group?.coverUri,
                    fallbackIcon = if (kind == LocalCategoryKind.CREATOR) Icons.Filled.Person else Icons.Filled.LocalOffer,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)),
                )
            },
            trailing = { Icon(Icons.Filled.ChevronRight, contentDescription = null) },
        )
    }
}

internal val LocalCategoryKind.createLabel: Int
    @StringRes get() = when (this) {
        LocalCategoryKind.CREATOR -> R.string.local_new_creator
        LocalCategoryKind.TAG -> R.string.local_new_tag
    }

@Composable
internal fun LocalOrganizationCover(
    tracks: List<GeneratedTrack>,
    fallbackIcon: ImageVector,
    modifier: Modifier = Modifier,
    customUri: String? = null,
    collage: Boolean = false,
) {
    val covers = remember(tracks, customUri, collage) {
        if (customUri != null) listOf(customUri)
        else if (collage) tracks.take(4).mapNotNull { localArtworkUri(it.artworkUrl) }.distinct()
        else listOfNotNull(tracks.firstNotNullOfOrNull { localArtworkUri(it.artworkUrl) })
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        Icon(fallbackIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        val rows = covers.chunked(2)
        Column(Modifier.fillMaxSize()) {
            for (row in rows) {
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    for (cover in row) {
                        AsyncImage(
                            model = cover,
                            contentDescription = null,
                            modifier = Modifier.weight(1f).fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }
    }
}

private fun localArtworkUri(url: String?): String? = url?.takeIf {
    it.startsWith("file://") || it.startsWith("content://")
}

@Composable
internal fun LocalCategoryActions(
    category: LocalCategory,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onMerge: (() -> Unit)?,
    onChooseCover: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.feed_more_cd, category.name))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.common_rename)) }, onClick = {
                expanded = false
                onRename()
            })
            if (onChooseCover != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.pl_change_image)) }, onClick = {
                    expanded = false
                    onChooseCover()
                })
            }
            if (onMerge != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.local_merge_tags)) }, onClick = {
                    expanded = false
                    onMerge()
                })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.common_delete)) }, onClick = {
                expanded = false
                onDelete()
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalTrackCategoriesSheet(
    tracks: List<GeneratedTrack>,
    library: LocalLibraryCategories,
    onDismiss: () -> Unit,
    onCreate: suspend (LocalCategoryKind, String) -> String,
    onSave: suspend (LocalCategoryEdit) -> Unit,
) {
    val editState = rememberLocalLibraryEditState()
    val originals = remember(tracks, library.tracks) {
        tracks.map { library.categoriesFor(it.url) }
    }
    val creatorIds = originals.map { it?.creatorId }.distinct()
    var replaceCreator by remember { mutableStateOf(false) }
    var creatorId by remember { mutableStateOf<String?>(null) }
    var tagChanges by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    var newKind by remember { mutableStateOf<LocalCategoryKind?>(null) }
    val shownCreatorId = if (replaceCreator) creatorId else creatorIds.singleOrNull()
    val tagCounts = remember(originals) {
        buildMap<String, Int> {
            for (original in originals) {
                for (tag in original?.tagIds.orEmpty()) put(tag, (get(tag) ?: 0) + 1)
            }
        }
    }
    val creators = library.groups.filter { it.kind == LocalCategoryKind.CREATOR }.sortedBy { it.name.lowercase() }
    val tags = library.groups.filter { it.kind == LocalCategoryKind.TAG }.sortedBy { it.name.lowercase() }

    ModalBottomSheet(
        onDismissRequest = { if (!editState.saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().adaptiveContentWidth(maxWidth = 640.dp)) {
            Text(
                stringResource(R.string.local_edit_categories),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Text(
                tracks.singleOrNull()?.name ?: pluralStringResource(R.plurals.local_count_songs, tracks.size, tracks.size),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                item(key = "creator_title") {
                    CategorySectionTitle(R.string.local_tab_creators, R.string.local_new_creator) {
                        newKind = LocalCategoryKind.CREATOR
                    }
                }
                item(key = "creator_unassigned") {
                    CategoryRadioRow(
                        title = stringResource(R.string.local_uncategorized),
                        selected = shownCreatorId == null && (replaceCreator || creatorIds.size <= 1),
                    ) {
                        replaceCreator = true
                        creatorId = null
                    }
                }
                items(creators, key = { it.id }) { creator ->
                    CategoryRadioRow(creator.name, selected = shownCreatorId == creator.id) {
                        replaceCreator = true
                        creatorId = creator.id
                    }
                }
                item(key = "tag_title") {
                    CategorySectionTitle(R.string.local_tab_tags, R.string.local_new_tag) {
                        newKind = LocalCategoryKind.TAG
                    }
                }
                items(tags, key = { it.id }) { tag ->
                    val state = when (tagChanges[tag.id]) {
                        true -> ToggleableState.On
                        false -> ToggleableState.Off
                        null -> when (tagCounts[tag.id] ?: 0) {
                            0 -> ToggleableState.Off
                            tracks.size -> ToggleableState.On
                            else -> ToggleableState.Indeterminate
                        }
                    }
                    fun toggle() { tagChanges = tagChanges + (tag.id to (state != ToggleableState.On)) }
                    ListItem(
                        headlineContent = { Text(tag.name) },
                        leadingContent = { TriStateCheckbox(state, onClick = null) },
                        modifier = Modifier.triStateToggleable(state, role = Role.Checkbox, onClick = ::toggle),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss, enabled = !editState.saving) { Text(stringResource(R.string.common_cancel)) }
                Button(
                    enabled = !editState.saving && (replaceCreator || tagChanges.isNotEmpty()),
                    onClick = {
                        val edit = LocalCategoryEdit(replaceCreator, creatorId, tagChanges)
                        editState.launch(onDismiss) { onSave(edit) }
                    },
                ) { Text(stringResource(R.string.common_save)) }
            }
        }
    }
    newKind?.let { kind ->
        LocalCategoryNameDialog(kind, library, onDismiss = { newKind = null }) { name ->
            val id = onCreate(kind, name)
            if (kind == LocalCategoryKind.CREATOR) {
                replaceCreator = true
                creatorId = id
            } else {
                tagChanges = tagChanges + (id to true)
            }
        }
    }
}

@Composable
private fun CategorySectionTitle(@StringRes label: Int, @StringRes action: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onClick) { Text(stringResource(action)) }
    }
}

@Composable
private fun CategoryRadioRow(title: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
    )
}

@Composable
internal fun LocalCategoryNameDialog(
    kind: LocalCategoryKind,
    library: LocalLibraryCategories,
    category: LocalCategory? = null,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> Unit,
) {
    var name by rememberSaveable(category?.id, kind) { mutableStateOf(category?.name.orEmpty()) }
    val valid = library.canUseName(kind, name, exceptId = category?.id)
    val editState = rememberLocalLibraryEditState()
    AlertDialog(
        onDismissRequest = { if (!editState.saving) onDismiss() },
        title = { Text(stringResource(if (category == null) kind.createLabel else R.string.common_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text(stringResource(R.string.local_category_name)) },
                singleLine = true,
                isError = name.isNotBlank() && !valid,
                supportingText = if (name.isNotBlank() && !valid) {
                    { Text(stringResource(R.string.local_category_duplicate_name)) }
                } else null,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { editState.launch(onDismiss) { onSave(name) } },
                enabled = valid && !editState.saving,
            ) { Text(stringResource(if (category == null) R.string.common_create else R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !editState.saving) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
internal fun LocalTagSelectionDialog(
    tags: List<LocalCategory>,
    onDismiss: () -> Unit,
    merging: Boolean = false,
    onConfirm: suspend (Set<String>, Boolean) -> Unit,
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var requireAll by rememberSaveable { mutableStateOf(true) }
    val editState = rememberLocalLibraryEditState()
    AlertDialog(
        onDismissRequest = { if (!editState.saving) onDismiss() },
        title = { Text(stringResource(if (merging) R.string.local_merge_tags else R.string.local_filter_tags)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (!merging) {
                    item { CategoryRadioRow(stringResource(R.string.local_match_all_tags), requireAll) { requireAll = true } }
                    item { CategoryRadioRow(stringResource(R.string.local_match_any_tag), !requireAll) { requireAll = false } }
                }
                items(tags, key = { it.id }) { tag ->
                    val checked = tag.id in selected
                    if (merging) {
                        CategoryRadioRow(tag.name, checked) { selected = setOf(tag.id) }
                    } else {
                        ListItem(
                            headlineContent = { Text(tag.name) },
                            leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
                            modifier = Modifier.toggleable(checked, role = Role.Checkbox) {
                                selected = if (checked) selected - tag.id else selected + tag.id
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = tags.any { it.id in selected } && !editState.saving, onClick = {
                editState.launch(onDismiss) { onConfirm(selected, requireAll) }
            }) { Text(stringResource(R.string.common_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !editState.saving) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
internal fun rememberLocalLibraryEditState(): LocalLibraryEditState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { LocalLibraryEditState(context, scope) }
}

internal class LocalLibraryEditState(private val context: Context, private val scope: CoroutineScope) {
    var saving by mutableStateOf(false)
        private set

    fun launch(onSaved: () -> Unit = {}, edit: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                edit()
                onSaved()
            } catch (_: IOException) {
                showError()
            } catch (_: IllegalArgumentException) {
                showError()
            } catch (_: SecurityException) {
                showError()
            } finally {
                saving = false
            }
        }
    }

    private fun showError() {
        Toast.makeText(context, R.string.local_organization_save_failed, Toast.LENGTH_SHORT).show()
    }
}
