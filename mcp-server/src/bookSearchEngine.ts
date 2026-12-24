import * as cheerio from "cheerio";
import iconv from "iconv-lite";
import { JsonStore } from "./store.js";
import { LocalLibraryScanner } from "./scanner.js";
import { CloudStorageManager } from "./cloudStorage.js";
import { pushBookText } from "./downloader.js";
import { FanqieMobileClient, type MobileChapterResult } from "./fanqieMobile/client.js";

let sharedMobileClient: FanqieMobileClient | null = null;
export function getFanqieMobileClient(dataDir?: string): FanqieMobileClient {
  if (!sharedMobileClient) {
    sharedMobileClient = new FanqieMobileClient(dataDir ?? process.env.DATA_DIR ?? "./data");
  }
  return sharedMobileClient;
}

const DESKTOP_UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36";

/**
 * Exact offline decoder for Fanqie Novel web reader custom font (`dc027189e0ba4cd.woff2`,
 * Private Use Area U+E3E8..U+E55B, 362 glyphs verified 1:1 against CFF outlines).
 */
export const FANQIE_DC02_MAP: Record<number, string> = {
  0xe3e8: "D", 0xe3e9: "在", 0xe3ea: "主", 0xe3eb: "特", 0xe3ec: "家", 0xe3ed: "军", 0xe3ee: "然",
  0xe3ef: "表", 0xe3f0: "场", 0xe3f1: "4", 0xe3f2: "要", 0xe3f3: "只", 0xe3f4: "v", 0xe3f5: "和",
  0xe3f7: "6", 0xe3f8: "别", 0xe3f9: "还", 0xe3fa: "g", 0xe3fb: "现", 0xe3fc: "儿", 0xe3fd: "岁",
  0xe400: "此", 0xe401: "象", 0xe402: "月", 0xe403: "3", 0xe404: "出", 0xe405: "战", 0xe406: "工",
  0xe407: "相", 0xe408: "o", 0xe409: "男", 0xe40a: "直", 0xe40b: "失", 0xe40c: "世", 0xe40d: "F",
  0xe40e: "都", 0xe40f: "平", 0xe410: "文", 0xe411: "什", 0xe412: "V", 0xe413: "O", 0xe414: "将",
  0xe415: "真", 0xe416: "T", 0xe417: "那", 0xe418: "当", 0xe41a: "会", 0xe41b: "立", 0xe41c: "些",
  0xe41d: "u", 0xe41e: "是", 0xe41f: "十", 0xe420: "张", 0xe421: "学", 0xe422: "气", 0xe423: "大",
  0xe424: "爱", 0xe425: "两", 0xe426: "命", 0xe427: "全", 0xe428: "后", 0xe429: "东", 0xe42a: "性",
  0xe42b: "通", 0xe42c: "被", 0xe42d: "1", 0xe42e: "它", 0xe42f: "乐", 0xe430: "接", 0xe431: "而",
  0xe432: "感", 0xe433: "车", 0xe434: "山", 0xe435: "公", 0xe436: "了", 0xe437: "常", 0xe438: "以",
  0xe439: "何", 0xe43a: "可", 0xe43b: "话", 0xe43c: "先", 0xe43d: "p", 0xe43e: "i", 0xe43f: "叫",
  0xe440: "轻", 0xe441: "M", 0xe442: "士", 0xe443: "w", 0xe444: "着", 0xe445: "变", 0xe446: "尔",
  0xe447: "快", 0xe448: "l", 0xe449: "个", 0xe44a: "说", 0xe44b: "少", 0xe44c: "色", 0xe44d: "里",
  0xe44e: "安", 0xe44f: "花", 0xe450: "远", 0xe451: "7", 0xe452: "难", 0xe453: "师", 0xe454: "放",
  0xe455: "t", 0xe456: "报", 0xe457: "认", 0xe458: "面", 0xe459: "道", 0xe45a: "S", 0xe45c: "克",
  0xe45d: "地", 0xe45e: "度", 0xe45f: "I", 0xe460: "好", 0xe461: "机", 0xe462: "U", 0xe463: "民",
  0xe464: "写", 0xe465: "把", 0xe466: "万", 0xe467: "同", 0xe468: "水", 0xe469: "新", 0xe46a: "没",
  0xe46b: "书", 0xe46c: "电", 0xe46d: "吃", 0xe46e: "像", 0xe46f: "斯", 0xe470: "5", 0xe471: "为",
  0xe472: "y", 0xe473: "白", 0xe474: "几", 0xe475: "日", 0xe476: "教", 0xe477: "看", 0xe478: "但",
  0xe479: "第", 0xe47a: "加", 0xe47b: "候", 0xe47c: "作", 0xe47d: "上", 0xe47e: "拉", 0xe47f: "住",
  0xe480: "有", 0xe481: "法", 0xe482: "r", 0xe483: "事", 0xe484: "应", 0xe485: "位", 0xe486: "利",
  0xe487: "你", 0xe488: "声", 0xe489: "身", 0xe48a: "国", 0xe48b: "问", 0xe48c: "马", 0xe48d: "女",
  0xe48e: "他", 0xe48f: "Y", 0xe490: "比", 0xe491: "父", 0xe492: "x", 0xe493: "A", 0xe494: "H",
  0xe495: "N", 0xe496: "s", 0xe497: "X", 0xe498: "边", 0xe499: "美", 0xe49a: "对", 0xe49b: "所",
  0xe49c: "金", 0xe49d: "活", 0xe49e: "回", 0xe49f: "意", 0xe4a0: "到", 0xe4a1: "z", 0xe4a2: "从",
  0xe4a3: "j", 0xe4a4: "知", 0xe4a5: "又", 0xe4a6: "内", 0xe4a7: "因", 0xe4a8: "点", 0xe4a9: "Q",
  0xe4aa: "三", 0xe4ab: "定", 0xe4ac: "8", 0xe4ad: "R", 0xe4ae: "b", 0xe4af: "正", 0xe4b0: "或",
  0xe4b1: "夫", 0xe4b2: "向", 0xe4b3: "德", 0xe4b4: "听", 0xe4b5: "更", 0xe4b7: "得", 0xe4b8: "告",
  0xe4b9: "并", 0xe4ba: "本", 0xe4bb: "q", 0xe4bc: "过", 0xe4bd: "记", 0xe4be: "L", 0xe4bf: "让",
  0xe4c0: "打", 0xe4c1: "f", 0xe4c2: "人", 0xe4c3: "就", 0xe4c4: "者", 0xe4c5: "去", 0xe4c6: "原",
  0xe4c7: "满", 0xe4c8: "体", 0xe4c9: "做", 0xe4ca: "经", 0xe4cb: "K", 0xe4cc: "走", 0xe4cd: "如",
  0xe4ce: "孩", 0xe4cf: "c", 0xe4d0: "G", 0xe4d1: "给", 0xe4d2: "使", 0xe4d3: "物", 0xe4d5: "最",
  0xe4d6: "笑", 0xe4d7: "部", 0xe4d9: "员", 0xe4da: "等", 0xe4db: "受", 0xe4dc: "k", 0xe4dd: "行",
  0xe4de: "一", 0xe4df: "条", 0xe4e0: "果", 0xe4e1: "动", 0xe4e2: "光", 0xe4e3: "门", 0xe4e4: "头",
  0xe4e5: "见", 0xe4e6: "往", 0xe4e7: "自", 0xe4e8: "解", 0xe4e9: "成", 0xe4ea: "处", 0xe4eb: "天",
  0xe4ec: "能", 0xe4ed: "于", 0xe4ee: "名", 0xe4ef: "其", 0xe4f0: "发", 0xe4f1: "总", 0xe4f2: "母",
  0xe4f3: "的", 0xe4f4: "死", 0xe4f5: "手", 0xe4f6: "入", 0xe4f7: "路", 0xe4f8: "进", 0xe4f9: "心",
  0xe4fa: "来", 0xe4fb: "h", 0xe4fc: "时", 0xe4fd: "力", 0xe4fe: "多", 0xe4ff: "开", 0xe500: "已",
  0xe501: "许", 0xe502: "d", 0xe503: "至", 0xe504: "由", 0xe505: "很", 0xe506: "界", 0xe507: "n",
  0xe508: "小", 0xe509: "与", 0xe50a: "Z", 0xe50b: "想", 0xe50c: "代", 0xe50d: "么", 0xe50e: "分",
  0xe50f: "生", 0xe510: "口", 0xe511: "再", 0xe512: "妈", 0xe513: "望", 0xe514: "次", 0xe515: "西",
  0xe516: "风", 0xe517: "种", 0xe518: "带", 0xe519: "J", 0xe51b: "实", 0xe51c: "情", 0xe51d: "才",
  0xe51e: "这", 0xe520: "E", 0xe521: "我", 0xe522: "神", 0xe523: "格", 0xe524: "长", 0xe525: "觉",
  0xe526: "间", 0xe527: "年", 0xe528: "眼", 0xe529: "无", 0xe52a: "不", 0xe52b: "亲", 0xe52c: "关",
  0xe52d: "结", 0xe52e: "0", 0xe52f: "友", 0xe530: "信", 0xe531: "下", 0xe532: "却", 0xe533: "重",
  0xe534: "己", 0xe535: "老", 0xe536: "2", 0xe537: "音", 0xe538: "字", 0xe539: "m", 0xe53a: "呢",
  0xe53b: "明", 0xe53c: "之", 0xe53d: "前", 0xe53e: "高", 0xe53f: "P", 0xe540: "B", 0xe541: "目",
  0xe542: "太", 0xe543: "e", 0xe544: "9", 0xe545: "起", 0xe546: "棱", 0xe547: "她", 0xe548: "也",
  0xe549: "W", 0xe54a: "用", 0xe54b: "方", 0xe54c: "子", 0xe54d: "英", 0xe54e: "每", 0xe54f: "理",
  0xe550: "便", 0xe551: "四", 0xe552: "数", 0xe553: "期", 0xe554: "中", 0xe555: "C", 0xe556: "外",
  0xe557: "样", 0xe558: "a", 0xe559: "海", 0xe55a: "们", 0xe55b: "任",
};

