/**
 * DiaryVault Cloud Functions — mainland +86 SMS via Alibaba Cloud Dysmsapi,
 * then Firebase Auth custom token so Android + iOS keep `users/{uid}` Firestore sync.
 *
 * Secrets (never ship to the Android APK or iOS IPA) — set before deploy:
 *   firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_ID
 *   firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_SECRET
 *   firebase functions:secrets:set ALIYUN_SMS_SIGN_NAME
 *   firebase functions:secrets:set ALIYUN_SMS_TEMPLATE_CODE
 *
 * Optional env (not Secret Manager):
 *   ALIYUN_SMS_TEMPLATE_PARAM_KEY   (default `code`)
 *   ALIYUN_SMS_ALLOW_STUB           (`true` — local OTP when keys missing; never in prod)
 *
 * See ../ALIYUN_SMS.md for Silas Console + Windows/Mac setup (both platforms).
 *
 * DA-159: prefer Aliyun for +86 on Android and iOS (supersedes open Tencent PR #119).
 */

import "./globalOptions";

import * as admin from "firebase-admin";
import { HttpsError, onCall } from "firebase-functions/v2/https";

import {
  aliyunSmsSecrets,
  aliyunStubAllowed,
  readAliyunSmsConfig,
  sendAliyunSms,
} from "./aliyunSms";
import { createOtpSession, generateOtpCode, verifyOtpSession } from "./otpStore";
import { FUNCTIONS_REGION } from "./globalOptions";
import {
  canonicalizeE164,
  rebindPhoneToCurrentUid,
  resolveAuthUserForPhone,
} from "./phoneIdentity";

// Operator Vault admin (password → custom token). Re-exported for deploy.
// globalOptions is imported first above AND inside adminVault so region sticks.
export {
  mintAdminVaultSession,
  listAdminVaultAccounts,
  mergePhoneAccountData,
} from "./adminVault";

// Settings「意見提供」— Gmail via nodemailer (secret FEEDBACK_GMAIL_APP_PASSWORD).
export { submitAppFeedback } from "./feedbackMail";

// Memorial Mode v1 — author self-activate / cancel cooling / finalize after 72h.
export {
  activateMemorialMode,
  cancelMemorialMode,
  finalizeMemorialModeIfDue,
} from "./memorialMode";

// Memorial social space — guest phone lookup + server AI chat (no diary to clients).
// Author own-space open/send uses dedicated author-self thread (not guest self-open).
export {
  lookupMemorialByPhone,
  openMemorialChat,
  sendMemorialChatMessage,
  openAuthorMemorialSpace,
  sendAuthorMemorialMessage,
} from "./memorialChat";

admin.initializeApp();

const CHINA_E164 = /^\+86(1\d{10})$/;

function assertChinaMobile(phoneRaw: unknown): { e164: string; national: string } {
  if (typeof phoneRaw !== "string" || !phoneRaw.trim()) {
    throw new HttpsError("invalid-argument", "phoneE164 is required");
  }
  // Same ASCII canonicalization as resolveAuthUserForPhone (full-width / noise → one key).
  const e164 = canonicalizeE164(phoneRaw);
  const match = CHINA_E164.exec(e164);
  if (!match) {
    throw new HttpsError(
      "invalid-argument",
      "Aliyun SMS path only accepts mainland China +86 mobile numbers",
    );
  }
  return { e164, national: match[1] };
}

/**
 * Request an OTP for a +86 number. No Google reCAPTCHA on the client for this path.
 *
 * Response: `{ sessionId, stub?, stubDebugHint? }`
 */
export const sendAliyunSmsOtp = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [...aliyunSmsSecrets],
  },
  async (request) => {
    const { e164, national } = assertChinaMobile(request.data?.phoneE164);
    const config = readAliyunSmsConfig();
    const code = generateOtpCode();

    if (!config) {
      if (!aliyunStubAllowed()) {
        throw new HttpsError(
          "failed-precondition",
          "Aliyun SMS is not configured. Set ALIYUN_SMS_* secrets, or ALIYUN_SMS_ALLOW_STUB=true for local OTP.",
        );
      }
      const sessionId = await createOtpSession(e164, code, true);
      return {
        sessionId,
        stub: true,
        stubDebugHint: code,
      };
    }

    try {
      await sendAliyunSms(config, national, code);
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      console.error("sendAliyunSms failed", detail);
      throw new HttpsError("internal", `SMS send failed: ${detail}`);
    }

    const sessionId = await createOtpSession(e164, code, false);
    return { sessionId, stub: false };
  },
);

