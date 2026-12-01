/**
 * Lightweight assertions for phone canonicalization (run: npx --yes tsx src/phoneIdentity.test.ts).
 * No Firebase Admin init required.
 */

import { asciiDigitsOnly, canonicalizeE164 } from "./phoneIdentity";

function assertEqual(actual: string, expected: string, label: string): void {
  if (actual !== expected) {
    throw new Error(`${label}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`);
  }
}

assertEqual(asciiDigitsOnly("８６１５０"), "86150", "full-width digits");
assertEqual(asciiDigitsOnly("+86 150-1453"), "861501453", "strip noise");
assertEqual(canonicalizeE164("+８６１５０１４５３１５８７"), "+8615014531587", "canonicalize full-width E.164");
assertEqual(canonicalizeE164("8615014531587"), "+8615014531587", "canonicalize without plus");

console.log("phoneIdentity canonicalize OK");