export function decodeFanqieText(raw: string): string {
  if (!raw) return "";
  let out = "";
  for (const ch of raw) {
    const cp = ch.codePointAt(0) ?? 0;
    out += FANQIE_DC02_MAP[cp] ?? ch;
  }
  return out;
}

const TAG_SYNONYMS: Record<string, string[]> = {
  纯爱: ["纯爱", "双男主", "耽美", "BL"],
  耽美: ["纯爱", "双男主", "耽美", "BL"],
  bl: ["纯爱", "双男主", "耽美", "BL"],
  双男主: ["双男主", "纯爱", "耽美"],
  百合: ["双女主", "百合", "GL"],
  gl: ["双女主", "百合", "GL"],
  双女主: ["双女主", "百合", "GL"],
  无cp: ["无CP", "无女主"],
  甜宠: ["甜宠", "青春甜宠", "互宠"],
  悬疑: ["悬疑", "悬疑脑洞", "悬疑灵异", "推理"],
  无限流: ["无限流", "惊悚游戏", "规则怪谈", "副本"],
  克苏鲁: ["克苏鲁", "悬疑灵异", "规则怪谈"],
  赛博朋克: ["赛博朋克", "科幻末世", "黑科技"],
  快穿: ["快穿", "穿书", "系统"],
  古言: ["古代言情", "古言脑洞", "古风世情"],
  现言: ["现代言情", "现言脑洞", "豪门总裁"],
  玄幻: ["东方玄幻", "传统玄幻", "玄幻脑洞"],
  仙侠: ["东方仙侠", "奇幻仙侠", "剑修"],
  同人: ["同人", "动漫衍生", "男频衍生", "女频衍生"],
  轻小说: ["轻小说", "二次元", "动漫衍生"],
};

