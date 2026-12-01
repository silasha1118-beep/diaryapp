/**
 * Operator Vault admin session — password gate + short-lived custom token.
 *
 * Secret (never commit):
 *   ADMIN_VAULT_PASSWORD  — Firebase secret or functions/.env (emulator)
 *
 * Console: firebase functions:secrets:set ADMIN_VAULT_PASSWORD
 * Then deploy functions and publish Firestore/Storage rules that honor vaultAdmin.
 */

import "./globalOptions";

import * as admin from "firebase-admin";
import { createHash, timingSafeEqual } from "crypto";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { defineSecret } from "firebase-functions/params";

import { FUNCTIONS_REGION } from "./globalOptions";
import { asciiDigitsOnly, canonicalizeE164 } from "./phoneIdentity";

/** Stable Auth UID for the operator session (not a customer phone user). */
export const VAULT_ADMIN_UID = "diaryvault-operator";

const adminVaultPassword = defineSecret("ADMIN_VAULT_PASSWORD");

function readExpectedPassword(): string {
  // Secret from Cloud Functions runtime; .env for emulator / local.
  try {
    const fromSecret = adminVaultPassword.value();
    if (typeof fromSecret === "string" && fromSecret.length > 0) {
      return fromSecret;
    }
  } catch {
    // Secret not bound (emulator without secrets) — fall through to env.
  }
  const fromEnv = process.env.ADMIN_VAULT_PASSWORD;
  if (typeof fromEnv === "string" && fromEnv.length > 0) {
    return fromEnv;
  }
  return "";
}

function passwordsMatch(provided: string, expected: string): boolean {
  if (!provided || !expected) return false;
  const a = createHash("sha256").update(provided, "utf8").digest();
  const b = createHash("sha256").update(expected, "utf8").digest();
  return timingSafeEqual(a, b);
}

async function ensureVaultAdminUser(): Promise<string> {
  const auth = admin.auth();
  try {
    await auth.getUser(VAULT_ADMIN_UID);
  } catch (err: unknown) {
    const code =
      err && typeof err === "object" && "code" in err
        ? String((err as { code: unknown }).code)
        : "";
    if (code !== "auth/user-not-found") {
      console.error("getUser vault admin failed", err);
      throw new HttpsError("internal", "Failed to resolve operator Auth user");
    }
    await auth.createUser({
      uid: VAULT_ADMIN_UID,
      displayName: "DiaryVault Operator",
      disabled: false,
    });
  }
  await auth.setCustomUserClaims(VAULT_ADMIN_UID, { vaultAdmin: true });
  return VAULT_ADMIN_UID;
}

function assertVaultAdmin(auth: { token?: Record<string, unknown> } | undefined): void {
  if (!auth?.token || auth.token.vaultAdmin !== true) {
    throw new HttpsError("permission-denied", "Operator vaultAdmin session required");
  }
}

/**
 * Password → short-lived Firebase custom token with claim `vaultAdmin: true`.
 * ID token after exchange lasts ~1 hour; call again to renew.
 *
 * Request: `{ password: string }`
 * Response: `{ customToken, uid, expiresInHintSec }`
 */
export const mintAdminVaultSession = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
    secrets: [adminVaultPassword],
  },
  async (request) => {
    const password =
      typeof request.data?.password === "string" ? request.data.password : "";
    const expected = readExpectedPassword();
    if (!expected) {
      throw new HttpsError(
        "failed-precondition",
        "ADMIN_VAULT_PASSWORD is not configured. Set the Firebase secret (or functions/.env for emulator).",
      );
    }
    if (!passwordsMatch(password, expected)) {
      throw new HttpsError("permission-denied", "Invalid operator password");
    }

    try {
      const uid = await ensureVaultAdminUser();
      const customToken = await admin.auth().createCustomToken(uid, {
        vaultAdmin: true,
      });

      return {
        customToken,
        uid,
        expiresInHintSec: 3600,
      };
    } catch (err: unknown) {
      if (err instanceof HttpsError) throw err;
      const detail = err instanceof Error ? err.message : String(err);
      console.error("mintAdminVaultSession failed", detail);
      throw new HttpsError("internal", `Operator session mint failed: ${detail}`);
    }
  },
);

