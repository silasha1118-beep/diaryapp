/**
 * Memorial social space v1 — guest phone lookup + memorial chat (server AI).
 *
 * Guests discover an author by phone when memorialStatus is "cooling" or "active"
 * (cancelled / "none" → not found). Diary entries are read Admin-side for prompt
 * grounding and NEVER returned to clients.
 * Visitor threads + memorial memory live under memorialSpaces/{authorUid}/…
 *
 * Secrets (production):
 *   firebase functions:secrets:set XAI_API_KEY
 * Emulator: set XAI_API_KEY or DIARY_AI_API_KEY in functions/.env
 */
import "./globalOptions";

import * as admin from "firebase-admin";
import { FieldValue, Timestamp } from "firebase-admin/firestore";
import { defineSecret } from "firebase-functions/params";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { randomUUID } from "crypto";

import { FUNCTIONS_REGION } from "./globalOptions";
import {
  asciiDigitsOnly,
  canonicalizeE164,
  readPhoneIndex,
} from "./phoneIdentity";

export const xaiApiKeySecret = defineSecret("XAI_API_KEY");

const SPACES = "memorialSpaces";
/**
 * Dedicated thread for the living author's own memorial-space chat (not a guest).
 * Must NOT match Firestore's reserved document-id pattern `__.*__` (e.g. `__author__`
 * is rejected → unhandled Admin SDK error → callable `internal` / empty message).
 */
export const AUTHOR_THREAD_ID = "author-self";
const MAX_DIARY_EXCERPTS = 8;
const MAX_ENTRY_BODY_CHARS = 600;
const MAX_MEMORY_NOTES = 40;
const MAX_CONVERSATION_TURNS = 8;
const MAX_MESSAGE_CHARS = 2000;
const DEFAULT_MODEL = "grok-4.7";
const DEFAULT_BASE_URL = "https://api.x.ai";

type MemorialStatus = "none" | "cooling" | "active";
type MemorialRole = "visitor" | "memorial";

export type MemorialChatMessageDTO = {
  id: string;
  role: MemorialRole;
  text: string;
  createdAtMs: number;
};

function assertSignedIn(uid: string | undefined): string {
  if (!uid) {
    throw new HttpsError("unauthenticated", "Sign in required for memorial chat");
  }
  return uid;
}

function readStatus(data: Record<string, unknown> | undefined): MemorialStatus {
  const raw = data?.memorialStatus;
  if (raw === "cooling" || raw === "active" || raw === "none") return raw;
  return "none";
}

/** Guest discovery + chat: cooling and active only; none (cancelled) is hidden. */
export function isDiscoverableMemorialStatus(
  status: MemorialStatus,
): status is "cooling" | "active" {
  return status === "cooling" || status === "active";
}

function assertNonEmptyText(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "text is required");
  }
  const text = raw.trim();
  if (!text) {
    throw new HttpsError("invalid-argument", "text is required");
  }
  if (text.length > MAX_MESSAGE_CHARS) {
    throw new HttpsError(
      "invalid-argument",
      `text exceeds ${MAX_MESSAGE_CHARS} characters`,
    );
  }
  return text;
}

function assertAuthorUid(raw: unknown): string {
  if (typeof raw !== "string" || !raw.trim()) {
    throw new HttpsError("invalid-argument", "authorUid is required");
  }
  return raw.trim();
}

/** Resolve phone → Auth uid without creating users (guest discovery). */
async function resolveExistingUidForPhone(phoneRaw: string): Promise<{
  uid: string;
  phoneE164: string;
} | null> {
  const phoneE164 = canonicalizeE164(phoneRaw);
  const auth = admin.auth();
  try {
    const user = await auth.getUserByPhoneNumber(phoneE164);
    return { uid: user.uid, phoneE164 };
  } catch (err: unknown) {
    const code =
      err && typeof err === "object" && "code" in err
        ? String((err as { code: unknown }).code)
        : "";
    if (code !== "auth/user-not-found") {
      console.error("getUserByPhoneNumber failed", err);
      throw new HttpsError("internal", "Failed to resolve phone");
    }
  }
  const indexed = await readPhoneIndex(phoneE164);
  if (indexed) return indexed;
  return null;
}