const MANGADEX_TAG_IDS: Record<string, string> = {
  纯爱: "5920b825-4181-4a17-beeb-9918b0ff7a30",
  耽美: "5920b825-4181-4a17-beeb-9918b0ff7a30",
  双男主: "5920b825-4181-4a17-beeb-9918b0ff7a30",
  bl: "5920b825-4181-4a17-beeb-9918b0ff7a30",
  百合: "a3c67850-4684-404e-9b7f-c69850ee5da6",
  双女主: "a3c67850-4684-404e-9b7f-c69850ee5da6",
  gl: "a3c67850-4684-404e-9b7f-c69850ee5da6",
  恋爱: "423e2eae-a7a2-4a8b-ac03-a8351462d71d",
  言情: "423e2eae-a7a2-4a8b-ac03-a8351462d71d",
  甜宠: "423e2eae-a7a2-4a8b-ac03-a8351462d71d",
  热血: "391b0423-d847-456f-aff0-8b0cfc03066b",
  奇幻: "cdc58593-87dd-415e-bbc0-2ec27bf404cc",
  玄幻: "cdc58593-87dd-415e-bbc0-2ec27bf404cc",
  异世界: "ace04997-f6bd-436e-b261-779182193d3d",
  悬疑: "ee968100-4191-4968-93d3-f82d72be7e46",
  恐怖: "cdad7e68-1419-41dd-bdce-27753074a640",
  搞笑: "4d32cc48-9f00-4cca-9b5a-a839f0764984",
  日常: "e5301a23-ebd9-49dd-a0cb-2add944c7fe9",
  科幻: "256c8bd9-4904-4360-bf4f-508a76d67183",
  武侠: "acc803a4-c95a-4c22-86fc-eb6b582d82a2",
};

const DEFAULT_FANQIE_CATEGORIES: Record<string, number> = {
  纯爱: 1012, 双男主: 275, 双女主: 704, 无CP: 392, 甜宠: 96, 青春甜宠: 749,
  现代言情: 3, 现言脑洞: 267, 古代言情: 5, 古言脑洞: 253, 古风世情: 1139,
  宫斗宅斗: 246, 豪门总裁: 748, 快穿: 24, 穿书: 382, 重生: 36, 穿越: 37,
  系统: 19, 无限流: 70, 规则怪谈: 851, 惊悚游戏: 537, 克苏鲁: 705, 悬疑: 10,
  悬疑脑洞: 539, 悬疑灵异: 751, 女频悬疑: 747, 科幻末世: 8, 赛博朋克: 873,
  传统玄幻: 258, 玄幻脑洞: 257, 东方仙侠: 1140, 西方奇幻: 1141, 都市日常: 261,
  都市脑洞: 262, 都市高武: 1014, 历史古代: 273, 历史脑洞: 272, 种田: 23,
  年代: 79, 动漫衍生: 718, 同人: 538, 强强: 478, HE: 484, "1v1": 834,
  双洁: 702, 虐文: 95, 追妻火葬场: 616, 破镜重圆: 475, 病娇: 380, 相互救赎: 860,
};

let fanqieCategoryMap: Map<string, number> | null = null;

async function getFanqieCategoryMap(): Promise<Map<string, number>> {
  if (fanqieCategoryMap) return fanqieCategoryMap;
  const map = new Map<string, number>();
  for (const [k, v] of Object.entries(DEFAULT_FANQIE_CATEGORIES)) {
    map.set(k, v);
    map.set(k.toLowerCase(), v);
  }
  try {
    const resp = await fetch("https://fanqienovel.com/api/author/book/category_list/v0/", {
      headers: { "User-Agent": DESKTOP_UA },
      signal: AbortSignal.timeout(10_000),
    });
    if (resp.ok) {
      const json = (await resp.json()) as { data?: Array<{ category_id: number; name: string }> };
      for (const item of json.data ?? []) {
        if (item.name && Number.isFinite(item.category_id)) {
          map.set(item.name.trim(), item.category_id);
          map.set(item.name.trim().toLowerCase(), item.category_id);
        }
      }
      fanqieCategoryMap = map;
    }
  } catch {
    // use fallback table
  }
  return map;
}

