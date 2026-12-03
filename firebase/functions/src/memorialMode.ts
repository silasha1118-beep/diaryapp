/**
 * Memorial Mode v1 — author self-activate / cancel during cooling.
 * Region: asia-east1 (via globalOptions). Admin SDK writes bypass client rules.
 *
 * Plan gate (Plus/Pro) is enforced on clients; Auth uid ownership is enforced here.
 * OTP proof happens on the client (existing Aliyun / Firebase phone paths) before call.
 *
 * Guest discoverability uses memorialStatus (cooling|active) plus memorialPhoneIndex
 * (written on activate, cleared on cancel). Auth `phoneIndex` is left untouched.
 */
import "./globalOptions";

import * as admin from "firebase-admin";
import { FieldValue, Timestamp } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";

import { FUNCTIONS_REGION } from "./globalOptions";
import { asciiDigitsOnly, canonicalizeE164 } from "./phoneIdentity";

export const MEMORIAL_COOLING_MS = 72 * 60 * 60 * 1000;

/** Guest-discovery phone map — Admin SDK only; not the auth `phoneIndex`. */
const MEMORIAL_PHONE_INDEX = "memorialPhoneIndex";

export type MemorialStatus = "none" | "cooling" | "active";

function assertSignedIn(uid: string | undefined): string {
  if (!uid) {
    throw new HttpsError("unauthenticated", "Sign in required to manage Memorial Mode");
  }
  return uid;
}

function readStatus(data: Record<string, unknown> | undefined): MemorialStatus {
  const raw = data?.memorialStatus;
  if (raw === "cooling" || raw === "active" || raw === "none") return raw;
  return "none";
}

async function resolveAuthorPhoneE164(
  uid: string,
  userData: Record<string, unknown> | undefined,
): Promise<string | null> {
  try {
    const authPhone = (await admin.auth().getUser(uid)).phoneNumber;
    if (authPhone) return canonicalizeE164(authPhone);
  } catch (err) {
    console.warn("memorialPhoneIndex: getUser failed", uid, err);
  }
  const raw =
    typeof userData?.phoneNumber === "string" ? userData.phoneNumber.trim() : "";
  if (!raw) return null;
  try {
    return canonicalizeE164(raw);
  } catch {
    return null;
  }
}

/** Register phone → uid for guest「尋找紀念」while cooling/active. */
async function writeMemorialPhoneIndex(uid: string, phoneE164: string): Promise<void> {
  const digits = asciiDigitsOnly(phoneE164);
  if (!digits) return;
  await admin
    .firestore()
    .collection(MEMORIAL_PHONE_INDEX)
    .doc(digits)
    .set(
      {
        uid,
        phoneE164,
        updatedAt: FieldValue.serverTimestamp(),
      },
      { merge: true },
    );
}

/**
 * Drop guest discoverability by phone immediately on cancel.
 * Deletes by known phone digits and any docs still keyed to this uid.
 */
async function clearMemorialPhoneIndex(
  uid: string,
  userData: Record<string, unknown> | undefined,
): Promise<void> {
  const db = admin.firestore();
  const phoneE164 = await resolveAuthorPhoneE164(uid, userData);
  const jobs: Array<Promise<unknown>> = [];
  if (phoneE164) {
    const digits = asciiDigitsOnly(phoneE164);
    if (digits) {
      jobs.push(db.collection(MEMORIAL_PHONE_INDEX).doc(digits).delete());
    }
  }
  const byUid = await db
    .collection(MEMORIAL_PHONE_INDEX)
    .where("uid", "==", uid)
    .get();
  for (const doc of byUid.docs) {
    jobs.push(doc.ref.delete());
  }
  if (jobs.length > 0) {
    await Promise.all(jobs);
  }
}

/**
 * After OTP success on the client: enter 72h cooling.
 * Only from none (or missing). Active cannot be reversed in v1 via this callable.
 */