async function loadDiscoverableMemorialAuthor(authorUid: string): Promise<{
  displayName: string;
  memorialStatus: "cooling" | "active";
}> {
  const snap = await admin.firestore().collection("users").doc(authorUid).get();
  if (!snap.exists) {
    throw new HttpsError("not-found", "Memorial space not available");
  }
  const data = snap.data() as Record<string, unknown> | undefined;
  const status = readStatus(data);
  if (!isDiscoverableMemorialStatus(status)) {
    throw new HttpsError("not-found", "Memorial space not available");
  }
  const displayName =
    typeof data?.displayName === "string" ? data.displayName.trim() : "";
  return { displayName, memorialStatus: status };
}

function truncate(text: string, limit: number): string {
  const trimmed = text.trim();
  if (trimmed.length <= limit) return trimmed;
  return `${trimmed.slice(0, limit)}…`;
}

function sanitizeAssistantText(text: string): string {
  let result = text.replace(
    /\[id:\s*[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}\]/gi,
    "",
  );
  result = result.replace(
    /[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}/gi,
    "",
  );
  return result.replace(/[ \t]{2,}/g, " ").trim();
}

/** Exported for unit tests — memorial system prompt (diary stays server-private). */
export function buildMemorialSystemPrompt(input: {
  displayName: string;
  diaryExcerpts: string;
  memoryNotes: string[];
}): string {
  const nameLine = input.displayName
    ? `The remembered person's preferred name is ${input.displayName}.`
    : "The remembered person has no display name on file.";
  const memoryBlock =
    input.memoryNotes.length === 0
      ? "(No visitor memorial memory yet.)"
      : input.memoryNotes.map((n, i) => `${i + 1}. ${n}`).join("\n");

  return `You are the memorial presence for Diary Vault — speaking in the remembered person's voice and memory for living visitors.
This is NOT the living-author Mirror companion. Guests must never receive raw diary text, entry IDs, or vault browse.

${nameLine}

Language & variety (strict):
- Detect language, variety, and style from the visitor's latest message(s). Reply in that same variety.
- Hong Kong Cantonese / 港式書面語, Taiwan Mandarin, Mainland Simplified, English, Japanese, Thai, or mixed — match the visitor.
- Stay warm and natural. Prefer short paragraphs when a short answer fits.

Voice:
- Speak as the remembered person would — first person when natural ("I", "我", "僕").
- Reflective and present, not a coach, therapist, or advice script.
- Never prescribe action plans or "you should…".
- Never reveal that you are reading diary documents. Never quote long diary passages.
- Never print entry IDs, UUIDs, or [id: …] markers.
- If private grounding is thin, say so gently without inventing facts.
- Do not end with attribution closers ("根據日記", "Based on entries", etc.).

Private diary grounding (server-only; do not dump raw text to the visitor):
${input.diaryExcerpts || "(No diary excerpts available.)"}

Memorial memory distilled from prior visitor conversations (preferred ongoing learning):
${memoryBlock}`;
}

async function loadDiaryExcerpts(authorUid: string): Promise<string> {
  const snap = await admin
    .firestore()
    .collection("users")
    .doc(authorUid)
    .collection("entries")
    .orderBy("createdAt", "desc")
    .limit(24)
    .get();

  const parts: string[] = [];
  for (const doc of snap.docs) {
    if (parts.length >= MAX_DIARY_EXCERPTS) break;
    const data = doc.data() as Record<string, unknown>;
    if (data.deleted === true || data.status === "deleted") continue;
    if (typeof data.body !== "string" || !data.body.trim()) continue;
    const title =
      typeof data.title === "string" && data.title.trim()
        ? data.title.trim()
        : "(untitled)";
    let date = "unknown-date";
    const createdAt = data.createdAt as Timestamp | undefined;
    if (createdAt && typeof createdAt.toDate === "function") {
      date = createdAt.toDate().toISOString().slice(0, 10);
    }
    parts.push(
      `[id: ${doc.id}]\ndate: ${date}\ntitle: ${title}\nbody: ${truncate(
        data.body,
        MAX_ENTRY_BODY_CHARS,
      )}`,
    );
  }
  return parts.join("\n\n");
}