export interface DiscoveredBook {
  title: string;
  author: string;
  platform: string;
  mediaType: "novel" | "comic" | "ebook";
  tags: string[];
  status: string;
  wordCount: string;
  rating: string;
  summary: string;
  url: string;
  fanqieBookId?: string;
  coverUrl?: string;
  crawlHint: string;
}

export interface FanqieBookDetail {
  bookId: string;
  title: string;
  author: string;
  status: string;
  wordCount: string;
  tags: string[];
  description: string;
  pageUrl: string;
  chapters: Array<{ index: number; itemId: string; title: string; url: string }>;
}

export interface FanqieChapterPlaintext {
  itemId: string;
  title: string;
  content: string;
  wordCount: number;
  isTruncatedPreview: boolean;
}

export function extractFanqieBookId(input: string): string {
  const s = (input ?? "").trim();
  if (/^\d{10,25}$/.test(s)) return s;
  const m = s.match(/\/page\/(\d{10,25})/) ?? s.match(/book_id=(\d{10,25})/);
  return m?.[1] ?? "";
}

export async function fetchFanqieBookDetail(bookIdOrUrl: string): Promise<FanqieBookDetail> {
  const bookId = extractFanqieBookId(bookIdOrUrl);
  if (!bookId) throw new Error(`无效番茄 book_id: ${bookIdOrUrl}`);

  const pageUrl = `https://fanqienovel.com/page/${bookId}`;
  const resp = await fetch(pageUrl, {
    headers: { "User-Agent": DESKTOP_UA, "Accept-Language": "zh-CN,zh;q=0.9" },
    signal: AbortSignal.timeout(15_000),
  });
  if (!resp.ok) throw new Error(`番茄书籍页抓取失败 HTTP ${resp.status}`);
  const html = await resp.text();
  const $ = cheerio.load(html);

  const title = ($("h1, .info-name h1").first().text().trim() || $("title").text().split("_")[0]).trim();
  const author = $(".author-name-text, .info-author .author-name").first().text().trim() || "佚名";
  const labels = $(".info-label span, .info-label-yellow, .info-label-grey")
    .map((_, el) => $(el).text().trim())
    .get()
    .filter((t) => t.length >= 1 && t.length <= 16);
  const uniqueLabels = [...new Set(labels)];
  const status = uniqueLabels.find((t) => t.includes("完结") || t.includes("连载")) ?? "";
  const tags = uniqueLabels.filter((t) => t !== status);
  const wordNum = $(".info-count-word .detail").first().text().trim();
  const wordUnit = $(".info-count-word .text").first().text().trim();
  const wordCount = wordNum ? `${wordNum}${wordUnit}` : "";
  const description = $(".page-abstract-content p, .page-abstract-content").first().text().trim();

  const chapters: Array<{ index: number; itemId: string; title: string; url: string }> = [];
  const seen = new Set<string>();
  const dirAnchors = $(".chapter-item a[href*='/reader/'], .page-directory-content a[href*='/reader/']");
  const anchors = dirAnchors.length ? dirAnchors : $("a[href*='/reader/']");
  anchors.each((_, el) => {
    const href = $(el).attr("href") ?? "";
    const m = href.match(/\/reader\/(\d{10,25})/);
    const chTitle = $(el).text().trim();
    if (!m?.[1] || !chTitle || seen.has(m[1])) return;
    seen.add(m[1]);
    chapters.push({
      index: chapters.length,
      itemId: m[1],
      title: chTitle,
      url: `https://fanqienovel.com/reader/${m[1]}`,
    });
  });

  return { bookId, title, author, status, wordCount, tags, description, pageUrl, chapters };
}

export async function fetchFanqieChapterPlaintext(
  itemId: string,
  titleHint = ""
): Promise<FanqieChapterPlaintext> {
  const cleanItem = itemId.replace(/\D/g, "");
  if (!cleanItem) throw new Error(`无效番茄 itemId: ${itemId}`);
  const url = `https://fanqienovel.com/reader/${cleanItem}`;
  const resp = await fetch(url, {
    headers: {
      "User-Agent": DESKTOP_UA,
      "Accept-Language": "zh-CN,zh;q=0.9",
      Referer: "https://fanqienovel.com/",
    },
    signal: AbortSignal.timeout(15_000),
  });
  if (!resp.ok) throw new Error(`番茄章节页抓取失败 HTTP ${resp.status}`);
  const html = await resp.text();
  const $ = cheerio.load(html);

  const rawTitle = $(".muye-reader-box h1, h1.muye-reader-title, h1").first().text().trim();
  const title = decodeFanqieText(rawTitle) || titleHint || `章节 ${cleanItem}`;

  const root = $(".muye-reader-content, .reader-content, article").first();
  const pNodes = root.length ? root.find("p") : $("p");
  const lines: string[] = [];
  pNodes.each((_, el) => {
    let line = decodeFanqieText($(el).text().trim());
    if (line.includes("本章字数：") && line.includes("更新时间：")) {
      line = line.replace(/^.*?更新时间：[0-9\-:\s]+/, "").trim();
    }
    if (!line || line.includes("下载番茄小说APP") || line.includes("打开番茄小说APP")) return;
    lines.push(line);
  });

  const content = lines.join("\n\n").trim();
  const wordCount = content.replace(/\s+/g, "").length;
  const hasAppWall =
    html.includes("打开番茄小说") || html.includes("下载番茄小说") || html.includes("前往APP阅读");
  const isTruncatedPreview = wordCount < 380 && (hasAppWall || (wordCount >= 50 && wordCount <= 320));

  return { itemId: cleanItem, title, content, wordCount, isTruncatedPreview };
}

