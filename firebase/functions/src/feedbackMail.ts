/**
 * Settings「意見提供」— callable stores feedback (Admin SDK) and emails the operator.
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

function readAppPassword(): string | null {
  const raw = feedbackGmailAppPassword.value();
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  return trimmed.length > 0 ? trimmed : null;
}

async function sendFeedbackEmail(opts: {
  message: string;
  platform: string;
  appVersion: string;
  uid: string | null;
  feedbackId: string;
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
  ].join("\n");

  await transporter.sendMail({
    from: `DiaryVault Feedback <${FEEDBACK_RECIPIENT}>`,
    to: FEEDBACK_RECIPIENT,
    subject,
    text: `${opts.message.trim()}\n\n---\n${meta}\n`,
  });
}

/**
 * Submit in-app feedback from Settings.
 * Auth optional (signed-out users may also send).
 *
 * Request: `{ message, platform?, appVersion? }`
 * Response: `{ ok: true, feedbackId }` — never includes the recipient address.
 */
export const submitAppFeedback = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [feedbackGmailAppPassword],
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

    await docRef.set({
      message,
      platform,
      appVersion: appVersion || null,
      uid,
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
      schemaVersion: 1,
    });

    try {
      await sendFeedbackEmail({
        message,
        platform,
        appVersion,
        uid,
        feedbackId,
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
