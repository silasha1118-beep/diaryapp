# +86 SMS via Alibaba Cloud (Aliyun) — Silas setup

**Routing (Android + iOS — same Cloud Functions):**
- Dial **`+86`** → Aliyun SMS OTP (Cloud Functions `asia-east1`) → Firebase Auth **custom token** when secrets are set
- Aliyun keys / Functions missing (or CF stub mode) → **Firebase Phone Auth** fallback (Console *Phone numbers for testing*; Android DEBUG fixed-code path still works)
- All other dial codes keep **Firebase Phone Auth**

Secrets never go in the Android APK or the iOS IPA. Both clients only call Firebase Callable Functions
`sendAliyunSmsOtp` / `verifyAliyunSmsOtp` (region **`asia-east1`**).

**DA-159:** Prefer Aliyun for +86 on **both** platforms (ops: Tencent KYC blocked; mainland Firebase reCAPTCHA / Play Integrity timeouts). Open Tencent PR #119 is not the +86 path to ship.

**Stub / missing-secrets behavior (DEBUG / test only):**
- When the four `ALIYUN_SMS_*` secrets are **unset**, Gen2 Functions refuse a normal send unless `ALIYUN_SMS_ALLOW_STUB=true` (emulator / local only).
- Clients treat CF **stub mode** and **NOT_FOUND** / not-configured as a signal to fall back to **Firebase Phone Auth** — they do **not** accept a server stub OTP as a real login.
- **Never** set `ALIYUN_SMS_ALLOW_STUB=true` in production. Do **not** invent or commit Aliyun credentials; Silas sets secrets after merge.

---

## 1. Aliyun Console (公司账号 · 短信服务)

Fill these from the company Aliyun console — you will paste them into Firebase secrets in §2.

| What you need | Where in Aliyun | Env / secret name |
|---------------|-----------------|-------------------|
| **AccessKey ID** | RAM → 用户 → 创建 AccessKey（权限含 `AliyunDysmsFullAccess` 或仅 SendSms） | `ALIYUN_SMS_ACCESS_KEY_ID` |
| **AccessKey Secret** | same（只显示一次） | `ALIYUN_SMS_ACCESS_KEY_SECRET` |
| **签名 SignName** | 短信服务 → 国内消息 → **签名管理**（审核通过后的签名内容，不是 ID） | `ALIYUN_SMS_SIGN_NAME` |
| **模板 CODE** | 短信服务 → 国内消息 → **模板管理**（如 `SMS_xxxxxxxx`） | `ALIYUN_SMS_TEMPLATE_CODE` |
| Template param key | 模板变量名，默认 `code` | `ALIYUN_SMS_TEMPLATE_PARAM_KEY`（可选，不设即可） |

Steps:

1. Open [短信服务](https://dysms.console.aliyun.com/) with the **company** mainland-capable account.
2. Complete enterprise real-name / SMS qualification if prompted.
3. **签名管理** — create/approve a signature (品牌／App 名). Wait until **审核通过**. Copy the **签名名称** string.
4. **模板管理** — verification-code template, e.g.  
   `您的验证码为：${code}，10分钟内有效。`  
   Note **模板 CODE** (`SMS_…`). Param name must be `code` (or set `ALIYUN_SMS_TEMPLATE_PARAM_KEY`).
5. **RAM AccessKey** — create a RAM user with Dysmsapi SendSms; create AccessKey ID + Secret.  
   **Do not** put these in git, `BuildConfig`, `Secrets.xcconfig`, the APK, or the IPA.

---

## 2. Firebase secrets + deploy (once — covers Android and iOS)

Project: **`diaryappsilas`**. Region: **`asia-east1`**. Blaze required.  
One Functions deploy serves **both** clients. No per-platform secret names.

### Prerequisites (once)

**Windows PowerShell (Huawei PC):**

```powershell
node -v
npm install -g firebase-tools
firebase login
cd C:\dev\diaryapp\firebase
firebase use diaryappsilas
```

**Mac (Terminal):**

```bash
node -v
npm install -g firebase-tools
firebase login
cd /Users/silasleung/dev/diaryapp/firebase
firebase use diaryappsilas
```

### Set the four required secrets

`secrets:set` prompts for the value (hidden). Paste from Aliyun, Enter, confirm. **Run all four before deploy** — Gen2 deploy fails if a bound secret does not exist yet.

```powershell
cd C:\dev\diaryapp\firebase

firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_ID
firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_SECRET
firebase functions:secrets:set ALIYUN_SMS_SIGN_NAME
firebase functions:secrets:set ALIYUN_SMS_TEMPLATE_CODE
```

(Mac: same `firebase` commands from `/Users/silasleung/dev/diaryapp/firebase`.)

Optional template param key (only if your template uses a name other than `code`) — set as a **runtime env var** in Cloud Console, or for emulator put in `functions/.env`:

```text
ALIYUN_SMS_TEMPLATE_PARAM_KEY=code
```

**Never** set `ALIYUN_SMS_ALLOW_STUB=true` in production. Emulator only: copy `functions/.env.example` → `functions/.env`.

### Build + deploy Functions

```powershell
cd C:\dev\diaryapp\firebase\functions
npm install
npm run build
cd ..
firebase deploy --only functions
```

`firebase.json` predeploy uses a relative `npm --prefix ./functions run build` path so PowerShell works (no `$RESOURCE_DIR`).

Confirm in Console → Functions that `sendAliyunSmsOtp`, `verifyAliyunSmsOtp`, and `bindAliyunPhoneToCurrentUser` are in **`asia-east1`**.

`bindAliyunPhoneToCurrentUser` is for Settings **link / change phone** on an already-signed-in account (+86). It verifies the OTP session and rebinds Auth `phoneNumber` onto `request.auth.uid` without minting a custom token (so the vault UID does not swap). Numbers already owned by another Auth user fail with `already-exists` — no silent merge.

### Rotate a secret later

```powershell
firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_SECRET
firebase deploy --only functions
```

---

## 3. Android app

1. Keep `android/app/google-services.json` (same project).
2. Leave `DIARY_SMS_PROVIDER` empty → dial routing applies.
3. Rebuild / install (debug or release AAB after secrets are deployed).

| Dial / secrets | Expected path |
|----------------|---------------|
| `+86` + secrets set | Aliyun CF → SMS → custom token → `users/{uid}` (no Google reCAPTCHA) |
| `+86` + secrets missing | Firebase Phone Auth fallback (Console test numbers + DEBUG fixed codes OK) |
| `+852` / `+886` / others | Firebase Phone Auth |

---

## 4. iOS app

Same callables + `Auth.auth().signIn(withCustomToken:)`. No new backend.

1. Keep `DiaryVault/GoogleService-Info.plist` (gitignored; same Firebase project).
2. Leave `DIARY_SMS_PROVIDER` empty → dial routing applies (`RoutingSMSAuthProvider`).
3. SPM product **FirebaseFunctions** is linked (region `asia-east1`).
4. Rebuild in Xcode (prefer Run on device for +86 SMS checks). Login UI does **not** show an SMS-backend banner; Xcode console logs `ChinaCF/Aliyun` vs `FirebasePhone` on send.

| Dial / secrets | Expected path |
|----------------|---------------|
| `+86` + secrets set | Aliyun CF → SMS → custom token (no reCAPTCHA / APNs for this path) |
| `+86` + secrets missing | Firebase Phone Auth fallback (needs URL scheme / APNs like other dials) |
| `+852` / `+886` / others | Firebase Phone Auth |

**Settings → link phone:** Aliyun custom-token verify would swap UID, so linking an existing account to a mainland `+86` via Aliyun is **not** supported. Sign in with +86, or link a non-+86 number with Firebase Phone Auth.

---

## 5. Smoke tests

### A. Console / DEBUG test number (no real SMS · Aliyun not required)

1. Firebase Console → Authentication → Phone → **Phone numbers for testing** — add `+8613xxxxxxxx` + fixed code (e.g. `123456`). Android built-in DEBUG pair: `+8615014531587` → `123456`.
2. Leave Aliyun secrets **unset** (or Functions not redeployed with secrets) so +86 falls back to Firebase.
3. Run **debug** Android or iOS → dial **+86** → that number → Send → enter the **Console** fixed code.
4. Expect Firebase path (possible reCAPTCHA / Play Integrity / APNs). Login succeeds → Vault sync.

> If company Aliyun secrets **are** already set and Functions redeployed, `+86` hits Aliyun first and will **not** accept the Console test code. Use a non-`+86` dial for Firebase tests, or a real `+86` for Aliyun (§B).

### B. Real company Aliyun +86 (carrier SMS) — both platforms

1. Secrets set + Functions redeployed (§2).
2. Use a real mainland mobile **not** on Firebase “Phone numbers for testing”.
3. Run Android **and/or** iOS → **+86** → national number → Send.
4. Expect **no** Google reCAPTCHA browser; SMS from Aliyun 签名 arrives; enter code → signed in.
5. Confirm Firestore `users/{uid}/entries` writable after login.
6. Cross-check Android + iOS Settings → Cloud sync **UID** for the same E.164 — they must match. Aliyun verify reuses `getUserByPhoneNumber` + `phoneIndex` so both platforms share one `users/{uid}` root.

### C. Non-+86 still Firebase

1. Dial **+886** or **+852** → Send → Firebase Phone Auth.

---

## 6. Post-merge checklist (exact order for Silas)

Do **not** invent credentials. Complete Aliyun Console first, then:

1. **Secrets + deploy** (Windows or Mac — once):
   ```powershell
   cd C:\dev\diaryapp\firebase
   git pull
   firebase use diaryappsilas
   firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_ID
   firebase functions:secrets:set ALIYUN_SMS_ACCESS_KEY_SECRET
   firebase functions:secrets:set ALIYUN_SMS_SIGN_NAME
   firebase functions:secrets:set ALIYUN_SMS_TEMPLATE_CODE
   cd functions
   npm install
   npm run build
   cd ..
   firebase deploy --only functions
   ```
2. **Rebuild Android** (Windows · `C:\dev\diaryapp`):
   ```powershell
   cd C:\dev\diaryapp
   git pull
   ```
   Open `android\` in Android Studio → Build → Generate App Bundle / APK (or Run debug) → install on Redmi / closed-test.
3. **Rebuild iOS** (Mac · `/Users/silasleung/dev/diaryapp`):
   ```bash
   cd /Users/silasleung/dev/diaryapp
   git pull
   ```
   Open `DiaryVault/DiaryVault.xcodeproj` → Xcode Run on physical iPhone (prefer over TestFlight for this check).
4. Smoke §5B on both platforms with a real `+86`.

## Security notes

- OTP codes are **hashed** in Firestore (`aliyunOtpSessions`); 10‑minute TTL; max 5 verify attempts.
- Functions reject non-`+86` numbers on this path.
- AccessKeys stay server-side only (Secret Manager).