async function discoverFanqieByTags(
  tags: string[],
  status: string,
  sort: string,
  page: number,
  limit: number
): Promise<{ items: DiscoveredBook[]; matched: string[] }> {
  const catMap = await getFanqieCategoryMap();
  const catPairs: Array<[string, number]> = [];
  const seenIds = new Set<number>();

  for (const raw of tags) {
    const expanded = [raw.trim(), ...(TAG_SYNONYMS[raw.trim().toLowerCase()] ?? [])];
    for (const c of expanded) {
      const id = catMap.get(c) ?? catMap.get(c.toLowerCase());
      if (id !== undefined && !seenIds.has(id)) {
        seenIds.add(id);
        catPairs.push([c, id]);
      }
    }
    if (catPairs.length === 0) {
      for (const [k, id] of catMap.entries()) {
        if (k.includes(raw.trim()) && !seenIds.has(id)) {
          seenIds.add(id);
          catPairs.push([k, id]);
          if (catPairs.length >= 2) break;
        }
      }
    }
  }
  if (!catPairs.length) return { items: [], matched: [] };

  const creationStatus = status === "finished" ? 0 : status === "ongoing" ? 1 : -1;
  const sortCode = sort === "new" ? 1 : 0;
  const pageIdx = Math.max(0, page - 1);
  const bookIds: string[] = [];
  const seenBook = new Set<string>();
  const matched: string[] = [];

  for (const [name, id] of catPairs.slice(0, 2)) {
    matched.push(`番茄:${name}(#${id})`);
    try {
      const url = `https://fanqienovel.com/api/author/library/book_list/v0/?page_count=${Math.max(6, limit)}&page_index=${pageIdx}&gender=-1&category_id=${id}&creation_status=${creationStatus}&word_count=-1&book_type=-1&sort=${sortCode}`;
      const resp = await fetch(url, { headers: { "User-Agent": DESKTOP_UA }, signal: AbortSignal.timeout(12_000) });
      if (!resp.ok) continue;
      const j = (await resp.json()) as { data?: { book_list?: Array<{ book_id?: string }> } };
      for (const b of j.data?.book_list ?? []) {
        if (b.book_id && !seenBook.has(b.book_id)) {
          seenBook.add(b.book_id);
          bookIds.push(b.book_id);
        }
      }
    } catch {
      // continue
    }
    if (bookIds.length >= limit) break;
  }

  // Hydrate gently in batches of 2 to avoid Fanqie burst throttling
  const items: DiscoveredBook[] = [];
  const targetIds = bookIds.slice(0, limit);
  for (let i = 0; i < targetIds.length; i += 2) {
    const batch = targetIds.slice(i, i + 2);
    const settled = await Promise.allSettled(batch.map((bid) => fetchFanqieBookDetail(bid)));
    for (const s of settled) {
      if (s.status !== "fulfilled") continue;
      const d = s.value;
      items.push({
        title: d.title,
        author: d.author,
        platform: "番茄小说",
        mediaType: "novel",
        tags: [...new Set([...d.tags, ...tags])].slice(0, 6),
        status: d.status,
        wordCount: d.wordCount || `${d.chapters.length}章`,
        rating: "",
        summary: d.description.slice(0, 160),
        url: d.pageUrl,
        fanqieBookId: d.bookId,
        crawlHint: `可直接调用 crawl_fanqie_novel(bookId="${d.bookId}") 离线字体解码抓取正文`,
      });
    }
  }
  return { items, matched };
}