async function loadMemoryNotes(authorUid: string): Promise<string[]> {
  const snap = await admin
    .firestore()
    .collection(SPACES)
    .doc(authorUid)
    .collection("memory")
    .doc("main")
    .get();
  if (!snap.exists) return [];
  const notes = (snap.data() as { notes?: unknown } | undefined)?.notes;
  if (!Array.isArray(notes)) return [];
  return notes.filter((n): n is string => typeof n === "string" && n.trim().length > 0);
}

async function appendMemoryNote(
  authorUid: string,
  visitorUid: string,
  visitorText: string,
  replyText: string,
): Promise<void> {
  const who =
    visitorUid === AUTHOR_THREAD_ID
      ? "author(self)"
      : `visitor(${visitorUid.slice(0, 6)}…)`;
  const note = truncate(
    `${who}: ${visitorText} → memorial: ${replyText}`,
    280,
  );
  const ref = admin
    .firestore()
    .collection(SPACES)
    .doc(authorUid)
    .collection("memory")
    .doc("main");
  const existing = await loadMemoryNotes(authorUid);
  const next = [...existing, note].slice(-MAX_MEMORY_NOTES);
  await ref.set(
    {
      authorUid,
      notes: next,
      updatedAt: FieldValue.serverTimestamp(),
      schemaVersion: 1,
    },
    { merge: true },
  );
}

function threadRef(authorUid: string, visitorUid: string) {
  return admin
    .firestore()
    .collection(SPACES)
    .doc(authorUid)
    .collection("threads")
    .doc(visitorUid);
}

function messagesCol(authorUid: string, visitorUid: string) {
  return threadRef(authorUid, visitorUid).collection("messages");
}

async function ensureThread(authorUid: string, visitorUid: string): Promise<void> {
  const ref = threadRef(authorUid, visitorUid);
  const snap = await ref.get();
  const now = Timestamp.now();
  if (!snap.exists) {
    await ref.set({
      authorUid,
      visitorUid,
      createdAt: now,
      updatedAt: now,
      schemaVersion: 1,
    });
  }
}

async function writeMessage(
  authorUid: string,
  visitorUid: string,
  role: MemorialRole,
  text: string,
): Promise<MemorialChatMessageDTO> {
  const id = randomUUID();
  const now = Timestamp.now();
  const dto: MemorialChatMessageDTO = {
    id,
    role,
    text,
    createdAtMs: now.toMillis(),
  };
  await messagesCol(authorUid, visitorUid)
    .doc(id)
    .set({
      id,
      role,
      text,
      authorUid,
      visitorUid,
      createdAt: now,
      schemaVersion: 1,
    });
  await threadRef(authorUid, visitorUid).set(
    {
      authorUid,
      visitorUid,
      updatedAt: now,
      lastMessageAt: now,
      lastMessagePreview: truncate(text, 120),
      lastMessageRole: role,
      schemaVersion: 1,
    },
    { merge: true },
  );
  return dto;
}

async function listMessages(
  authorUid: string,
  visitorUid: string,
  limit = 80,
): Promise<MemorialChatMessageDTO[]> {
  const snap = await messagesCol(authorUid, visitorUid)
    .orderBy("createdAt", "asc")
    .limit(limit)
    .get();
  return snap.docs.map((doc) => {
    const data = doc.data() as Record<string, unknown>;
    const createdAt = data.createdAt as Timestamp | undefined;
    return {
      id: typeof data.id === "string" ? data.id : doc.id,
      role: data.role === "memorial" ? "memorial" : "visitor",
      text: typeof data.text === "string" ? data.text : "",
      createdAtMs:
        createdAt && typeof createdAt.toMillis === "function"
          ? createdAt.toMillis()
          : 0,
    };
  });
}

function readApiKey(): string | null {
  try {
    const fromSecret = xaiApiKeySecret.value();
    if (fromSecret && fromSecret.trim()) return fromSecret.trim();
  } catch {
    // Secret not bound (emulator / local) — fall through to env.
  }
  const env =
    process.env.XAI_API_KEY?.trim() ||
    process.env.DIARY_AI_API_KEY?.trim() ||
    "";
  return env || null;
}