/**
 * Verify OTP and mint a Firebase Auth custom token for the phone user.
 * Creates the Auth user with `phoneNumber` when needed so Firestore identity matches Phone Auth.
 */
export const verifyAliyunSmsOtp = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    // Bound so verify can re-read config if send ever needs parity; OTP itself is in Firestore.
    secrets: [...aliyunSmsSecrets],
  },
  async (request) => {
    const sessionId =
      typeof request.data?.sessionId === "string" ? request.data.sessionId.trim() : "";
    const code = typeof request.data?.code === "string" ? request.data.code.trim() : "";
    if (!sessionId || !/^\d{4,8}$/.test(code)) {
      throw new HttpsError("invalid-argument", "sessionId and numeric code are required");
    }

    const outcome = await verifyOtpSession(sessionId, code);
    if (!outcome.ok) {
      switch (outcome.reason) {
        case "invalid":
          throw new HttpsError("invalid-argument", "Invalid verification code");
        case "expired":
        case "consumed":
        case "not_found":
          throw new HttpsError(
            "failed-precondition",
            "Verification session expired. Request a new code.",
          );
        case "rate_limited":
          throw new HttpsError("resource-exhausted", "Too many attempts; try again later");
        default:
          throw new HttpsError("internal", "Verification failed");
      }
    }

    // Reuse the Auth user that already owns this E.164 (Phone Auth or prior Aliyun).
    // Never mint a custom token for a random UID — that would split users/{uid} per platform.
    const { uid, phoneE164 } = await resolveAuthUserForPhone(outcome.phoneE164);
    const customToken = await admin.auth().createCustomToken(uid, {
      phoneAuthVia: "aliyun",
      phoneE164,
    });

    return {
      customToken,
      uid,
      phoneE164,
      stub: outcome.stub,
    };
  },
);

/**
 * After Settings link / change-phone OTP for +86: verify session and attach the
 * number to `request.auth.uid` (Admin SDK). Does **not** mint a custom token —
 * avoids swapping the signed-in vault UID. Conflicts fail with already-exists.
 *
 * Response: `{ uid, phoneE164, stub? }`
 */
export const bindAliyunPhoneToCurrentUser = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [...aliyunSmsSecrets],
  },
  async (request) => {
    const uid = request.auth?.uid;
    if (!uid) {
      throw new HttpsError("unauthenticated", "Sign in before linking or changing phone");
    }

    const sessionId =
      typeof request.data?.sessionId === "string" ? request.data.sessionId.trim() : "";
    const code = typeof request.data?.code === "string" ? request.data.code.trim() : "";
    if (!sessionId || !/^\d{4,8}$/.test(code)) {
      throw new HttpsError("invalid-argument", "sessionId and numeric code are required");
    }

    const outcome = await verifyOtpSession(sessionId, code);
    if (!outcome.ok) {
      switch (outcome.reason) {
        case "invalid":
          throw new HttpsError("invalid-argument", "Invalid verification code");
        case "expired":
        case "consumed":
        case "not_found":
          throw new HttpsError(
            "failed-precondition",
            "Verification session expired. Request a new code.",
          );
        case "rate_limited":
          throw new HttpsError("resource-exhausted", "Too many attempts; try again later");
        default:
          throw new HttpsError("internal", "Verification failed");
      }
    }

    // Ensure the verified number is still a mainland +86 mobile (send already gated).
    assertChinaMobile(outcome.phoneE164);

    const { phoneE164 } = await rebindPhoneToCurrentUid(uid, outcome.phoneE164);
    return {
      uid,
      phoneE164,
      stub: outcome.stub,
    };
  },
);