async function discoverJjwxcByTags(
  tags: string[],
  status: string,
  page: number,
  limit: number
): Promise<{ items: DiscoveredBook[]; matched: string }> {
  const joined = tags.join(" ").toLowerCase();
  const xx =
    joined.includes("纯爱") || joined.includes("耽美") || joined.includes("双男主") || joined.includes("bl")
      ? 2
      : joined.includes("百合") || joined.includes("双女主") || joined.includes("gl")
        ? 3
        : joined.includes("无cp")
          ? 4
          : joined.includes("言情") || joined.includes("古言") || joined.includes("现言") || joined.includes("甜宠")
            ? 1
            : 0;
  const sd =
    joined.includes("古代") || joined.includes("古言") || joined.includes("古风")
      ? 2
      : joined.includes("现代") || joined.includes("现言") || joined.includes("都市") || joined.includes("校园")
        ? 1
        : joined.includes("架空") || joined.includes("玄幻") || joined.includes("仙侠")
          ? 3
          : joined.includes("未来") || joined.includes("科幻") || joined.includes("星际")
            ? 4
            : 0;
  const lx =
    joined.includes("悬疑") || joined.includes("无限流") || joined.includes("推理")
      ? 14
      : joined.includes("奇幻") || joined.includes("玄幻")
        ? 4
        : joined.includes("仙侠")
          ? 5
          : joined.includes("科幻")
            ? 8
            : joined.includes("游戏") || joined.includes("电竞")
              ? 6
              : 0;

  if (!xx && !sd && !lx) return { items: [], matched: "" };

  const jdPart = status === "finished" ? "&jd=2" : status === "ongoing" ? "&jd=1" : "";
  const url = `https://www.jjwxc.net/bookbase.php?fw=0&ycx=0&xx=${xx}&mainview=0&sd=${sd}&lx=${lx}&fg=0&bq=-1${jdPart}&page=${Math.max(1, page)}&submit=%E6%9F%A5%E8%AF%A2`;
  const resp = await fetch(url, {
    headers: { "User-Agent": DESKTOP_UA, "Accept-Language": "zh-CN,zh;q=0.9" },
    signal: AbortSignal.timeout(12_000),
  });
  if (!resp.ok) return { items: [], matched: "" };
  const buf = Buffer.from(await resp.arrayBuffer());
  const html = iconv.decode(buf, "gb18030");
  const $ = cheerio.load(html);
  const items: DiscoveredBook[] = [];

  $("table.cytable tr").each((_, tr) => {
    if (items.length >= limit) return;
    const link = $(tr).find("a[href*='onebook.php?novelid=']").first();
    if (!link.length) return;
    const tds = $(tr).children("td");
    if (tds.length < 6) return;
    const author = $(tds[0]).text().trim();
    const title = link.text().trim();
    const href = link.attr("href") ?? "";
    const bookUrl = href.startsWith("http") ? href : `https://www.jjwxc.net/${href.replace(/^\/+/, "")}`;
    const typeStr = $(tds[2]).text().trim();
    const prog = $(tds[3]).text().trim();
    const wordsRaw = $(tds[4]).text().trim();
    const wordCount = /^\d+$/.test(wordsRaw) ? `${Math.round(Number(wordsRaw) / 10000)}万字` : wordsRaw;
    if (!title) return;
    items.push({
      title,
      author,
      platform: "晋江文学城",
      mediaType: "novel",
      tags: typeStr.split("-").filter((x) => x && x !== "原创"),
      status: prog,
      wordCount,
      rating: "",
      summary: `类型：${typeStr}`,
      url: bookUrl,
      crawlHint: `建议用镜像站搜《${title}》(${author}) 获取完整免费正文或 TXT 直链`,
    });
  });

  const label = xx === 2 ? "纯爱" : xx === 3 ? "百合" : xx === 4 ? "无CP" : xx === 1 ? "言情" : "综合";
  return { items, matched: `晋江:${label}` };
}

async function discoverBangumiByTags(
  tags: string[],
  mediaType: string,
  sort: string,
  page: number,
  limit: number
): Promise<DiscoveredBook[]> {
  const queryTags = [...tags];
  if (mediaType === "comic" && !queryTags.some((t) => t.includes("漫画"))) {
    queryTags.push("漫画");
  }
  const resp = await fetch(
    `https://api.bgm.tv/v0/search/subjects?limit=${limit}&offset=${Math.max(0, page - 1) * limit}`,
    {
      method: "POST",
      headers: {
        "User-Agent": "MewCPBookEngine/2.0 (https://github.com/xswlss/tts-)",
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        filter: { type: [1], tag: queryTags.slice(0, 3) },
        sort: sort === "rating" ? "rank" : "heat",
      }),
      signal: AbortSignal.timeout(12_000),
    }
  );
  if (!resp.ok) return [];
  const j = (await resp.json()) as { data?: any[] };
  const items: DiscoveredBook[] = [];
  for (const o of j.data ?? []) {
    const title = String(o.name_cn || o.name || "").trim();
    if (!title) continue;
    const plat = String(o.platform || "");
    const isComic = plat.includes("漫画");
    if (mediaType === "novel" && isComic) continue;
    if (mediaType === "comic" && !isComic && plat.includes("小说")) continue;
    items.push({
      title,
      author: plat || "书籍",
      platform: "Bangumi",
      mediaType: isComic ? "comic" : "novel",
      tags: (o.tags ?? []).slice(0, 6).map((t: any) => String(t.name ?? "")).filter(Boolean),
      status: "",
      wordCount: "",
      rating: o.rating?.score ? `${Number(o.rating.score).toFixed(1)}分` : "",
      summary: String(o.summary ?? "").slice(0, 160),
      url: `https://bgm.tv/subject/${o.id}`,
      coverUrl: o.images?.common ?? "",
      crawlHint: isComic ? "漫画条目，可检索中文漫画镜像" : `可用全网换源搜《${title}》获取镜像正文或TXT`,
    });
  }
  return items;
}