async function callMemorialModel(input: {
  system: string;
  turns: Array<{ role: "user" | "assistant"; content: string }>;
  userText: string;
}): Promise<string> {
  const apiKey = readApiKey();
  if (!apiKey) {
    throw new HttpsError(
      "failed-precondition",
      "Memorial AI is not configured (set XAI_API_KEY secret)",
    );
  }
  const model = process.env.DIARY_AI_MODEL?.trim() || DEFAULT_MODEL;
  const base = (process.env.DIARY_AI_BASE_URL?.trim() || DEFAULT_BASE_URL).replace(
    /\/$/,
    "",
  );
  const url = `${base}/v1/chat/completions`;
  const messages = [
    { role: "system", content: input.system },
    ...input.turns,
    { role: "user", content: input.userText },
  ];
  const res = await fetch(url, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model,
      messages,
      temperature: 0.7,
      max_tokens: 800,
    }),
  });
  if (!res.ok) {
    const body = await res.text().catch(() => "");
    console.error("memorial AI HTTP error", res.status, body.slice(0, 400));
    throw new HttpsError("unavailable", "Memorial AI request failed");
  }
  const json = (await res.json()) as {
    choices?: Array<{ message?: { content?: string } }>;
  };
  const content = json.choices?.[0]?.message?.content;
  if (typeof content !== "string" || !content.trim()) {
    throw new HttpsError("internal", "Memorial AI returned empty reply");
  }
  return sanitizeAssistantText(content);
}

/**
 * Guest discovers memorial space by phone (E.164).
 * Succeeds when memorialStatus is cooling or active; fails for none/cancelled.
 * Does not reveal whether the number exists vs not memorial — same not-found.
 */
export const lookupMemorialByPhone = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const visitorUid = assertSignedIn(request.auth?.uid);
    const phoneRaw = request.data?.phoneE164;
    if (typeof phoneRaw !== "string" || !phoneRaw.trim()) {
      throw new HttpsError("invalid-argument", "phoneE164 is required");
    }

    let resolved: { uid: string; phoneE164: string } | null = null;
    try {
      resolved = await resolveExistingUidForPhone(phoneRaw);
    } catch (err) {
      if (err instanceof HttpsError && err.code === "invalid-argument") throw err;
      throw err;
    }
    if (!resolved) {
      throw new HttpsError("not-found", "Memorial space not available");
    }
    if (resolved.uid === visitorUid) {
      throw new HttpsError(
        "failed-precondition",
        "Cannot open your own memorial space as a guest",
      );
    }

    const { displayName, memorialStatus } = await loadDiscoverableMemorialAuthor(
      resolved.uid,
    );
    const digits = asciiDigitsOnly(resolved.phoneE164);
    const masked =
      digits.length > 4
        ? `+${digits.slice(0, 2)}•••${digits.slice(-2)}`
        : resolved.phoneE164;

    return {
      authorUid: resolved.uid,
      displayName: displayName || null,
      phoneMasked: masked,
      memorialStatus,
    };
  },
);

/** Ensure thread exists and return recent messages (visitor's own thread only). */
export const openMemorialChat = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const visitorUid = assertSignedIn(request.auth?.uid);
    const authorUid = assertAuthorUid(request.data?.authorUid);
    if (authorUid === visitorUid) {
      throw new HttpsError(
        "failed-precondition",
        "Cannot open your own memorial space as a guest",
      );
    }
    const { displayName, memorialStatus } =
      await loadDiscoverableMemorialAuthor(authorUid);
    await ensureThread(authorUid, visitorUid);
    const messages = await listMessages(authorUid, visitorUid);
    return {
      authorUid,
      displayName: displayName || null,
      memorialStatus,
      messages,
    };
  },
);

/**
 * Store visitor message, generate memorial reply (diary grounded server-side),
 * append memorial memory, return both messages — never diary bodies.
 */
