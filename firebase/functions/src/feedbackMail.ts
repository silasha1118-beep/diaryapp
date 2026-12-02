/**
 * Settings「意見提供」— callable stores feedback (Admin SDK) and emails the operator.
 * Optional photo attachments (max 5) → Storage `appFeedback/{id}/…` + email attachments / links.
 * Recipient is server-only (never returned to clients / never in UI strings).
 *
 * Secret (Gmail App Password for silasha1118@gmail.com):
 *   firebase functions:secrets:set FEEDBACK_GMAIL_APP_PASSWORD
 *
 * See ../FEEDBACK_EMAIL.md
 */

import "./globalOptions";

import * as admin from "firebase-admin";
import { defineSecret } from "firebase-functions/params";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import nodemailer from "nodemailer";

import { FUNCTIONS_REGION } from "./globalOptions";

/** Gmail App Password for the operator mailbox (not the normal login password). */
export const feedbackGmailAppPassword = defineSecret("FEEDBACK_GMAIL_APP_PASSWORD");

/** Operator inbox — hardcoded server-side only. Do not expose to clients. */
const FEEDBACK_RECIPIENT = "silasha1118@gmail.com";

const MIN_MESSAGE_LEN = 3;
const MAX_MESSAGE_LEN = 4000;

/** Hard cap — enforce on clients and here. */
export const MAX_FEEDBACK_IMAGES = 5;

/** Per-image decoded size cap (clients compress first). */
const MAX_IMAGE_BYTES = 1 * 1024 * 1024;

const ALLOWED_IMAGE_TYPES = new Set([
  "image/jpeg",
  "image/jpg",
  "image/png",
  "image/webp",
]);

type FeedbackImageInput = {
  contentType: string;
  dataBase64: string;
};

type StoredFeedbackImage = {
  path: string;
  contentType: string;
  byteSize: number;
  fileName: string;
  buffer: Buffer;
  signedUrl: string | null;
};

