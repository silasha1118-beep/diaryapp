/**
 * Canonical phone → Firebase Auth UID resolution for Aliyun custom-token login.
 *
 * Auth path key for diary sync is always `users/{uid}` where uid is Firebase Auth UID.
 * Firebase Auth enforces unique phoneNumbers, so the same canonical E.164 must reuse
 * one Auth user whether the client came from Android, iOS, Aliyun, or Phone Auth.
 *
 * Secondary index: `phoneIndex/{digits}` (Admin SDK only) → { uid, phoneE164, updatedAt }
 * for Console / merge tooling when historical near-duplicates exist.
 */

import * as admin from "firebase-admin";
import { HttpsError } from "firebase-functions/v2/https";

const PHONE_INDEX = "phoneIndex";

/** Map ASCII + full-width digits to ASCII 0-9; drop everything else. */
export function asciiDigitsOnly(raw: string): string {
  let out = "";
  for (const ch of raw) {
    const code = ch.codePointAt(0) ?? 0;
    if (code >= 0x30 && code <= 0x39) {
      out += ch;
    } else if (code >= 0xff10 && code <= 0xff19) {
      out += String.fromCharCode(0x30 + (code - 0xff10));
    }
  }
  return out;
}

/**
 * Canonical E.164: `+` + ASCII digits only.
 * Strips spaces / dashes / full-width noise so Android and iOS land on one key.
 */
export function canonicalizeE164(raw: string): string {
  const digits = asciiDigitsOnly(raw.trim());
  if (!digits) {
    throw new HttpsError("invalid-argument", "phoneE164 is required");
  }
  return `+${digits}`;
}

function authErrorCode(err: unknown): string {
  if (err && typeof err === "object" && "code" in err) {
    return String((err as { code: unknown }).code);
  }
  return "";
}

async function writePhoneIndex(phoneE164: string, uid: string): Promise<void> {
  const digits = asciiDigitsOnly(phoneE164);
  await admin
    .firestore()
    .collection(PHONE_INDEX)
    .doc(digits)
    .set(
      {
        uid,
        phoneE164,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true },
    );
}

/**
 * Resolve (or create) the single Auth user for a canonical E.164 phone.
 * Handles create races (`auth/phone-number-already-exists`) by re-looking up.
 */
export async function resolveAuthUserForPhone(phoneRaw: string): Promise<{
  uid: string;
  phoneE164: string;
  created: boolean;
}> {
  const phoneE164 = canonicalizeE164(phoneRaw);
  const auth = admin.auth();

  try {
    const existing = await auth.getUserByPhoneNumber(phoneE164);
    await writePhoneIndex(phoneE164, existing.uid);
    return { uid: existing.uid, phoneE164, created: false };
  } catch (err: unknown) {
    if (authErrorCode(err) !== "auth/user-not-found") {
      console.error("getUserByPhoneNumber failed", err);
      throw new HttpsError("internal", "Failed to resolve Auth user");
    }
  }

  try {
    const created = await auth.createUser({ phoneNumber: phoneE164 });
    await writePhoneIndex(phoneE164, created.uid);
    return { uid: created.uid, phoneE164, created: true };
  } catch (err: unknown) {
    const code = authErrorCode(err);
    // Concurrent verify on the other platform won the create — reuse that UID.
    if (code === "auth/phone-number-already-exists") {
      try {
        const existing = await auth.getUserByPhoneNumber(phoneE164);
        await writePhoneIndex(phoneE164, existing.uid);
        return { uid: existing.uid, phoneE164, created: false };
      } catch (lookupErr: unknown) {
        console.error("getUserByPhoneNumber after phone-already-exists failed", lookupErr);
        throw new HttpsError("internal", "Failed to resolve Auth user after create race");
      }
    }
    console.error("createUser with phoneNumber failed", err);
    throw new HttpsError("internal", "Failed to create Auth user for phone");
  }
}

export async function readPhoneIndex(
  phoneE164: string,
): Promise<{ uid: string; phoneE164: string } | null> {
  const digits = asciiDigitsOnly(phoneE164);
  const snap = await admin.firestore().collection(PHONE_INDEX).doc(digits).get();
  if (!snap.exists) return null;
  const data = snap.data() as { uid?: string; phoneE164?: string } | undefined;
  if (!data?.uid || !data.phoneE164) return null;
  return { uid: data.uid, phoneE164: data.phoneE164 };
}
