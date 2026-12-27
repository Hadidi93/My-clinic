# Publishing on Google Play (closed testing first)

Allow about 2 hours of your time, plus Google's waiting times. You need:
a Google account, a payment card (one-time US$25), your ID for Google's
identity check, and the privacy policy (docs/PRIVACY_POLICY.md) reviewed.

> ⚠️ Real patient data only after the legal steps in docs/COMPLIANCE.md and
> the production Supabase project (section 6 below) are done.

> Google raises the Android version that new apps must be made for every year.
> Since 31 August 2026 it is Android 16 (API level 36), which the app uses
> (`targetSdk = 36`). Android 17 is expected from August 2027.

Texts and pictures for the store page are in the `store` folder.

## 1. Create your upload key (once, on your laptop)

The upload key proves that new versions really come from you. Keep it and its
passwords safe (e.g. in a password manager). If you lose it, Google can reset
it, but that takes days.

1. Open **PowerShell** and run (Android Studio includes `keytool`):
   ```powershell
   & "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -v `
     -keystore $HOME\my-clinic-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
   ```
   It asks for a password (twice) and your name/organisation. Use the same
   password when it asks for the key password.
2. Turn the file into text for GitHub:
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\my-clinic-upload.jks")) | Set-Clipboard
   ```
3. GitHub → repository → **Settings → Secrets and variables → Actions → New repository secret**, four times:
   | Name | Value |
   |---|---|
   | `RELEASE_KEYSTORE_BASE64` | paste (Ctrl+V) |
   | `RELEASE_KEYSTORE_PASSWORD` | your password |
   | `RELEASE_KEY_ALIAS` | `upload` |
   | `RELEASE_KEY_PASSWORD` | your password |
4. GitHub → **Actions → CI → Run workflow**. When it finishes, the run has an
   artifact **my-clinic-play-store-bundle** containing `app-release.aab`.
   Download and unzip it: this is the file you upload to Google Play.
   (Each run makes a new version number automatically.)

## 2. Google Play developer account

1. <https://play.google.com/console> → sign up. Choose **Organisation**:
   Google's [Play Console requirements](https://support.google.com/googleplay/android-developer/answer/10788890)
   list health apps, "such as Medical apps", among those that need one. It needs a
   registered business (clinic or company) and its free **D-U-N-S number** from
   Dun & Bradstreet; name and address must match exactly. Read that page before
   you pay: the account type is hard to change afterwards.
2. Pay the US$25 fee, complete identity verification (can take a few days).
3. *Personal* accounts must run a **closed test with at least 12 testers for
   14 days** before they can publish publicly. For organisations this is not
   required, but a closed test with colleagues first is still wise.

## 3. Create the app

1. **Create app** → name *My Clinic*, default language English (add Arabic
   later under *Store listing → Manage translations*), **App**, **Free**.
2. **Policy → App content**, answer each item:
   - **Privacy policy:** a public web address of your policy. Simplest: create
     a page with Google Sites (sites.google.com), paste docs/PRIVACY_POLICY.md,
     publish, copy the link.
   - **App access:** "All or some functionality is restricted" → add a demo
     doctor account (email + password, already approved by an administrator) for
     Google's reviewers, with fake patients only.
   - **Ads:** No ads.
   - **Content rating:** questionnaire → category *Reference, News or Educational*
     / *Utility*; answer "No" to violence etc. Result: Everyone/3+.
   - **Target audience:** 18 and over.
   - **Health apps:** under *Medical*, tick **Healthcare Services and Management**
     (health records, appointments, billing). Not a regulated medical device; the
     required sentence about that is at the top of the store description.
   - **Data safety:** use the answers in section 5.
3. **Store listing**, category *Medical*. Copy from the `store` folder:
   | Field | English | Arabic (*Manage translations → Arabic*) |
   |---|---|---|
   | App name | `title-en.txt` | `title-ar.txt` |
   | Short description | `short-en.txt` | `short-ar.txt` |
   | Full description | `full-en.txt` | `full-ar.txt` |
   | App icon, feature graphic, phone screenshots | `pictures/en` | `pictures/ar` |

   The screenshots are the app's real screens with invented patients. To make them
   again after a change: `./gradlew -Pstore :app:testDebugUnitTest --tests '*StorePictures*'`

## 4. Closed testing

1. **Testing → Closed testing → Create track** (e.g. "Doctors").
2. **Testers:** create an email list with your colleagues' Google accounts (12+).
3. **Create new release** → upload `app-release.aab` → release notes → **Review → Start rollout**.
4. Share the **opt-in link** with testers. They install from Google Play.
5. For each new version: run CI, upload the new `.aab` to the same track.
6. After 14 days with 12+ testers: **Production → Apply for access**, then release.

## 5. Data safety answers

| Question | Answer |
|---|---|
| Does the app collect or share user data? | **Yes, collects.** No sharing with third parties (processors acting for you don't count as sharing) |
| Encrypted in transit? | **Yes** |
| Can users request deletion? | **Yes** (in the app: Profile → Delete my profile, and by email; medical records may be kept as law requires: explain in the policy). Google also asks for a **web link**: publish `store/delete-account-page.md` next to the privacy policy |
| Personal info: name, email, phone, user IDs, other (licence/staff number) | Collected · required · *Account management*, *App functionality* |
| Personal info: address, other (date of birth, national ID, sex) of patients | Collected · optional · *App functionality* |
| Financial info → Other financial info (visit prices, amounts paid and owed; no card or bank details) | Collected · optional · *App functionality* |
| Photos | Collected · optional · *App functionality* (licence photo, clinical photos) |
| Files and docs | Collected · optional · *App functionality* (PDF results) |
| Health and fitness → Health info | Collected · required · *App functionality* |
| App activity → Other actions (access log) | Collected · required · *Fraud prevention, security* |
| Device IDs (push address) | Collected · optional · *App functionality* |
| Location, contacts, payment cards or bank details, messages (SMS/email), web history, audio | **Not collected** |
| Analytics / advertising | **None** |

## 6. Before real patients: production setup

1. A **new Supabase project** (paid plan, EU region) for real data; keep the
   current one for testing with fake data.
2. Run all migrations there (SETUP.md section 2), configure Auth (section 3)
   with a real email sender (SMTP), and re-do section 9 (push) for it.
3. Change the GitHub secrets `SUPABASE_URL` / `SUPABASE_ANON_KEY` to the
   production project before building the release you publish. (Ask me to set
   up a separate "test" build pointing at the test project if you want both.)
4. Work through docs/COMPLIANCE.md with your lawyer.