/**
 * List Auth accounts for the operator picker (phones + UIDs).
 * Requires a live vaultAdmin ID token (after mintAdminVaultSession + signInWithCustomToken).
 *
 * Response: `{ accounts: [{ uid, phoneNumber?, displayName?, disabled }] }`
 */
export const listAdminVaultAccounts = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    assertVaultAdmin(request.auth);
    try {
      const auth = admin.auth();
      const accounts: Array<{
        uid: string;
        phoneNumber: string | null;
        displayName: string | null;
        disabled: boolean;
      }> = [];

      let pageToken: string | undefined;
      do {
        const page = await auth.listUsers(1000, pageToken);
        for (const user of page.users) {
          if (user.uid === VAULT_ADMIN_UID) continue;
          accounts.push({
            uid: user.uid,
            phoneNumber: user.phoneNumber ?? null,
            displayName: user.displayName ?? null,
            disabled: user.disabled,
          });
        }
        pageToken = page.pageToken;
      } while (pageToken);

      accounts.sort((a, b) => {
        const ap = a.phoneNumber || a.uid;
        const bp = b.phoneNumber || b.uid;
        return ap.localeCompare(bp);
      });

      return { accounts };
    } catch (err: unknown) {
      if (err instanceof HttpsError) throw err;
      const detail = err instanceof Error ? err.message : String(err);
      console.error("listAdminVaultAccounts failed", detail);
      throw new HttpsError("internal", `Account list failed: ${detail}`);
    }
  },
);

/**
 * One-off operator merge when two Auth UIDs already hold diary data for the "same" phone
 * (normalization drift, Apple + phone, or pre-fix Aliyun). Copies Firestore entries +
 * profile counters from `fromUid` → `toUid`, optionally moves the canonical phone onto
 * `toUid`, disables `fromUid`, and updates `phoneIndex`.
 *
 * Request: `{ fromUid, toUid, phoneE164?, disableFrom?: true, dryRun?: false }`
 * Response: `{ dryRun, movedEntries, skippedEntries, phoneUpdated, fromDisabled, toUid, fromUid }`
 *
 * Auth cannot attach the same phoneNumber to two users — clear it from `fromUid` first when
 * moving the number. Soft-delete retention: entry docs are copied (merge); originals stay
 * under `fromUid` unless you delete that Auth user later in Console.
 */
