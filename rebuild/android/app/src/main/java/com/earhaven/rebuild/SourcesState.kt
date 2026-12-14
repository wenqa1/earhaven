package com.earhaven.rebuild

import java.util.UUID

internal const val MAX_SOURCE_DEPTH = 16
internal const val MAX_SOURCE_ROWS = 512
private val sourceHandle = Regex("[A-Za-z0-9_-]{1,128}")

/** Opaque in-memory adapter handle, not a URI or credential. */
@JvmInline internal value class SourceKey private constructor(val value: String) {
    companion object {
        fun parse(value: String): SourceKey? = value.takeIf(sourceHandle::matches)?.let(::SourceKey)
    }
}

internal data class SourceNode(val endpoint: SourceKey, val id: SourceKey)
internal data class SourceEndpoint(val root: SourceNode, val label: String)
internal enum class SourceEntryKind { Folder, File }
internal data class SourceEntry(val node: SourceNode, val label: String, val kind: SourceEntryKind)
internal data class SourceListing(
    val directory: SourceNode,
    val entries: List<SourceEntry>,
    val selfConfirmed: Boolean,
    val rejectedRows: Int = 0,
) {
    val complete: Boolean get() = selfConfirmed && rejectedRows == 0
    val confirmedEmpty: Boolean get() = complete && entries.isEmpty()
}

internal data class SourceRequest(val session: UUID, val generation: Long, val node: SourceNode)
internal enum class SourceFailure { Offline, TimedOut, AuthenticationRequired, Forbidden, Certificate, InvalidListing, Limit, Redirect, Unreachable }
internal sealed interface SourceResponse {
    data class Listed(val listing: SourceListing) : SourceResponse
    data class Failed(val reason: SourceFailure) : SourceResponse
}
internal sealed interface SourceDirectoryStatus {
    data class Loading(val request: SourceRequest, val previous: SourceListing?) : SourceDirectoryStatus
    data class Ready(val listing: SourceListing) : SourceDirectoryStatus
    data class Failed(val reason: SourceFailure, val previous: SourceListing?) : SourceDirectoryStatus
}
internal data class SourceDirectory(val node: SourceNode, val label: String, val status: SourceDirectoryStatus)
internal sealed interface SourceRoute {
    data object Closed : SourceRoute
    data object Index : SourceRoute
    data class Directory(val stack: List<SourceDirectory>) : SourceRoute {
        init { require(stack.isNotEmpty()) }
        val current: SourceDirectory get() = stack.last()
    }
}
internal data class SourcesState(val session: UUID, val route: SourceRoute = SourceRoute.Closed, val lastGeneration: Long = 0) {
    val pending: SourceRequest? get() = ((route as? SourceRoute.Directory)?.current?.status as? SourceDirectoryStatus.Loading)?.request
}
internal sealed interface SourcesAction {
    data object Open : SourcesAction
    data object Close : SourcesAction
    data object Back : SourcesAction
    data object Retry : SourcesAction
    data class SelectEndpoint(val endpoint: SourceEndpoint) : SourcesAction
    data class EnterFolder(val id: SourceKey) : SourcesAction
    data class Receive(val request: SourceRequest, val response: SourceResponse) : SourcesAction
}

/** Produces state and inert request descriptions; this layer cannot perform I/O or act on local playback. */
internal fun reduceSources(state: SourcesState, action: SourcesAction): SourcesState {
    val directory = state.route as? SourceRoute.Directory
    return when (action) {
        SourcesAction.Open -> if (state.route == SourceRoute.Closed) state.copy(route = SourceRoute.Index) else state
        SourcesAction.Close -> state.copy(route = SourceRoute.Closed)
        SourcesAction.Back -> when (val route = state.route) {
            SourceRoute.Closed -> state
            SourceRoute.Index -> state.copy(route = SourceRoute.Closed)
            is SourceRoute.Directory -> if (route.stack.size > 1) state.copy(route = SourceRoute.Directory(route.stack.dropLast(1)))
                else state.copy(route = SourceRoute.Index)
        }
        is SourcesAction.SelectEndpoint -> {
            val endpoint = action.endpoint
            if (state.route == SourceRoute.Closed || !safeSourceLabel(endpoint.label)) state
            else startSourceRequest(state, emptyList(), endpoint.root, endpoint.label, previous = null)
        }
        is SourcesAction.EnterFolder -> {
            val route = directory ?: return state
            val ready = route.current.status as? SourceDirectoryStatus.Ready ?: return state
            val child = ready.listing.entries.firstOrNull { it.node.id == action.id && it.kind == SourceEntryKind.Folder }
                ?: return state
            val stack = route.stack
            if (stack.size >= MAX_SOURCE_DEPTH || stack.any { it.node == child.node }) state
            else startSourceRequest(state, stack, child.node, child.label, previous = null)
        }
        SourcesAction.Retry -> {
            val route = directory ?: return state
            val current = route.current
            val previous = when (val status = current.status) {
                is SourceDirectoryStatus.Ready -> status.listing
                is SourceDirectoryStatus.Loading -> status.previous
                is SourceDirectoryStatus.Failed -> status.previous
            }
            startSourceRequest(state, route.stack.dropLast(1), current.node, current.label, previous)
        }
        is SourcesAction.Receive -> {
            val route = directory ?: return state
            val running = route.current.status as? SourceDirectoryStatus.Loading ?: return state
            if (running.request != action.request) return state
            val status = when (val response = action.response) {
                is SourceResponse.Failed -> SourceDirectoryStatus.Failed(response.reason, running.previous)
                is SourceResponse.Listed -> {
                    val copy = checkedSourceListing(response.listing, running.request.node)
                    if (copy == null) SourceDirectoryStatus.Failed(SourceFailure.InvalidListing, running.previous)
                    else SourceDirectoryStatus.Ready(copy)
                }
            }
            state.copy(route = SourceRoute.Directory(route.stack.dropLast(1) + route.current.copy(status = status)))
        }
    }
}

private fun startSourceRequest(
    state: SourcesState, prefix: List<SourceDirectory>, node: SourceNode, label: String, previous: SourceListing?,
): SourcesState {
    if (state.lastGeneration == Long.MAX_VALUE) {
        val failed = SourceDirectory(node, label, SourceDirectoryStatus.Failed(SourceFailure.Limit, previous))
        return state.copy(route = SourceRoute.Directory(prefix + failed))
    }
    val generation = state.lastGeneration + 1
    val request = SourceRequest(state.session, generation, node)
    val next = SourceDirectory(node, label, SourceDirectoryStatus.Loading(request, previous))
    return state.copy(route = SourceRoute.Directory(prefix + next), lastGeneration = generation)
}

private fun checkedSourceListing(listing: SourceListing, current: SourceNode): SourceListing? {
    if (listing.directory != current || listing.entries.size > MAX_SOURCE_ROWS ||
        listing.rejectedRows !in 0..MAX_SOURCE_ROWS || listing.entries.size + listing.rejectedRows > MAX_SOURCE_ROWS) return null
    val keys = mutableSetOf<SourceKey>()
    if (listing.entries.any { it.node.endpoint != current.endpoint || it.node == current ||
            !keys.add(it.node.id) || !safeSourceLabel(it.label) }) return null
    return listing.copy(entries = listing.entries.toList())
}

private fun safeSourceLabel(label: String): Boolean = label.length in 1..2_048 && label.isNotBlank() &&
    label.none { c -> c.isISOControl() || c == '\u061C' || c in '\u200E'..'\u200F' ||
        c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' }
