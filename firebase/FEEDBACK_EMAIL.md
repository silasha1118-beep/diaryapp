# Settings「意見提供」— feedback email (Cloud Function)

No EmailJS / Trigger Email extension in this project. Delivery uses an existing **Firebase Cloud Function** (`asia-east1`) plus **Gmail SMTP** (nodemailer).

| Piece | Detail |
|-------|--------|
| Callable | `submitAppFeedback` |
| Recipient | `silasha1118@gmail.com` (**server only** — never in app UI / strings / client code) |
| Store | Firestore `appFeedback/{id}` (Admin SDK; clients cannot read) |
| Auth | Optional — signed-out users may submit |

Clients (Android + iOS) only call the callable with `{ message, platform, appVersion }`. They never see or open `mailto:`.

---

## 1. Gmail App Password (once)

1. Sign in to Google as **`silasha1118@gmail.com`** (not QQ).
2. Enable 2-Step Verification if needed: [Google Account → Security](https://myaccount.google.com/security).
3. Create an **App Password**: [App passwords](https://myaccount.google.com/apppasswords) → Mail → generate → copy the 16-character password.
4. Keep it off git / APK / IPA / chat.

---

## 2. Firebase secret + deploy

Project: **`diaryappsilas`**. Region: **`asia-east1`**. Blaze required.

**Windows PowerShell:**

```powershell
cd C:\dev\diaryapp\firebase
firebase use diaryappsilas
firebase functions:secrets:set FEEDBACK_GMAIL_APP_PASSWORD
# paste the App Password, Enter

cd functions
npm install
npm run build
cd ..
firebase deploy --only functions:submitAppFeedback
# or full: firebase deploy --only functions
```

**Mac:**

```bash
cd /Users/silasleung/dev/diaryapp/firebase
firebase use diaryappsilas
firebase functions:secrets:set FEEDBACK_GMAIL_APP_PASSWORD
# paste the App Password, Enter

cd functions
npm install
npm run build
cd ..
firebase deploy --only functions:submitAppFeedback
```

Gen2 deploy fails if the bound secret does not exist yet — set the secret **before** the first deploy of `submitAppFeedback`.

---

## 3. Emulator (optional)

```bash
# firebase/functions/.env
FEEDBACK_GMAIL_APP_PASSWORD=xxxx xxxx xxxx xxxx
```

Never commit real values. Production uses Secret Manager only.

---

## 4. Verify

1. Rebuild Android / iOS from `main` after merge.
2. Settings → **意見提供** → write a short note → **提交**.
3. Inbox: `silasha1118@gmail.com` subject `[DiaryVault 意見] …`.
4. Console → Firestore → `appFeedback` → new doc with `emailStatus: "sent"`.

If the secret is missing, the callable returns `failed-precondition` and the client shows the generic send-error copy (still no address in UI). The Firestore doc may exist with `emailStatus: "failed"`.

---

## Why not mailto / EmailJS / extension?

- **mailto** depends on a mail app and exposes the address in the URL.
- **EmailJS** is fine later, but this repo already runs Cloud Functions; SMTP secret stays server-side.
- **Firebase “Trigger Email” extension** was not installed; adding nodemailer on the existing Functions stack is the smallest reliable path.
