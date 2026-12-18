export interface BookRecord {
  id: string;
  title: string;
  author: string;
  coverUrl: string | null;
  description: string;
  sourceType: "LOCAL_TXT" | "LOCAL_EPUB" | "REMOTE_LOCAL" | "REMOTE_SOURCE" | string;
  sourceId: string | null;
  remoteBookUrl: string | null;
  localFilePath?: string;
  totalWordCount: number;
  totalChapters: number;
  currentChapterIndex: number;
  currentParagraphIndex: number;
  scrollOffset: number;
  lastReadTime: number;
  aiTags: string[];
  aiReviewSummary: string;
  aiWarningNotes: string;
  aiRating: number;
  aiUpdatedAt: number;
  category: string;
}

export interface ChapterSummary {
  index: number;
  title: string;
  url?: string | null;
  wordCount: number;
}

export interface ChapterContent extends ChapterSummary {
  content: string;
}

export interface BookSourceRecord {
  id: string;
  name: string;
  groupName: string;
  baseUrl: string;
  enabled: boolean;
  searchUrl: string;
  searchListRule: string;
  searchTitleRule: string;
  searchAuthorRule: string;
  searchBookUrlRule: string;
  searchCoverRule: string;
  searchIntroRule: string;
  searchWordCountRule: string;
  tocListRule: string;
  tocTitleRule: string;
  tocUrlRule: string;
  contentRule: string;
  headersJson: string;
  weight: number;
  updatedAt: number;
}

export interface DiscoverBookItem {
  id: string;
  title: string;
  author: string;
  coverUrl: string | null;
  description: string;
  category: string;
  wordCount: number;
  sourceId: string;
  sourceName: string;
  sourceType: string;
  remoteBookUrl: string | null;
  aiTags: string[];
  aiReviewSummary: string;
  aiWarningNotes: string;
  aiRating: number;
}

export interface PersistedStoreData {
  books: Record<string, BookRecord>;
  sources: Record<string, BookSourceRecord>;
}