async function discoverMangaDexByTags(tags: string[], page: number, limit: number): Promise<DiscoveredBook[]> {
  const uuids = [...new Set(tags.map((t) => MANGADEX_TAG_IDS[t.trim().toLowerCase()] ?? MANGADEX_TAG_IDS[t.trim()]).filter(Boolean))];
  const qs = new URLSearchParams();
  qs.set("limit", String(Math.min(20, Math.max(1, limit))));
  qs.set("offset", String(Math.max(0, page - 1) * limit));
  qs.append("availableTranslatedLanguage[]", "zh");
  qs.append("availableTranslatedLanguage[]", "zh-hk");
  qs.set("order[followedCount]", "desc");
  for (const id of uuids) qs.append("includedTags[]", id);

  const resp = await fetch(`https://api.mangadex.org/manga?${qs.toString()}`, {
    headers: { "User-Agent": "MewCPBookEngine/2.0" },
    signal: AbortSignal.timeout(12_000),
  });
  if (!resp.ok) return [];
  const j = (await resp.json()) as { data?: any[] };
  return (j.data ?? []).map((o) => {
    const attr = o.attributes ?? {};
    const altZh = (attr.altTitles ?? []).find((a: any) => a.zh || a["zh-hk"]);
    const fallback = Object.values(attr.title ?? {})[0] ?? "";
    const title = String(altZh?.zh || altZh?.["zh-hk"] || fallback || "").trim();
    return {
      title,
      author: "MangaDex",
      platform: "MangaDex",
      mediaType: "comic" as const,
      tags: (attr.tags ?? []).slice(0, 6).map((t: any) => String(t.attributes?.name?.en ?? "")).filter(Boolean),
      status: attr.status === "completed" ? "完结" : attr.status === "ongoing" ? "连载" : "",
      wordCount: "",
      rating: "",
      summary: String(attr.description?.zh || attr.description?.en || "").slice(0, 160),
      url: `https://mangadex.org/title/${o.id}`,
      crawlHint: "支持中文汉化章节",
    };
  }).filter((x) => x.title);
}

export async function discoverBooksByTags(params: {
  tags: string[];
  mediaType?: "all" | "novel" | "comic" | "ebook";
  status?: "all" | "finished" | "ongoing";
  sort?: "hot" | "rating" | "new";
  page?: number;
  limit?: number;
}) {
  const cleanTags = params.tags.map((t) => t.trim()).filter(Boolean);
  if (!cleanTags.length) throw new Error("请至少提供一个标签，例如 ['纯爱']");
  const mediaType = params.mediaType ?? "all";
  const status = params.status ?? "all";
  const sort = params.sort ?? "hot";
  const page = Math.max(1, params.page ?? 1);
  const limit = Math.min(25, Math.max(3, params.limit ?? 15));

  const tasks: Array<Promise<{ source: string; items: DiscoveredBook[]; matched?: string[] }>> = [];
  if (mediaType === "all" || mediaType === "novel") {
    tasks.push(
      discoverFanqieByTags(cleanTags, status, sort, page, Math.min(10, Math.ceil(limit / 2)))
        .then((r) => ({ source: "番茄官方标签库", items: r.items, matched: r.matched }))
        .catch(() => ({ source: "番茄官方标签库", items: [] }))
    );
    tasks.push(
      discoverJjwxcByTags(cleanTags, status, page, Math.min(10, Math.ceil(limit / 2)))
        .then((r) => ({ source: "晋江官方书库", items: r.items, matched: r.matched ? [r.matched] : [] }))
        .catch(() => ({ source: "晋江官方书库", items: [] }))
    );
  }
  if (mediaType === "all" || mediaType === "novel" || mediaType === "comic") {
    tasks.push(
      discoverBangumiByTags(cleanTags, mediaType, sort, page, 8)
        .then((items) => ({ source: "Bangumi真实标签库", items }))
        .catch(() => ({ source: "Bangumi真实标签库", items: [] }))
    );
  }
  if (mediaType === "all" || mediaType === "comic") {
    tasks.push(
      discoverMangaDexByTags(cleanTags, page, mediaType === "comic" ? limit : 6)
        .then((items) => ({ source: "MangaDex漫画库", items }))
        .catch(() => ({ source: "MangaDex漫画库", items: [] }))
    );
  }

  const results = await Promise.all(tasks);
  const sourceStats: Record<string, number> = {};
  const matchedPlatformTags: string[] = [];
  const buckets: DiscoveredBook[][] = [];
  for (const r of results) {
    if (r.items.length) {
      sourceStats[r.source] = r.items.length;
      buckets.push(r.items);
    }
    if (r.matched?.length) matchedPlatformTags.push(...r.matched);
  }

  // Round-robin interleave across platforms for diverse tag discovery
  const merged: DiscoveredBook[] = [];
  const seen = new Set<string>();
  let idx = 0;
  while (merged.length < limit) {
    let added = false;
    for (const b of buckets) {
      if (idx < b.length) {
        const item = b[idx];
        const key = `${item.title.toLowerCase()}|${item.mediaType}`;
        if (!seen.has(key)) {
          seen.add(key);
          merged.push(item);
        }
        added = true;
      }
    }
    if (!added) break;
    idx++;
  }

  return {
    ok: true,
    queryTags: cleanTags,
    mediaType,
    statusFilter: status,
    matchedPlatformTags: [...new Set(matchedPlatformTags)],
    sourceStats,
    count: merged.slice(0, limit).length,
    books: merged.slice(0, limit),
  };
}

