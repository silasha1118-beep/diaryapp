/**
 * Memorial Mode v1 — author self-activate / cancel during cooling.
 * Region: asia-east1 (via globalOptions). Admin SDK writes bypass client rules.
 *
 * Plan gate (Plus/Pro) is enforced on clients; Auth uid ownership is enforced here.
 * OTP proof happens on the client (existing Aliyun / Firebase phone paths) before call.
 */
import "./globalOptions";

import * as admin from "firebase-admin";
import { FieldValue, Timestamp } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";

import { FUNCTIONS_REGION } from "./globalOptions";

export const MEMORIAL_COOLING_MS = 72 * 60 * 60 * 1000;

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

    return { memorialStatus: "active" as const, changed: true };
  },
);
