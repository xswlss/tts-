package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.data.local.ActivitySessionType
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.PageTurnMode
import com.example.data.local.ReaderBackgroundTexture
import com.example.data.local.ReaderFontStyle
import com.example.data.local.ReaderThemeMode
import com.example.data.parser.TextSegmenter
import com.example.data.repository.BookKeywordSearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReaderUiState(
    val book: BookEntity? = null,
    val chapters: List<ChapterEntity> = emptyList(),
    val bookmarks: List<BookmarkEntity> = emptyList(),
    val currentChapterIndex: Int = 0,
    val currentChapterTitle: String = "",
    val paragraphs: List<String> = emptyList(),
    val currentParagraphIndex: Int = 0,
    val currentPageIndex: Int = 0,
    val savedScrollOffset: Int = 0,
    val positionRestoreToken: Int = 0,
    val preferSavedPageIndex: Boolean = true,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val toastMessage: String? = null,
    // Full-book keyword search state
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchScannedChapters: Int = 0,
    val searchTotalChapters: Int = 0,
    val searchResult: BookKeywordSearchResult? = null,
    val activeHighlightKeyword: String = "",
    val activeMatchIndex: Int = -1,
    val activeHighlightParagraph: Int = -1
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    private val repository = app.repository
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val prefs: StateFlow<AppPreferences> = repository.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var activeBookId: String? = null
    private var observeBookJob: Job? = null
    private var observeChaptersJob: Job? = null
    private var observeBookmarksJob: Job? = null
    private var readingTimerJob: Job? = null
    private var keywordSearchJob: Job? = null
    private var loadChapterJob: Job? = null

    private var activeSessionId: Long = 0L
    private var activeSessionChapterIdx: Int = -1
    private var activeSessionElapsedSec: Long = 0L
    private var activeSessionLastTickMs: Long = 0L
    private var hasClosedCurrentExit: Boolean = false

    fun openBook(bookId: String, overrideChapter: Int? = null, overrideParagraph: Int? = null) {
        val isSameBook = activeBookId == bookId
        if (isSameBook && !hasClosedCurrentExit && overrideChapter == null && overrideParagraph == null && _uiState.value.paragraphs.isNotEmpty()) {
            return
        }
        activeBookId = bookId
        hasClosedCurrentExit = false
        activeSessionId = 0L
        activeSessionChapterIdx = -1
        activeSessionElapsedSec = 0L

        if (!isSameBook) {
            keywordSearchJob?.cancel()
            _uiState.update {
                ReaderUiState(
                    book = null,
                    isLoading = true
                )
            }
        }

        observeBookJob?.cancel()
        observeChaptersJob?.cancel()
        observeBookmarksJob?.cancel()

        observeBookJob = viewModelScope.launch {
            repository.observeBook(bookId).distinctUntilChanged().collect { b ->
                _uiState.update { it.copy(book = b) }
            }
        }
        observeChaptersJob = viewModelScope.launch {
            repository.observeChapterSummaries(bookId).distinctUntilChanged().collect { list ->
                _uiState.update { it.copy(chapters = list) }
            }
        }
        observeBookmarksJob = viewModelScope.launch {
            repository.observeBookmarks(bookId).distinctUntilChanged().collect { marks ->
                _uiState.update { it.copy(bookmarks = marks) }
            }
        }

        viewModelScope.launch {
            val book = repository.getBookById(bookId)
            val isExactResume = overrideChapter == null && overrideParagraph == null
            val startChapter = (overrideChapter ?: book?.currentChapterIndex ?: 0).coerceAtLeast(0)
            val startParagraph = (overrideParagraph ?: book?.currentParagraphIndex ?: 0).coerceAtLeast(0)
            val startPage = if (isExactResume) (book?.currentPageIndex ?: 0).coerceAtLeast(0) else 0
            val startOffset = if (isExactResume) (book?.scrollOffset ?: 0).coerceAtLeast(0) else 0

            loadChapter(
                chapterIndex = startChapter,
                paragraphIndex = startParagraph,
                pageIndex = startPage,
                scrollOffset = startOffset,
                preferPageIndex = isExactResume
            )
        }

        startReadingTimer()
    }

    fun loadChapter(
        chapterIndex: Int,
        paragraphIndex: Int = 0,
        pageIndex: Int = 0,
        scrollOffset: Int = 0,
        preferPageIndex: Boolean = false
    ) {
        val bookId = activeBookId ?: return
        loadChapterJob?.cancel()
        loadChapterJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = repository.loadChapterContent(bookId, chapterIndex)
            result.onSuccess { chapter ->
                val paras = withContext(Dispatchers.Default) {
                    TextSegmenter.splitParagraphs(chapter.content)
                }
                val safePara = paragraphIndex.coerceIn(0, (paras.size - 1).coerceAtLeast(0))
                val safePage = pageIndex.coerceAtLeast(0)
                val safeOffset = scrollOffset.coerceAtLeast(0)
                val chapterTitle = chapter.title.ifBlank { "第 ${chapterIndex + 1} 章" }

                _uiState.update {
                    it.copy(
                        currentChapterIndex = chapterIndex,
                        currentChapterTitle = chapterTitle,
                        paragraphs = paras,
                        currentParagraphIndex = safePara,
                        currentPageIndex = safePage,
                        savedScrollOffset = safeOffset,
                        preferSavedPageIndex = preferPageIndex,
                        positionRestoreToken = it.positionRestoreToken + 1,
                        isLoading = false,
                        errorMessage = null
                    )
                }

                // Switch per-chapter reading session when chapter changes
                beginOrSwitchReadingSession(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapterTitle,
                    startPage = safePage,
                    paragraphIndex = safePara
                )

                repository.saveProgress(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    paragraphIndex = safePara,
                    scrollOffset = safeOffset,
                    pageIndex = safePage
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "章节内容加载失败"
                    )
                }
            }
        }
    }

    fun nextChapter() {
        val s = _uiState.value
        val maxIdx = (s.chapters.size - 1).coerceAtLeast((s.book?.totalChapters ?: 1) - 1)
        if (s.currentChapterIndex < maxIdx) {
            loadChapter(s.currentChapterIndex + 1, 0, 0, 0, preferPageIndex = false)
        } else {
            _uiState.update { it.copy(toastMessage = "已经是最后一章了") }
        }
    }

    fun previousChapter() {
        val s = _uiState.value
        if (s.currentChapterIndex > 0) {
            loadChapter(s.currentChapterIndex - 1, 0, 0, 0, preferPageIndex = false)
        } else {
            _uiState.update { it.copy(toastMessage = "已经是第一章了") }
        }
    }

    fun persistReadingPosition(
        paragraphIndex: Int,
        pageIndex: Int? = null,
        scrollOffset: Int
    ) {
        val bookId = activeBookId ?: return
        val s = _uiState.value
        val safePara = paragraphIndex.coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0))
        val safePage = (pageIndex ?: s.currentPageIndex).coerceAtLeast(0)
        val safeOffset = scrollOffset.coerceAtLeast(0)
        if (safePara == s.currentParagraphIndex &&
            safePage == s.currentPageIndex &&
            safeOffset == s.savedScrollOffset
        ) {
            return
        }
        _uiState.update {
            it.copy(
                currentParagraphIndex = safePara,
                currentPageIndex = safePage,
                savedScrollOffset = safeOffset
            )
        }
        persistScope.launch {
            repository.saveProgress(
                bookId = bookId,
                chapterIndex = s.currentChapterIndex,
                paragraphIndex = safePara,
                scrollOffset = safeOffset,
                pageIndex = safePage
            )
        }
    }

    // ==================== Full-Book Keyword Search ====================
    fun searchKeywordInBook(query: String) {
        val bookId = activeBookId ?: return
        val trimmed = query.trim()
        keywordSearchJob?.cancel()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(
                    searchQuery = "",
                    isSearching = false,
                    searchResult = null,
                    activeHighlightKeyword = "",
                    activeMatchIndex = -1,
                    activeHighlightParagraph = -1
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                searchQuery = trimmed,
                isSearching = true,
                searchScannedChapters = 0,
                searchTotalChapters = it.chapters.size.coerceAtLeast(it.book?.totalChapters ?: 0)
            )
        }

        keywordSearchJob = viewModelScope.launch {
            val result = repository.searchBookKeyword(
                bookId = bookId,
                rawKeyword = trimmed,
                syncUncachedRemote = true
            ) { scanned, total ->
                _uiState.update {
                    it.copy(searchScannedChapters = scanned, searchTotalChapters = total)
                }
            }
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchScannedChapters = result.scannedChaptersCount,
                    searchTotalChapters = result.totalChaptersCount,
                    searchResult = result
                )
            }
        }
    }

    fun jumpToSearchMatch(matchIndex: Int) {
        val s = _uiState.value
        val result = s.searchResult ?: return
        if (result.matches.isEmpty()) return
        val safeIdx = ((matchIndex % result.matches.size) + result.matches.size) % result.matches.size
        val match = result.matches[safeIdx]

        _uiState.update {
            it.copy(
                activeHighlightKeyword = result.keyword,
                activeMatchIndex = safeIdx,
                activeHighlightParagraph = match.paragraphIndex
            )
        }

        if (match.chapterIndex == s.currentChapterIndex && s.paragraphs.isNotEmpty()) {
            val safePara = match.paragraphIndex.coerceIn(0, s.paragraphs.lastIndex)
            _uiState.update {
                it.copy(
                    currentParagraphIndex = safePara,
                    savedScrollOffset = 0,
                    preferSavedPageIndex = false,
                    positionRestoreToken = it.positionRestoreToken + 1
                )
            }
        } else {
            loadChapter(
                chapterIndex = match.chapterIndex,
                paragraphIndex = match.paragraphIndex,
                pageIndex = 0,
                scrollOffset = 0,
                preferPageIndex = false
            )
        }
    }

    fun stepSearchMatch(delta: Int) {
        val s = _uiState.value
        val total = s.searchResult?.matches?.size ?: 0
        if (total == 0) return
        val base = if (s.activeMatchIndex < 0) 0 else s.activeMatchIndex
        jumpToSearchMatch(base + delta)
    }

    fun clearSearchHighlight() {
        _uiState.update {
            it.copy(
                activeHighlightKeyword = "",
                activeMatchIndex = -1,
                activeHighlightParagraph = -1
            )
        }
    }

    // ==================== Bookmarks, AI Review & Typography ====================
    fun addBookmarkAtCurrent() {
        val bookId = activeBookId ?: return
        val s = _uiState.value
        val excerpt = s.paragraphs.getOrNull(s.currentParagraphIndex)
            ?: s.paragraphs.firstOrNull()
            ?: s.currentChapterTitle
        viewModelScope.launch {
            repository.addBookmark(
                bookId = bookId,
                chapterIndex = s.currentChapterIndex,
                chapterTitle = s.currentChapterTitle.ifBlank { "第 ${s.currentChapterIndex + 1} 章" },
                paragraphIndex = s.currentParagraphIndex,
                excerpt = excerpt
            )
            _uiState.update { it.copy(toastMessage = "已添加书签") }
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            repository.deleteBookmark(id)
            _uiState.update { it.copy(toastMessage = "已删除书签") }
        }
    }

    fun updateBookAiReview(tags: List<String>, summary: String, warnings: String, rating: Float) {
        val bookId = activeBookId ?: return
        viewModelScope.launch {
            repository.updateBookAiReview(bookId, tags, summary, warnings, rating)
            _uiState.update { it.copy(toastMessage = "AI 简评已更新") }
        }
    }

    fun updateReaderTypography(
        fontSizeSp: Float? = null,
        lineHeightMultiplier: Float? = null,
        firstLineIndent: Boolean? = null,
        themeMode: ReaderThemeMode? = null,
        pageTurnMode: PageTurnMode? = null,
        brightness: Float? = null,
        eyeCareMode: Boolean? = null,
        fontStyle: ReaderFontStyle? = null,
        bgTexture: ReaderBackgroundTexture? = null,
        paragraphSpacingDp: Float? = null,
        horizontalPaddingDp: Float? = null
    ) {
        viewModelScope.launch {
            repository.preferences.updateReaderSettings(
                fontSizeSp = fontSizeSp,
                lineHeightMultiplier = lineHeightMultiplier,
                firstLineIndent = firstLineIndent,
                themeMode = themeMode,
                pageTurnMode = pageTurnMode,
                brightness = brightness,
                eyeCareMode = eyeCareMode,
                fontStyle = fontStyle,
                bgTexture = bgTexture,
                paragraphSpacingDp = paragraphSpacingDp,
                horizontalPaddingDp = horizontalPaddingDp
            )
        }
    }

    fun toggleDayNightReaderTheme() {
        val current = prefs.value.readerThemeMode
        val next = if (current.isDark) ReaderThemeMode.WARM_CREAM else ReaderThemeMode.AMOLED_BLACK
        updateReaderTypography(themeMode = next)
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    // ==================== Per-Chapter Reading Session Logger ====================
    private fun beginOrSwitchReadingSession(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        startPage: Int,
        paragraphIndex: Int
    ) {
        if (activeSessionId > 0L && activeSessionChapterIdx == chapterIndex) return
        val prevId = activeSessionId
        val prevElapsed = activeSessionElapsedSec
        val prevState = _uiState.value
        val extraBeforeSwitch = if (prevId > 0L && activeSessionLastTickMs > 0L) {
            ((System.currentTimeMillis() - activeSessionLastTickMs) / 1000L).coerceIn(0L, 5L)
        } else {
            0L
        }

        activeSessionId = 0L
        activeSessionChapterIdx = chapterIndex
        activeSessionElapsedSec = 0L
        activeSessionLastTickMs = System.currentTimeMillis()

        persistScope.launch {
            if (prevId > 0L) {
                val totalPrev = (prevElapsed + extraBeforeSwitch).coerceAtLeast(1L)
                if (extraBeforeSwitch > 0L) {
                    repository.recordDurationSeconds(readingDelta = extraBeforeSwitch)
                }
                repository.updateActivitySession(
                    sessionId = prevId,
                    durationSeconds = totalPrev,
                    endPage = prevState.currentPageIndex,
                    paragraphIndex = prevState.currentParagraphIndex,
                    exitedBook = false
                )
            }
            val newId = repository.startActivitySession(
                bookId = bookId,
                sessionType = ActivitySessionType.READING,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                startPage = startPage,
                paragraphIndex = paragraphIndex
            )
            if (activeSessionChapterIdx == chapterIndex && !hasClosedCurrentExit) {
                activeSessionId = newId
                activeSessionLastTickMs = System.currentTimeMillis()
            }
        }
    }

    private fun startReadingTimer() {
        readingTimerJob?.cancel()
        readingTimerJob = viewModelScope.launch(Dispatchers.IO) {
            activeSessionLastTickMs = System.currentTimeMillis()
            while (isActive) {
                delay(5_000L)
                val s = _uiState.value
                if (s.isLoading || s.paragraphs.isEmpty()) {
                    activeSessionLastTickMs = System.currentTimeMillis()
                    continue
                }
                val now = System.currentTimeMillis()
                val deltaSec = ((now - activeSessionLastTickMs) / 1000L).coerceIn(1L, 10L)
                activeSessionLastTickMs = now

                repository.recordDurationSeconds(readingDelta = deltaSec)
                val sid = activeSessionId
                if (sid > 0L) {
                    activeSessionElapsedSec += deltaSec
                    repository.updateActivitySession(
                        sessionId = sid,
                        durationSeconds = activeSessionElapsedSec,
                        endPage = s.currentPageIndex,
                        paragraphIndex = s.currentParagraphIndex,
                        exitedBook = false
                    )
                }
            }
        }
    }

    fun onExitReader() {
        if (hasClosedCurrentExit) return
        hasClosedCurrentExit = true
        readingTimerJob?.cancel()
        readingTimerJob = null

        val bookId = activeBookId
        val s = _uiState.value
        val sid = activeSessionId
        val elapsed = activeSessionElapsedSec
        val extra = if (sid > 0L && activeSessionLastTickMs > 0L) {
            ((System.currentTimeMillis() - activeSessionLastTickMs) / 1000L).coerceIn(0L, 5L)
        } else {
            0L
        }
        activeSessionId = 0L
        activeSessionElapsedSec = 0L

        persistScope.launch {
            if (!bookId.isNullOrBlank() && s.paragraphs.isNotEmpty()) {
                repository.saveProgress(
                    bookId = bookId,
                    chapterIndex = s.currentChapterIndex,
                    paragraphIndex = s.currentParagraphIndex,
                    scrollOffset = s.savedScrollOffset,
                    pageIndex = s.currentPageIndex
                )
            }
            if (extra > 0L) {
                repository.recordDurationSeconds(readingDelta = extra)
            }
            if (sid > 0L) {
                repository.updateActivitySession(
                    sessionId = sid,
                    durationSeconds = (elapsed + extra).coerceAtLeast(1L),
                    endPage = s.currentPageIndex,
                    paragraphIndex = s.currentParagraphIndex,
                    exitedBook = true
                )
            }
        }
    }

    override fun onCleared() {
        onExitReader()
        super.onCleared()
    }
}