export const activateMemorialMode = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const uid = assertSignedIn(request.auth?.uid);
    const ref = admin.firestore().collection("users").doc(uid);
    const snap = await ref.get();
    const current = readStatus(snap.data() as Record<string, unknown> | undefined);
    if (current === "cooling" || current === "active") {
      throw new HttpsError(
        "failed-precondition",
        `Memorial Mode is already ${current}`,
      );
    }

    const now = Timestamp.now();
    const coolingEndsAt = Timestamp.fromMillis(now.toMillis() + MEMORIAL_COOLING_MS);
    const data = snap.data() as Record<string, unknown> | undefined;
    const phoneE164 = await resolveAuthorPhoneE164(uid, data);
    if (!phoneE164) {
      throw new HttpsError(
        "failed-precondition",
        "A phone number is required to enable Memorial Mode",
      );
    }

    await ref.set(
      {
        ownerUid: uid,
        memorialStatus: "cooling",
        memorialActivatedAt: now,
        memorialCoolingEndsAt: coolingEndsAt,
        memorialRestoredAt: FieldValue.delete(),
        updatedAt: now,
        schemaVersion: 1,
      },
      { merge: true },
    );
    await writeMemorialPhoneIndex(uid, phoneE164);

    return {
      memorialStatus: "cooling" as const,
      memorialActivatedAtMs: now.toMillis(),
      memorialCoolingEndsAtMs: coolingEndsAt.toMillis(),
    };
  },
);

/**
 * Cancel during cooling only → none + memorialRestoredAt.
 */
export const cancelMemorialMode = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const uid = assertSignedIn(request.auth?.uid);
    const ref = admin.firestore().collection("users").doc(uid);
    const snap = await ref.get();
    const data = snap.data() as Record<string, unknown> | undefined;
    const current = readStatus(data);
    if (current !== "cooling") {
      throw new HttpsError(
        "failed-precondition",
        "Cancel is only allowed during the cooling period",
      );
    }

    const now = Timestamp.now();
    // Clear guest phone discoverability first so「尋找紀念」fails immediately.
    await clearMemorialPhoneIndex(uid, data);
    await ref.set(
      {
        ownerUid: uid,
        memorialStatus: "none",
        memorialRestoredAt: now,
        memorialActivatedAt: FieldValue.delete(),
        memorialCoolingEndsAt: FieldValue.delete(),
        updatedAt: now,
        schemaVersion: 1,
      },
      { merge: true },
    );

    return {
      memorialStatus: "none" as const,
      memorialRestoredAtMs: now.toMillis(),
    };
  },
);

/**
 * Client (or this callable) moves cooling → active once coolingEndsAt has passed.
 */
export const finalizeMemorialModeIfDue = onCall(
  {
    region: FUNCTIONS_REGION,
    enforceAppCheck: false,
  },
  async (request) => {
    const uid = assertSignedIn(request.auth?.uid);
    const ref = admin.firestore().collection("users").doc(uid);
    const snap = await ref.get();
    const data = snap.data() as Record<string, unknown> | undefined;
    const current = readStatus(data);
    if (current !== "cooling") {
      return { memorialStatus: current, changed: false };
    }

    const endsAt = data?.memorialCoolingEndsAt as Timestamp | undefined;
    const endsMs =
      endsAt && typeof endsAt.toMillis === "function" ? endsAt.toMillis() : 0;
    if (!endsMs || Date.now() < endsMs) {
      return {
        memorialStatus: "cooling" as const,
        changed: false,
        memorialCoolingEndsAtMs: endsMs || null,
      };
    }

    const now = Timestamp.now();
    await ref.set(
      {
        ownerUid: uid,
        memorialStatus: "active",
        updatedAt: now,
        schemaVersion: 1,
      },
      { merge: true },
    );
    // Backfill guest phone index for authors activated before memorialPhoneIndex existed.
    const phoneE164 = await resolveAuthorPhoneE164(uid, data);
    if (phoneE164) {
      await writeMemorialPhoneIndex(uid, phoneE164);
    }

    return { memorialStatus: "active" as const, changed: true };
  },
);
