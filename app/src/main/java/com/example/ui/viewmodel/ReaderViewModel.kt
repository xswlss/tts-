package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.PageTurnMode
import com.example.data.local.ReaderThemeMode
import com.example.data.parser.TextSegmenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ReaderUiState(
    val book: BookEntity? = null,
    val chapters: List<ChapterEntity> = emptyList(),
    val bookmarks: List<BookmarkEntity> = emptyList(),
    val currentChapterIndex: Int = 0,
    val currentChapterTitle: String = "",
    val paragraphs: List<String> = emptyList(),
    val currentParagraphIndex: Int = 0,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val toastMessage: String? = null
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    private val repository = app.repository

    val prefs: StateFlow<AppPreferences> = repository.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var activeBookId: String? = null
    private var observeBookJob: Job? = null
    private var observeChaptersJob: Job? = null
    private var observeBookmarksJob: Job? = null
    private var readingTimerJob: Job? = null

    fun openBook(bookId: String, overrideChapter: Int? = null, overrideParagraph: Int? = null) {
        if (activeBookId == bookId && overrideChapter == null && _uiState.value.paragraphs.isNotEmpty()) {
            return
        }
        activeBookId = bookId

        observeBookJob?.cancel()
        observeChaptersJob?.cancel()
        observeBookmarksJob?.cancel()

        observeBookJob = viewModelScope.launch {
            repository.observeBook(bookId).collect { b ->
                _uiState.update { it.copy(book = b) }
            }
        }
        observeChaptersJob = viewModelScope.launch {
            repository.observeChapterSummaries(bookId).collect { list ->
                _uiState.update { it.copy(chapters = list) }
            }
        }
        observeBookmarksJob = viewModelScope.launch {
            repository.observeBookmarks(bookId).collect { marks ->
                _uiState.update { it.copy(bookmarks = marks) }
            }
        }

        viewModelScope.launch {
            val book = repository.getBookById(bookId)
            val startChapter = (overrideChapter ?: book?.currentChapterIndex ?: 0).coerceAtLeast(0)
            val startParagraph = (overrideParagraph ?: book?.currentParagraphIndex ?: 0).coerceAtLeast(0)
            loadChapter(startChapter, startParagraph)
        }

        startReadingTimer()
    }

    fun loadChapter(chapterIndex: Int, paragraphIndex: Int = 0) {
        val bookId = activeBookId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = repository.loadChapterContent(bookId, chapterIndex)
            result.onSuccess { chapter ->
                val paras = TextSegmenter.splitParagraphs(chapter.content)
                val safePara = paragraphIndex.coerceIn(0, (paras.size - 1).coerceAtLeast(0))
                _uiState.update {
                    it.copy(
                        currentChapterIndex = chapterIndex,
                        currentChapterTitle = chapter.title,
                        paragraphs = paras,
                        currentParagraphIndex = safePara,
                        isLoading = false,
                        errorMessage = null
                    )
                }
                repository.saveProgress(bookId, chapterIndex, safePara, 0)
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
            loadChapter(s.currentChapterIndex + 1, 0)
        } else {
            _uiState.update { it.copy(toastMessage = "已经是最后一章了") }
        }
    }

    fun previousChapter() {
        val s = _uiState.value
        if (s.currentChapterIndex > 0) {
            loadChapter(s.currentChapterIndex - 1, 0)
        } else {
            _uiState.update { it.copy(toastMessage = "已经是第一章了") }
        }
    }

    fun persistScrollPosition(paragraphIndex: Int, scrollOffset: Int) {
        val bookId = activeBookId ?: return
        val s = _uiState.value
        if (paragraphIndex == s.currentParagraphIndex && scrollOffset == 0) return
        _uiState.update { it.copy(currentParagraphIndex = paragraphIndex) }
        viewModelScope.launch {
            repository.saveProgress(bookId, s.currentChapterIndex, paragraphIndex, scrollOffset)
        }
    }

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
        pageTurnMode: PageTurnMode? = null
    ) {
        viewModelScope.launch {
            repository.preferences.updateReaderSettings(
                fontSizeSp = fontSizeSp,
                lineHeightMultiplier = lineHeightMultiplier,
                firstLineIndent = firstLineIndent,
                themeMode = themeMode,
                pageTurnMode = pageTurnMode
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

    private fun startReadingTimer() {
        readingTimerJob?.cancel()
        readingTimerJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15_000L)
                repository.recordDurationSeconds(readingDelta = 15L)
            }
        }
    }

    override fun onCleared() {
        readingTimerJob?.cancel()
        super.onCleared()
    }
}