export async function fetchFanqieChaptersMobile(
  bookId: string,
  items: Array<{ itemId: string; title?: string }>,
  dataDir?: string
): Promise<{
  chapters: Array<{
    itemId: string;
    title: string;
    content: string;
    wordCount: number;
    source: string;
    isTruncatedPreview: boolean;
  }>;
  mobileApiChapters: number;
  webFallbackChapters: number;
  device: ReturnType<FanqieMobileClient["getDeviceSummary"]>;
}> {
  const mobile = getFanqieMobileClient(dataDir);
  let batchMap = new Map<string, MobileChapterResult>();
  try {
    batchMap = await mobile.fetchChaptersBatch(bookId, items);
  } catch (err) {
    console.warn("[FanqieMobile] batch_full failed, will retry per-chapter / web fallback:", err);
  }

  const out: Array<{
    itemId: string;
    title: string;
    content: string;
    wordCount: number;
    source: string;
    isTruncatedPreview: boolean;
  }> = [];
  let mobileApiChapters = 0;
  let webFallbackChapters = 0;

  for (const it of items) {
    const cleanId = it.itemId.replace(/\D/g, "");
    const hit = batchMap.get(cleanId);
    if (hit && hit.wordCount >= 30) {
      out.push({
        itemId: cleanId,
        title: hit.title,
        content: hit.content,
        wordCount: hit.wordCount,
        source: hit.source,
        isTruncatedPreview: false,
      });
      mobileApiChapters++;
      continue;
    }

    // Retry single chapter via native mobile /reader/full/v before web fallback
    try {
      const single = await mobile.fetchChapter(cleanId, it.title ?? "");
      out.push({
        itemId: cleanId,
        title: single.title,
        content: single.content,
        wordCount: single.wordCount,
        source: single.source,
        isTruncatedPreview: false,
      });
      mobileApiChapters++;
      continue;
    } catch {
      // fallback to web dc02 font decode
    }

    try {
      const webRes = await fetchFanqieChapterPlaintext(cleanId, it.title ?? "");
      if (webRes.wordCount >= 30) {
        out.push({
          itemId: cleanId,
          title: webRes.title,
          content: webRes.content,
          wordCount: webRes.wordCount,
          source: "fanqie_web_font_decode",
          isTruncatedPreview: webRes.isTruncatedPreview,
        });
        webFallbackChapters++;
      }
    } catch {
      // skip
    }
  }

  return {
    chapters: out,
    mobileApiChapters,
    webFallbackChapters,
    device: mobile.getDeviceSummary(),
  };
}

export async function crawlFanqieBookToServer(
  store: JsonStore,
  scanner: LocalLibraryScanner,
  cloudStorage: CloudStorageManager,
  params: {
    bookId: string;
    startChapter?: number;
    maxChapters?: number;
    category?: string;
    mode?: "create" | "append" | "replace";
    dataDir?: string;
  }
) {
  const detail = await fetchFanqieBookDetail(params.bookId);
  const start = Math.max(0, params.startChapter ?? 0);
  const maxChapters = Math.min(500, Math.max(1, params.maxChapters ?? 50));
  const slice = detail.chapters.slice(start, start + maxChapters);
  if (!slice.length) {
    throw new Error(`startChapter=${start} 超出番茄总章数 (${detail.chapters.length})`);
  }

  const fetched = await fetchFanqieChaptersMobile(
    detail.bookId,
    slice.map((c) => ({ itemId: c.itemId, title: c.title })),
    params.dataDir
  );

  const chaptersOut = fetched.chapters.map((c) => ({ title: c.title, content: c.content }));
  const truncatedCount = fetched.chapters.filter((c) => c.isTruncatedPreview).length;

  if (!chaptersOut.length) {
    throw new Error("未能从番茄抓到有效正文内容");
  }

  const pushed = await pushBookText(
    store,
    scanner,
    {
      bookId: `fanqie_${detail.bookId}`,
      mode: params.mode ?? (start > 0 ? "append" : "replace"),
      title: detail.title,
      author: detail.author,
      description: detail.description || `番茄原生协议官方全本直抓，共 ${detail.chapters.length} 章目录`,
      category: params.category || "番茄直抓",
      aiTags: detail.tags.slice(0, 5),
      chapters: chaptersOut,
    },
    cloudStorage
  );

  return {
    ok: true,
    bookId: pushed.book.id,
    fanqieBookId: detail.bookId,
    title: detail.title,
    author: detail.author,
    tags: detail.tags,
    chaptersCrawled: chaptersOut.length,
    mobileApiDecodedChapters: fetched.mobileApiChapters,
    webFallbackChapters: fetched.webFallbackChapters,
    truncatedPreviewChapters: truncatedCount,
    totalCatalogChapters: detail.chapters.length,
    hasMoreChapters: start + slice.length < detail.chapters.length,
    nextStartChapter: start + slice.length < detail.chapters.length ? start + slice.length : null,
    totalWordCount: pushed.book.totalWordCount,
    cloudUploaded: pushed.cloudUploaded,
  };
}