function readAppPassword(): string | null {
  const raw = feedbackGmailAppPassword.value();
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function extensionForContentType(contentType: string): string {
  switch (contentType) {
    case "image/png":
      return "png";
    case "image/webp":
      return "webp";
    default:
      return "jpg";
  }
}

function parseImages(raw: unknown): FeedbackImageInput[] {
  if (raw == null) return [];
  if (!Array.isArray(raw)) {
    throw new HttpsError("invalid-argument", "images must be an array");
  }
  if (raw.length > MAX_FEEDBACK_IMAGES) {
    throw new HttpsError(
      "invalid-argument",
      `At most ${MAX_FEEDBACK_IMAGES} photos allowed`,
    );
  }

  const out: FeedbackImageInput[] = [];
  for (const item of raw) {
    if (item == null || typeof item !== "object") {
      throw new HttpsError("invalid-argument", "Invalid image payload");
    }
    const record = item as Record<string, unknown>;
    const contentTypeRaw =
      typeof record.contentType === "string" ? record.contentType.trim().toLowerCase() : "";
    const dataBase64 =
      typeof record.dataBase64 === "string" ? record.dataBase64.trim() : "";
    if (!contentTypeRaw || !dataBase64) {
      throw new HttpsError("invalid-argument", "Each image needs contentType and dataBase64");
    }
    const contentType = contentTypeRaw === "image/jpg" ? "image/jpeg" : contentTypeRaw;
    if (!ALLOWED_IMAGE_TYPES.has(contentType)) {
      throw new HttpsError("invalid-argument", "Unsupported image type");
    }
    // Rough base64 length check before Buffer alloc.
    const approxBytes = Math.floor((dataBase64.length * 3) / 4);
    if (approxBytes > MAX_IMAGE_BYTES) {
      throw new HttpsError("invalid-argument", "Image exceeds size limit");
    }
    out.push({ contentType, dataBase64 });
  }
  return out;
}

async function storeFeedbackImages(
  feedbackId: string,
  images: FeedbackImageInput[],
): Promise<StoredFeedbackImage[]> {
  if (images.length === 0) return [];

  const bucket = admin.storage().bucket();
  const stored: StoredFeedbackImage[] = [];
  const expiresMs = Date.now() + 30 * 24 * 60 * 60 * 1000; // 30 days

  for (let i = 0; i < images.length; i++) {
    const img = images[i];
    let buffer: Buffer;
    try {
      buffer = Buffer.from(img.dataBase64, "base64");
    } catch {
      throw new HttpsError("invalid-argument", "Invalid image encoding");
    }
    if (buffer.length === 0 || buffer.length > MAX_IMAGE_BYTES) {
      throw new HttpsError("invalid-argument", "Image exceeds size limit");
    }

    const ext = extensionForContentType(img.contentType);
    const fileName = `${i}.${ext}`;
    const path = `appFeedback/${feedbackId}/${fileName}`;
    const file = bucket.file(path);
    await file.save(buffer, {
      contentType: img.contentType,
      resumable: false,
      metadata: {
        metadata: {
          feedbackId,
          source: "submitAppFeedback",
        },
      },
    });

    let signedUrl: string | null = null;
    try {
      const [url] = await file.getSignedUrl({
        action: "read",
        expires: expiresMs,
      });
      signedUrl = url;
    } catch (err) {
      console.warn("submitAppFeedback signed URL failed", err);
    }

    stored.push({
      path,
      contentType: img.contentType,
      byteSize: buffer.length,
      fileName,
      buffer,
      signedUrl,
    });
  }

  return stored;
}

async function sendFeedbackEmail(opts: {
  message: string;
  platform: string;
  appVersion: string;
  uid: string | null;
  feedbackId: string;
  images: StoredFeedbackImage[];
}): Promise<void> {
  const password = readAppPassword();
  if (!password) {
    throw new HttpsError(
      "failed-precondition",
      "Feedback email is not configured. Set FEEDBACK_GMAIL_APP_PASSWORD secret.",
    );
  }

  const transporter = nodemailer.createTransport({
    service: "gmail",
    auth: {
      user: FEEDBACK_RECIPIENT,
      pass: password,
    },
  });

  const subject = `[DiaryVault 意見] ${opts.platform} · ${opts.feedbackId.slice(0, 8)}`;
  const meta = [
    `platform: ${opts.platform}`,
    `appVersion: ${opts.appVersion || "(unknown)"}`,
    `uid: ${opts.uid ?? "(signed out)"}`,
    `feedbackId: ${opts.feedbackId}`,
    `images: ${opts.images.length}`,
  ].join("\n");

  const linkLines =
    opts.images.length === 0
      ? []
      : [
          "",
          "Photo links (Storage, ~30 days):",
          ...opts.images.map((img, idx) => {
            const link = img.signedUrl ?? `(no signed URL; path ${img.path})`;
            return `  ${idx + 1}. ${link}`;
          }),
        ];

  await transporter.sendMail({
    from: `DiaryVault Feedback <${FEEDBACK_RECIPIENT}>`,
    to: FEEDBACK_RECIPIENT,
    subject,
    text: `${opts.message.trim()}\n\n---\n${meta}\n${linkLines.join("\n")}\n`,
    attachments: opts.images.map((img) => ({
      filename: `feedback-${opts.feedbackId.slice(0, 8)}-${img.fileName}`,
      content: img.buffer,
      contentType: img.contentType,
    })),
  });
}

/**
 * Submit in-app feedback from Settings.
 * Auth optional (signed-out users may also send).
 *
 * Request: `{ message, platform?, appVersion?, images?: [{ contentType, dataBase64 }] }`
 *   — images capped at {@link MAX_FEEDBACK_IMAGES} (5).
 * Response: `{ ok: true, feedbackId }` — never includes the recipient address.
 */
export const submitAppFeedback = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [feedbackGmailAppPassword],
    // Base64 photos inflate the payload; allow a bit more headroom.
    memory: "512MiB",
    timeoutSeconds: 120,
  },
  async (request) => {
    const messageRaw =
      typeof request.data?.message === "string" ? request.data.message : "";
    const message = messageRaw.trim();
    if (message.length < MIN_MESSAGE_LEN) {
      throw new HttpsError("invalid-argument", "Feedback message is too short");
    }
    if (message.length > MAX_MESSAGE_LEN) {
      throw new HttpsError("invalid-argument", "Feedback message is too long");
    }

    const images = parseImages(request.data?.images);

    const platform =
      typeof request.data?.platform === "string" && request.data.platform.trim()
        ? request.data.platform.trim().slice(0, 32)
        : "unknown";
    const appVersion =
      typeof request.data?.appVersion === "string"
        ? request.data.appVersion.trim().slice(0, 64)
        : "";

    const uid = request.auth?.uid ?? null;
    const db = admin.firestore();
    const docRef = db.collection("appFeedback").doc();
    const feedbackId = docRef.id;

    let storedImages: StoredFeedbackImage[] = [];
    try {
      storedImages = await storeFeedbackImages(feedbackId, images);
    } catch (err) {
      if (err instanceof HttpsError) throw err;
      console.error("submitAppFeedback storage failed", err);
      throw new HttpsError("internal", "Could not store feedback photos");
    }

    await docRef.set({
      message,
      platform,
      appVersion: appVersion || null,
      uid,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
      schemaVersion: 2,
      imageCount: storedImages.length,
      imagePaths: storedImages.map((img) => img.path),
    });

    try {
      await sendFeedbackEmail({
        message,
        platform,
        appVersion,
        uid,
        feedbackId,
        images: storedImages,
      });
      await docRef.set(
        {
          emailedAt: admin.firestore.FieldValue.serverTimestamp(),
          emailStatus: "sent",
        },
        { merge: true },
      );
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      console.error("submitAppFeedback email failed", detail);
      await docRef.set(
        {
          emailStatus: "failed",
          emailError: detail.slice(0, 500),
        },
        { merge: true },
      );
      if (err instanceof HttpsError) throw err;
      throw new HttpsError("internal", "Could not deliver feedback email");
    }

    return { ok: true, feedbackId };
  },
);
