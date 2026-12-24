export type BookSourceType =
  | "LOCAL_TXT"
  | "LOCAL_EPUB"
  | "REMOTE_LOCAL"
  | "AI_URL"
  | "AI_TEXT"
  | string;

export interface BookRecord {
  id: string;
  title: string;
  author: string;
  coverUrl: string | null;
  description: string;
  sourceType: BookSourceType;
  sourceId: string | null;
  remoteBookUrl: string | null;
  localFilePath?: string;
  chaptersJsonPath?: string;
  /** Relative object path inside Google Drive remote root, e.g. ai-downloads/xxx.txt */
  cloudFilePath?: string;
  /** Relative path for structured chapters JSON inside Google Drive remote root */
  cloudChaptersJsonPath?: string;
  /** Local cached path of hosted book cover image under BOOKS_DIR/covers */
  localCoverPath?: string;
  /** Relative Google Drive path for hosted cover image */
  cloudCoverPath?: string;
  /** MIME type of hosted cover image */
  coverMimeType?: string;
  totalWordCount: number;
  totalChapters: number;
  currentChapterIndex: number;
  currentParagraphIndex: number;
  scrollOffset: number;
  lastReadTime: number;
  updatedAt: number;
  aiTags: string[];
  aiReviewSummary: string;
  aiWarningNotes: string;
  aiRating: number;
  aiUpdatedAt: number;
  category: string;
  /** Number of chapters that currently have bound cloud/AI TTS audio */
  audioChaptersCount?: number;
}

export interface ChapterSummary {
  index: number;
  title: string;
  url?: string | null;
  wordCount: number;
  hasAudio?: boolean;
  audioDurationMs?: number;
  audioVoiceLabel?: string;
  audioTtsModel?: string;
  audioTtsModelLabel?: string;
  alignmentMode?: ChapterAudioAlignmentMode;
}

export interface ChapterContent extends ChapterSummary {
  content: string;
}

export type ChapterAudioAlignmentMode = "exact_cues" | "subtitle_parsed" | "auto_weighted";

export interface ChapterAudioCue {
  startMs: number;
  endMs: number;
  text: string;
  paragraphIndex?: number;
  charStart?: number;
  charEnd?: number;
}

export interface ChapterAudioRecord {
  bookId: string;
  chapterIndex: number;
  chapterTitle: string;
  audioUrl?: string | null;
  headers?: Record<string, string>;
  localAudioPath?: string;
  cloudAudioPath?: string;
  mimeType: string;
  fileSizeBytes?: number;
  durationMs?: number;
  voiceLabel?: string;
  ttsModel?: string;
  ttsModelLabel?: string;
  ttsEngine?: string;
  spokenTextHash?: string;
  alignmentCues?: ChapterAudioCue[];
  alignmentMode: ChapterAudioAlignmentMode;
  bodyCoverageRatio?: number;
  updatedAt: number;
}

export type ClientDownloadTaskStatus =
  | "pending"
  | "downloading"
  | "completed"
  | "failed";

export interface ClientDownloadTask {
  id: string;
  url: string;
  headers: Record<string, string>;
  title: string;
  author: string;
  description: string;
  category: string;
  coverUrl: string | null;
  aiTags: string[];
  aiReviewSummary: string;
  aiWarningNotes: string;
  aiRating: number;
  status: ClientDownloadTaskStatus;
  bookId?: string;
  error?: string;
  serverError?: string;
  createdAt: number;
  updatedAt: number;
}

export type DeviceApprovalStatus = "pending" | "approved" | "rejected" | "revoked";

export interface DeviceRecord {
  deviceId: string;
  deviceName: string;
  model: string;
  appVersion: string;
  status: DeviceApprovalStatus;
  pairingCode: string;
  claimSecretHash: string;
  /** SHA-256 hash of Android SSAID hardware fingerprint for uninstall-persistent same-device rebind */
  hardwareFingerprintHash?: string;
  deviceTokenHash?: string;
  /** Held temporarily until the approved phone claims it and makes its first authenticated call */
  claimableToken?: string;
  lastIp: string;
  requestedAt: number;
  approvedAt?: number;
  revokedAt?: number;
  lastSeenAt: number;
}

export interface PersistedStoreData {
  revision: number;
  books: Record<string, BookRecord>;
  deletedBookIds: Record<string, number>;
  downloadTasks: Record<string, ClientDownloadTask>;
  devices: Record<string, DeviceRecord>;
  chapterAudio?: Record<string, Record<number, ChapterAudioRecord>>;
}

export interface StoreChangeEvent {
  revision: number;
  reason: string;
  bookId?: string;
  taskId?: string;
  deviceId?: string;
  timestamp: number;
}