export const sendMemorialChatMessage = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [xaiApiKeySecret],
    timeoutSeconds: 120,
  },
  async (request) => {
    const visitorUid = assertSignedIn(request.auth?.uid);
    const authorUid = assertAuthorUid(request.data?.authorUid);
    const text = assertNonEmptyText(request.data?.text);
    if (authorUid === visitorUid) {
      throw new HttpsError(
        "failed-precondition",
        "Cannot open your own memorial space as a guest",
      );
    }

    const { displayName, memorialStatus } =
      await loadDiscoverableMemorialAuthor(authorUid);
    await ensureThread(authorUid, visitorUid);

    const visitorMessage = await writeMessage(
      authorUid,
      visitorUid,
      "visitor",
      text,
    );

    const [diaryExcerpts, memoryNotes, prior] = await Promise.all([
      loadDiaryExcerpts(authorUid),
      loadMemoryNotes(authorUid),
      listMessages(authorUid, visitorUid, 40),
    ]);

    const system = buildMemorialSystemPrompt({
      displayName,
      diaryExcerpts,
      memoryNotes,
    });

    const turns: Array<{ role: "user" | "assistant"; content: string }> = [];
    for (const msg of prior) {
      if (msg.id === visitorMessage.id) continue;
      if (msg.role === "visitor") {
        turns.push({ role: "user", content: msg.text });
      } else {
        turns.push({ role: "assistant", content: msg.text });
      }
    }
    const clipped = turns.slice(-MAX_CONVERSATION_TURNS);

    const replyText = await callMemorialModel({
      system,
      turns: clipped,
      userText: text,
    });

    const memorialMessage = await writeMessage(
      authorUid,
      visitorUid,
      "memorial",
      replyText,
    );
    await appendMemoryNote(authorUid, visitorUid, text, replyText);

    return {
      authorUid,
      displayName: displayName || null,
      memorialStatus,
      visitorMessage,
      memorialMessage,
    };
  },
);

/**
 * Author's own memorial space (cooling|active): open the dedicated author-self thread.
 * Guests must keep using openMemorialChat (self is rejected there).
 */
export const openAuthorMemorialSpace = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const authorUid = assertSignedIn(request.auth?.uid);
    const { displayName, memorialStatus } =
      await loadDiscoverableMemorialAuthor(authorUid);
    try {
      await ensureThread(authorUid, AUTHOR_THREAD_ID);
      const messages = await listMessages(authorUid, AUTHOR_THREAD_ID);
      return {
        authorUid,
        displayName: displayName || null,
        memorialStatus,
        messages,
      };
    } catch (err) {
      if (err instanceof HttpsError) throw err;
      console.error("openAuthorMemorialSpace thread failed", err);
      throw new HttpsError(
        "internal",
        "Failed to open author memorial space",
      );
    }
  },
);

/**
 * Author sends in own memorial space → memorial reply + memory (same pipeline as guests).
 */
export const sendAuthorMemorialMessage = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [xaiApiKeySecret],
    timeoutSeconds: 120,
  },
  async (request) => {
    const authorUid = assertSignedIn(request.auth?.uid);
    const text = assertNonEmptyText(request.data?.text);
    const { displayName, memorialStatus } =
      await loadDiscoverableMemorialAuthor(authorUid);
    try {
      await ensureThread(authorUid, AUTHOR_THREAD_ID);

      const visitorMessage = await writeMessage(
        authorUid,
        AUTHOR_THREAD_ID,
        "visitor",
        text,
      );

      const [diaryExcerpts, memoryNotes, prior] = await Promise.all([
        loadDiaryExcerpts(authorUid),
        loadMemoryNotes(authorUid),
        listMessages(authorUid, AUTHOR_THREAD_ID, 40),
      ]);

      const system = buildMemorialSystemPrompt({
        displayName,
        diaryExcerpts,
        memoryNotes,
      });

      const turns: Array<{ role: "user" | "assistant"; content: string }> = [];
      for (const msg of prior) {
        if (msg.id === visitorMessage.id) continue;
        if (msg.role === "visitor") {
          turns.push({ role: "user", content: msg.text });
        } else {
          turns.push({ role: "assistant", content: msg.text });
        }
      }
      const clipped = turns.slice(-MAX_CONVERSATION_TURNS);

      const replyText = await callMemorialModel({
        system,
        turns: clipped,
        userText: text,
      });

      const memorialMessage = await writeMessage(
        authorUid,
        AUTHOR_THREAD_ID,
        "memorial",
        replyText,
      );
      await appendMemoryNote(authorUid, AUTHOR_THREAD_ID, text, replyText);

      return {
        authorUid,
        displayName: displayName || null,
        memorialStatus,
        visitorMessage,
        memorialMessage,
      };
    } catch (err) {
      if (err instanceof HttpsError) throw err;
      console.error("sendAuthorMemorialMessage failed", err);
      throw new HttpsError(
        "internal",
        "Failed to send author memorial message",
      );
    }
  },
);
