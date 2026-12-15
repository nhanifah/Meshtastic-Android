/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.meshtastic.feature.messaging

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.currentLocaleCode
import org.meshtastic.core.common.util.ioDispatcher
import org.meshtastic.core.model.ContactSettings
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.NodeAddress
import org.meshtastic.core.model.effectiveLongName
import org.meshtastic.core.repository.ActiveConversationTracker
import org.meshtastic.core.repository.ConnectionStateProvider
import org.meshtastic.core.repository.CustomEmojiPrefs
import org.meshtastic.core.repository.FilterPrefs
import org.meshtastic.core.repository.HomoglyphPrefs
import org.meshtastic.core.repository.MeshNotificationManager
import org.meshtastic.core.repository.MessagingController
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.PacketRepository
import org.meshtastic.core.repository.QuickChatActionRepository
import org.meshtastic.core.repository.RadioConfigRepository
import org.meshtastic.core.repository.UiPrefs
import org.meshtastic.core.repository.usecase.SendMessageUseCase
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.UiText
import org.meshtastic.core.resources.reply_original_not_found
import org.meshtastic.core.resources.translation_failed
import org.meshtastic.core.resources.translation_model_download_failed
import org.meshtastic.core.resources.translation_not_required
import org.meshtastic.core.ui.util.SnackbarManager
import org.meshtastic.core.ui.viewmodel.errorEventFlow
import org.meshtastic.core.ui.viewmodel.safeLaunch
import org.meshtastic.core.ui.viewmodel.stateInWhileSubscribed
import org.meshtastic.feature.messaging.translation.DownloadResult
import org.meshtastic.feature.messaging.translation.MessageTranslationService
import org.meshtastic.feature.messaging.translation.TranslationResult
import org.meshtastic.proto.ChannelSet

/**
 * Test seam for resolving [UiText] to a plain string. Unit tests replace [resolve] so ViewModel snackbar paths don't
 * depend on the compose-resources runtime (same pattern as NodeDetailUiTextResolver).
 */
internal object MessagingUiTextResolver {
    var resolve: suspend (UiText) -> String = { it.resolve() }
}

/** State of the translation-model download dialog on the message screen. */
sealed interface TranslationDialogState {
    data object Hidden : TranslationDialogState

    /** Ask the user to confirm downloading the missing [languageTags] models (~[estimatedSizeMb] MB). */
    data class DownloadPrompt(val message: Message, val languageTags: List<String>, val estimatedSizeMb: Int) :
        TranslationDialogState

    data class Downloading(val message: Message) : TranslationDialogState
}