export const mergePhoneAccountData = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    assertVaultAdmin(request.auth);

    const fromUid =
      typeof request.data?.fromUid === "string" ? request.data.fromUid.trim() : "";
    const toUid = typeof request.data?.toUid === "string" ? request.data.toUid.trim() : "";
    const dryRun = request.data?.dryRun === true;
    const disableFrom = request.data?.disableFrom !== false;
    const phoneRaw =
      typeof request.data?.phoneE164 === "string" ? request.data.phoneE164.trim() : "";

    if (!fromUid || !toUid || fromUid === toUid) {
      throw new HttpsError("invalid-argument", "fromUid and toUid must be distinct non-empty");
    }
    if (fromUid === VAULT_ADMIN_UID || toUid === VAULT_ADMIN_UID) {
      throw new HttpsError("invalid-argument", "Cannot merge the operator account");
    }

    const auth = admin.auth();
    const db = admin.firestore();

    let fromUser: admin.auth.UserRecord;
    let toUser: admin.auth.UserRecord;
    try {
      fromUser = await auth.getUser(fromUid);
      toUser = await auth.getUser(toUid);
    } catch (err: unknown) {
      console.error("mergePhoneAccountData getUser failed", err);
      throw new HttpsError("not-found", "fromUid or toUid not found in Auth");
    }

    const phoneE164 = phoneRaw
      ? canonicalizeE164(phoneRaw)
      : toUser.phoneNumber || fromUser.phoneNumber || null;

    const fromEntries = await db.collection("users").doc(fromUid).collection("entries").get();
    const toEntriesSnap = await db.collection("users").doc(toUid).collection("entries").get();
    const toEntryIds = new Set(toEntriesSnap.docs.map((d) => d.id));

    let movedEntries = 0;
    let skippedEntries = 0;
    for (const doc of fromEntries.docs) {
      if (toEntryIds.has(doc.id)) {
        skippedEntries += 1;
        continue;
      }
      movedEntries += 1;
      if (dryRun) continue;
      const data = doc.data();
      await db
        .collection("users")
        .doc(toUid)
        .collection("entries")
        .doc(doc.id)
        .set(
          {
            ...data,
            ownerUid: toUid,
            updatedAt: admin.firestore.FieldValue.serverTimestamp(),
          },
          { merge: true },
        );
    }

    const fromProfile = await db.collection("users").doc(fromUid).get();
    const toProfile = await db.collection("users").doc(toUid).get();
    const fromData = fromProfile.data() ?? {};
    const toData = toProfile.data() ?? {};
    const maxInt = (a: unknown, b: unknown): number => {
      const na = typeof a === "number" ? a : typeof a === "string" ? Number(a) : 0;
      const nb = typeof b === "number" ? b : typeof b === "string" ? Number(b) : 0;
      return Math.max(0, Number.isFinite(na) ? na : 0, Number.isFinite(nb) ? nb : 0);
    };

    if (!dryRun) {
      await db
        .collection("users")
        .doc(toUid)
        .set(
          {
            ownerUid: toUid,
            schemaVersion: toData.schemaVersion ?? fromData.schemaVersion ?? 1,
            hasTextEntries:
              Boolean(toData.hasTextEntries) || Boolean(fromData.hasTextEntries) || movedEntries > 0,
            vaultUploadLifetimeCount: maxInt(
              toData.vaultUploadLifetimeCount,
              fromData.vaultUploadLifetimeCount,
            ),
            mirrorLifetimeCount: maxInt(toData.mirrorLifetimeCount, fromData.mirrorLifetimeCount),
            displayName: toData.displayName || fromData.displayName || null,
            updatedAt: admin.firestore.FieldValue.serverTimestamp(),
          },
          { merge: true },
        );
    }

    let phoneUpdated = false;
    if (phoneE164 && !dryRun) {
      // Auth uniqueness: clear phone on donor before assigning to keeper when needed.
      if (fromUser.phoneNumber && asciiDigitsOnly(fromUser.phoneNumber) === asciiDigitsOnly(phoneE164)) {
        await auth.updateUser(fromUid, { phoneNumber: null });
      }
      if (!toUser.phoneNumber || asciiDigitsOnly(toUser.phoneNumber) !== asciiDigitsOnly(phoneE164)) {
        await auth.updateUser(toUid, { phoneNumber: phoneE164 });
        phoneUpdated = true;
      }
      await db
        .collection("phoneIndex")
        .doc(asciiDigitsOnly(phoneE164))
        .set(
          {
            uid: toUid,
            phoneE164,
            updatedAt: admin.firestore.FieldValue.serverTimestamp(),
          },
          { merge: true },
        );
      await db
        .collection("users")
        .doc(toUid)
        .set({ phoneNumber: phoneE164 }, { merge: true });
    }

    let fromDisabled = false;
    if (disableFrom && !dryRun) {
      await auth.updateUser(fromUid, { disabled: true });
      fromDisabled = true;
    }

    return {
      dryRun,
      movedEntries,
      skippedEntries,
      phoneUpdated,
      fromDisabled,
      toUid,
      fromUid,
      phoneE164,
    };
  },
);