@Suppress("LongParameterList", "TooManyFunctions")
@KoinViewModel
class MessageViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val nodeRepository: NodeRepository,
    radioConfigRepository: RadioConfigRepository,
    quickChatActionRepository: QuickChatActionRepository,
    private val connectionStateProvider: ConnectionStateProvider,
    private val messagingController: MessagingController,
    private val packetRepository: PacketRepository,
    private val uiPrefs: UiPrefs,
    private val customEmojiPrefs: CustomEmojiPrefs,
    private val homoglyphEncodingPrefs: HomoglyphPrefs,
    filterPrefs: FilterPrefs,
    private val meshNotificationManager: MeshNotificationManager,
    private val activeConversationTracker: ActiveConversationTracker,
    private val sendMessageUseCase: SendMessageUseCase,
    private val messageTranslationService: MessageTranslationService,
    private val snackbarManager: SnackbarManager,
) : ViewModel() {
    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _draftMessage = MutableStateFlow<String?>(null)

    /** Persisted draft for the conversation on screen. Null until [loadDraft] has read it back. */
    val draftMessage: StateFlow<String?> = _draftMessage.asStateFlow()

    private val sendErrorEvents = errorEventFlow()

    private var pendingDraftPersistence: Job? = null

    private var draftContactKey: String? = null

    /**
     * Reads the stored draft for [contactKey] once per conversation.
     *
     * [SavedStateHandle] wins over the database when it holds something, because it can carry keystrokes newer than the
     * last debounced write — the database copy is what makes the draft visible to the conversation list and survive the
     * screen being popped.
     */
    fun loadDraft(contactKey: String) {
        if (draftContactKey == contactKey) return
        draftContactKey = contactKey
        _draftMessage.value = null
        // The coroutine itself stays on the view-model dispatcher and only the database read hops to IO, so the
        // publish below is ordered against everything else the view model does rather than racing it.
        safeLaunch(tag = "loadDraft") {
            val restored = savedStateHandle.get<String>(draftKey(contactKey))
            val loaded =
                restored?.takeIf { it.isNotEmpty() }
                    ?: withContext(ioDispatcher) { packetRepository.getDraft(contactKey) }
            // Two loads can be in flight after a fast switch between conversations; only the one still current may
            // publish, or one conversation's unsent text surfaces in another.
            if (draftContactKey == contactKey) _draftMessage.value = loaded
        }
    }

    /**
     * Updates the in-memory draft immediately; the durable writes are debounced by [DRAFT_PERSISTENCE_DELAY_MS], so
     * rapid edits cancel the prior pending flush and only the trailing value persists. On process death within that
     * window the last ≤[DRAFT_PERSISTENCE_DELAY_MS] of typing is not durably saved — a conscious trade-off to avoid
     * per-keystroke jank.
     *
     * No-ops while [draftMessage] is still null, so the composer's initial empty value cannot erase a stored draft
     * before it has been read back.
     */
    fun setDraftMessage(text: String) {
        if (_draftMessage.value == null) return
        _draftMessage.value = text
        val contactKey = draftContactKey ?: return
        pendingDraftPersistence?.cancel()
        pendingDraftPersistence = viewModelScope.launch {
            delay(DRAFT_PERSISTENCE_DELAY_MS)
            savedStateHandle[draftKey(contactKey)] = text
            withContext(ioDispatcher) { packetRepository.setDraft(contactKey, text) }
        }
    }

    fun clearDraftMessage() {
        _draftMessage.value = ""
        pendingDraftPersistence?.cancel()
        pendingDraftPersistence = null
        draftContactKey?.let { contactKey ->
            savedStateHandle[draftKey(contactKey)] = ""
            safeLaunch(context = ioDispatcher, tag = "clearDraft") { packetRepository.setDraft(contactKey, "") }
        }
    }

    /**
     * Our own node as the conversation draws it. Telemetry-only updates of it keep the previous instance (see
     * [drawsLike]), so they do not recompose every row of our own messages.
     */
    val ourNodeInfo: StateFlow<Node?> =
        nodeRepository.ourNodeInfo
            .distinctUntilChanged { old, new -> old === new || (old != null && new != null && old.drawsLike(new)) }
            .stateInWhileSubscribed(initialValue = nodeRepository.ourNodeInfo.value)

    val connectionState = connectionStateProvider.connectionState

    /**
     * Every node by number, as the message rows draw them. Emits only when a node's name, chip or ignored state changes
     * — not on the last-heard, SNR and metrics updates nearly every packet brings (see [stableMessageNodes]). Read from
     * the in-memory node table, so it costs no database query.
     */
    val messageNodes: StateFlow<Map<Int, Node>> =
        nodeRepository.nodeDBbyNum
            .scan(emptyMap<Int, Node>()) { previous, nodes -> stableMessageNodes(previous, nodes.values) }
            .distinctUntilChanged { old, new -> old === new }
            .stateInWhileSubscribed(initialValue = emptyMap())

    /** Every node as the in-memory table holds it now, live telemetry included, for one-off reads like relay names. */
    fun liveNodes(): List<Node> = nodeRepository.nodeDBbyNum.value.values.toList()

    /**
     * `@mention` targets for the composer, most recently heard first (the order an empty query suggests). Built here,
     * once per node-list change that alters a name or the order, instead of in composition on every node update.
     */
    internal val mentionCandidates: StateFlow<PersistentMap<String, MentionCandidate>> =
        nodeRepository
            .getNodes()
            .map { nodes -> nodes.map { MentionCandidate(it.user.id, it.effectiveLongName, it.user.short_name) } }
            .distinctUntilChanged()
            .map { candidates -> candidates.associateBy { it.id }.toPersistentMap() }
            .stateInWhileSubscribed(initialValue = persistentMapOf())

    val channels = radioConfigRepository.channelSetFlow.stateInWhileSubscribed(ChannelSet.Builder().build())

    val showQuickChat = uiPrefs.showQuickChat

    val showFullMessageTimestamps = uiPrefs.showFullMessageTimestamps

    val whatsappMode = uiPrefs.whatsappMode

    val messageFilterEnabled = filterPrefs.filterEnabled

    private val _showFiltered = MutableStateFlow(false)
    val showFiltered: StateFlow<Boolean> = _showFiltered.asStateFlow()

    val quickChatActions = quickChatActionRepository.getAllActions().stateInWhileSubscribed(initialValue = emptyList())

    val contactSettings: StateFlow<Map<String, ContactSettings>> =
        packetRepository.getContactSettings().stateInWhileSubscribed(initialValue = emptyMap())

    private val contactKeyForPagedMessages: MutableStateFlow<String?> = MutableStateFlow(null)

    /**
     * Paged messages of the conversation chosen with [setContactKey]. A single property rather than a getter taking the
     * key, so composition only reads it and never writes view-model state.
     */
    val pagedMessages: Flow<PagingData<Message>> =
        combine(contactKeyForPagedMessages.filterNotNull(), _showFiltered, contactSettings) {
                contactKey,
                showFiltered,
                settings,
            ->
            // If filtering is disabled for this contact, always include filtered messages
            val filteringDisabled = settings[contactKey]?.filteringDisabled ?: false
            val includeFiltered = showFiltered || filteringDisabled
            contactKey to includeFiltered
        }
            // The settings table also holds every conversation's draft and read marker, so it emits on each debounced
            // keystroke and each mark-as-read. Only the two values above change what the pager loads; anything else
            // reaching flatMapLatest would build a new Pager, reload from the database and drop the scroll position.
            .distinctUntilChanged()
            .flatMapLatest { (contactKey, includeFiltered) ->
                packetRepository.getMessagesFromPaged(contactKey, includeFiltered, ::getNode)
            }
            .cachedIn(viewModelScope)

    val frequentEmojis: List<String>
        get() =
            customEmojiPrefs.customEmojiFrequency.value
                ?.split(",")
                ?.mapNotNull { entry ->
                    val parts = entry.split("=", limit = 2)
                    val count = parts.getOrNull(1)?.toIntOrNull()
                    if (parts.size == 2 && parts[0].isNotEmpty() && count != null) parts[0] to count else null
                }
                ?.sortedByDescending { it.second }
                ?.map { it.first }
                ?.take(6) ?: listOf("👍", "👎", "😂", "🔥", "❤️", "😮")

    val homoglyphEncodingEnabled = homoglyphEncodingPrefs.homoglyphEncodingEnabled

    val firstUnreadMessageUuid: StateFlow<Long?> =
        contactKeyForPagedMessages
            .filterNotNull()
            .flatMapLatest { packetRepository.getFirstUnreadMessageUuid(it) }
            .stateInWhileSubscribed(null)

    val hasUnreadMessages: StateFlow<Boolean?> =
        contactKeyForPagedMessages
            .filterNotNull()
            .flatMapLatest { packetRepository.hasUnreadMessages(it) }
            .stateInWhileSubscribed(null)

    val unreadCount: StateFlow<Int> =
        contactKeyForPagedMessages
            .filterNotNull()
            .flatMapLatest { packetRepository.getUnreadCountFlow(it) }
            .stateInWhileSubscribed(0)

    val filteredCount: StateFlow<Int> =
        contactKeyForPagedMessages
            .filterNotNull()
            .flatMapLatest { packetRepository.getFilteredCountFlow(it) }
            .stateInWhileSubscribed(0)

    // region ── Search ──

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    private val _searchResultIndex = MutableStateFlow(0)
    val searchResultIndex: StateFlow<Int> = _searchResultIndex.asStateFlow()

    @OptIn(FlowPreview::class)
    val searchResults: StateFlow<List<Message>> =
        combine(_searchQuery, contactKeyForPagedMessages) { query, contactKey -> query to contactKey }
            .debounce(SEARCH_DEBOUNCE_MS)
            .flatMapLatest { (query, contactKey) ->
                if (query.length < MIN_SEARCH_LENGTH) {
                    flowOf(emptyList())
                } else {
                    packetRepository.searchMessages(query, contactKey, ::getNode)
                }
            }
            .stateInWhileSubscribed(emptyList())

    /** The currently focused search result message (for scroll-to-match). */
    val currentSearchResult: StateFlow<Message?> =
        combine(searchResults, _searchResultIndex) { results, index -> results.getOrNull(index) }
            .stateInWhileSubscribed(null)

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        _searchResultIndex.value = 0
    }

    fun navigateToNextResult() {
        val max = searchResults.value.size
        if (max == 0) return
        _searchResultIndex.update { (it + 1) % max }
    }

    fun navigateToPreviousResult() {
        val max = searchResults.value.size
        if (max == 0) return
        _searchResultIndex.update { if (it == 0) max - 1 else it - 1 }
    }

    fun toggleSearch() {
        _isSearchActive.value = !_isSearchActive.value
        if (!_isSearchActive.value) {
            _searchQuery.value = ""
            _searchResultIndex.value = 0
        }
    }

    fun closeSearch() {
        _isSearchActive.value = false
        _searchQuery.value = ""
        _searchResultIndex.value = 0
    }

    // endregion

    init {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            sendErrorEvents.collect { snackbarManager.showSnackbar(MessagingUiTextResolver.resolve(it)) }
        }
        val contactKey = savedStateHandle.get<String>("contactKey")
        if (contactKey != null) {
            contactKeyForPagedMessages.value = contactKey
        }
    }

    fun setContactKey(contactKey: String) {
        if (contactKeyForPagedMessages.value != contactKey) {
            contactKeyForPagedMessages.value = contactKey
        }
    }

    fun setTitle(title: String) {
        _title.value = title
    }

    /**
     * Returns a non-paged reactive [Flow] of messages for a conversation. Used by desktop targets that don't use
     * paging-compose.
     *
     * @param contactKey The unique contact key identifying the conversation.
     * @param limit Optional maximum number of messages to return (null = all).
     */
    fun getMessagesFlow(contactKey: String, limit: Int? = null): Flow<List<Message>> {
        if (contactKeyForPagedMessages.value != contactKey) {
            contactKeyForPagedMessages.value = contactKey
        }
        return packetRepository.getMessagesFrom(contactKey, limit = limit, getNode = ::getNode)
    }

    fun toggleShowQuickChat() {
        uiPrefs.toggleShowQuickChat()
    }

    fun toggleShowFiltered() {
        _showFiltered.update { !it }
    }

    fun setContactFilteringDisabled(contactKey: String, disabled: Boolean) {
        safeLaunch(context = ioDispatcher, tag = "setContactFilteringDisabled") {
            packetRepository.setContactFilteringDisabled(contactKey, disabled)
        }
    }

    fun getNode(userId: String?) = nodeRepository.getNode(userId ?: NodeAddress.ID_BROADCAST)

    fun getUser(userId: String?) = nodeRepository.getUser(userId ?: NodeAddress.ID_BROADCAST)

    /** Name to show for a node: its local display name when set, else the broadcast long name. */
    fun getLongName(userId: String?): String {
        val id = userId ?: NodeAddress.ID_BROADCAST
        return nodeRepository.getNode(id).displayName.ifBlank { nodeRepository.getUser(id).long_name }
    }

    /**
     * Sends a message to a contact or channel.
     *
     * If the message is a direct message (no channel specified), this function will:
     * - If the device firmware version is older than 2.7.12, it will mark the destination node as a favorite to prevent
     *   it from being removed from the on-device node database.
     * - If the device firmware version is 2.7.12 or newer, it will send a shared contact to the destination node.
     *
     * @param str The message content.
     * @param contactKey The unique contact key, which is a combination of channel (optional) and node ID. Defaults to
     *   broadcasting on channel 0.
     * @param replyId The ID of the message this is a reply to, if any.
     */
    fun sendMessage(str: String, contactKey: String = "0${NodeAddress.ID_BROADCAST}", replyId: Int? = null) {
        safeLaunch(errorEvents = sendErrorEvents, tag = "sendMessage") {
            sendMessageUseCase.invoke(str, contactKey, replyId)
        }
    }

    fun sendReaction(emoji: String, replyId: Int, contactKey: String) =
        safeLaunch(tag = "sendReaction") { messagingController.sendReaction(emoji, replyId, contactKey) }

    fun deleteMessages(uuidList: List<Long>) =
        safeLaunch(context = ioDispatcher, tag = "deleteMessages") { packetRepository.deleteMessages(uuidList) }

    /**
     * Sends message [uuid] again in place: it keeps its position and reply link, and a refused or failed send leaves
     * the row as it was.
     */
    fun resendMessage(uuid: Long, contactKey: String) {
        safeLaunch(errorEvents = sendErrorEvents, tag = "resendMessage") {
            sendMessageUseCase.resend(uuid, contactKey)
        }
    }

    // region ── Translation ──

    /** Whether on-device translation into the current locale is possible (always false on F-Droid/desktop). */
    val translationAvailable: StateFlow<Boolean> = flow {
        emit(messageTranslationService.isLanguageAvailable(currentLocaleCode()))
    }
        .stateInWhileSubscribed(initialValue = false)

    private val _translationDialogState = MutableStateFlow<TranslationDialogState>(TranslationDialogState.Hidden)
    val translationDialogState: StateFlow<TranslationDialogState> = _translationDialogState.asStateFlow()

    /** Translates [message] into the device language, or just re-shows a previously persisted translation. */
    // Translation methods use plain safeLaunch (like sendMessage): every call inside is a main-safe suspend
    // function (the repository hops to IO internally), and tests stay on the deterministic test scheduler.
    fun translateMessage(message: Message) = safeLaunch(tag = "translateMessage") {
        if (message.translatedText != null) {
            packetRepository.setShowTranslated(message.uuid, true)
            return@safeLaunch
        }
        when (val result = messageTranslationService.translate(message.text, currentLocaleCode())) {
            is TranslationResult.Success ->
                packetRepository.setMessageTranslation(message.uuid, result.translatedText)

            is TranslationResult.NotRequired ->
                snackbarManager.showSnackbar(
                    MessagingUiTextResolver.resolve(UiText.Resource(Res.string.translation_not_required)),
                )

            is TranslationResult.ModelDownloadRequired ->
                _translationDialogState.value =
                    TranslationDialogState.DownloadPrompt(message, result.languageTags, result.estimatedSizeMb)

            is TranslationResult.Unavailable ->
                snackbarManager.showSnackbar(
                    MessagingUiTextResolver.resolve(UiText.Resource(Res.string.translation_failed)),
                )
        }
    }

    /** A tapped reply quote whose original was deleted, or is older than the history the jump searched. */
    fun showOriginalNotFound() = safeLaunch(tag = "showOriginalNotFound") {
        snackbarManager.showSnackbar(
            MessagingUiTextResolver.resolve(UiText.Resource(Res.string.reply_original_not_found)),
        )
    }

    fun toggleShowTranslated(message: Message) = safeLaunch(tag = "toggleShowTranslated") {
        packetRepository.setShowTranslated(message.uuid, !message.showTranslated)
    }

    fun confirmTranslationModelDownload() {
        val prompt = _translationDialogState.value as? TranslationDialogState.DownloadPrompt ?: return
        safeLaunch(tag = "downloadTranslationModel") {
            _translationDialogState.value = TranslationDialogState.Downloading(prompt.message)
            val result = messageTranslationService.downloadLanguageModels(prompt.languageTags)
            _translationDialogState.value = TranslationDialogState.Hidden
            when (result) {
                is DownloadResult.Success -> translateMessage(prompt.message)

                is DownloadResult.Failed ->
                    snackbarManager.showSnackbar(
                        MessagingUiTextResolver.resolve(UiText.Resource(Res.string.translation_model_download_failed)),
                    )
            }
        }
    }

    fun dismissTranslationDialog() {
        _translationDialogState.value = TranslationDialogState.Hidden
    }

    // endregion

    /**
     * Marks [contactKey] as the conversation on screen so an arriving message for it is not also announced as a
     * notification. Paired with [onConversationHidden] on pause — backgrounding the app hides the screen, which is what
     * makes a single signal enough.
     */
    fun onConversationVisible(contactKey: String) = activeConversationTracker.setActive(contactKey)

    fun onConversationHidden(contactKey: String) = activeConversationTracker.clearActive(contactKey)

    fun clearUnreadCount(contact: String, messageUuid: Long, lastReadTimestamp: Long) =
        safeLaunch(context = ioDispatcher, tag = "clearUnreadCount") {
            val existingTimestamp = contactSettings.value[contact]?.lastReadMessageTimestamp ?: Long.MIN_VALUE
            if (lastReadTimestamp <= existingTimestamp) {
                return@safeLaunch
            }
            packetRepository.clearUnreadCount(contact, lastReadTimestamp)
            packetRepository.updateLastReadMessage(contact, messageUuid, lastReadTimestamp)
            val unreadCount = packetRepository.getUnreadCount(contact)
            // The count is read before this suspends, so it can be stale by the time the cancel lands. Re-checking
            // that the conversation is still on screen closes the window: while it is, an arriving message posts no
            // notification at all (ActiveConversationTracker suppresses it), so there is nothing this can erase. Once
            // the user has left, the notification is theirs to see and must survive.
            // Cancelling must go through the domain manager: the conversation is posted under a notification *tag*,
            // so an untagged cancel by id never matches it. This also rebuilds the group summary.
            val stillOnScreen = activeConversationTracker.activeContactKey.value == contact
            if (unreadCount == 0 && stillOnScreen) meshNotificationManager.cancelMessageNotification(contact)
        }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val MIN_SEARCH_LENGTH = 2
        private const val DRAFT_PERSISTENCE_DELAY_MS = 300L
        private const val KEY_DRAFT_MESSAGE_PREFIX = "draftMessage:"

        /** Saved-state drafts are keyed per conversation; one shared entry would leak text between them. */
        private fun draftKey(contactKey: String) = KEY_DRAFT_MESSAGE_PREFIX + contactKey
    }
}
