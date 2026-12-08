# Remote View (Lite)

Android app that lets one phone **view another phone's screen and hear its microphone**, AnyDesk-style but **view only** (no remote control).

- Every install gets a permanent random **9-digit address** (for example `482 913 056`).
- Enter another device's address and tap **Connect**. The other device gets an **Accept / Reject** request.
- **Trusted devices** with **Unattended access** on skip the Accept step.
- While a device is being viewed, it always shows a **red-dot notification with a Stop button**.
- Works on **Wi-Fi and mobile data** (mobile data needs the free relay set up in step 3).

The APK is built automatically by GitHub Actions, so you don't need Android Studio.

---

## One-time setup (about 15 minutes, all in a web browser)

### 1. Firebase (connection server, free plan)

1. Go to <https://console.firebase.google.com>. Click **Create a project** and name it, for example `remoteview`. Google Analytics is not needed.
2. **Turn on anonymous sign-in:** go to **Build → Authentication → Get started → Sign-in method → Anonymous**, then **Enable** and **Save**.
3. **Create the database:** go to **Build → Realtime Database → Create database**.
   - Pick the location nearest to you (for example **Singapore**).
   - Choose **Start in locked mode**.
4. **Add the security rules:** in the database's **Rules** tab, delete everything, paste the contents of [`database.rules.json`](database.rules.json), and click **Publish**.
5. **Register the Android app:** go to **Project settings (gear icon) → Your apps → Android icon**.
   - Package name: `com.remoteview.lite`
   - Click **Register app**, then **Download google-services.json**. You can skip the remaining wizard steps.
   - Do this *after* step 3, so the file includes the database address.

### 2. GitHub secrets

In this repository, go to **Settings → Secrets and variables → Actions → New repository secret** and add:

| Secret name | Value |
|---|---|
| `GOOGLE_SERVICES_JSON` | The whole content of `google-services.json` (open it in Notepad, select all, copy, paste) |
| `SIGNING_KEYSTORE_BASE64` | The text from `SIGNING_KEYSTORE_BASE64.txt`, provided separately. This keeps the same signing key so new builds install over the old app. |
| `TURN_URLS` | See step 3 |
| `TURN_USERNAME` | See step 3 |
| `TURN_PASSWORD` | See step 3 |

### 3. Free relay server (needed for mobile data)

Mobile networks usually block direct phone-to-phone connections, so the video has to go through a relay (TURN) server. Metered's **Open Relay** has a free tier.

1. Sign up at <https://dashboard.metered.ca/signup> and choose the **Free** plan.
2. Open the **TURN Server** page, click **Add credential**, then **Show ICE Servers Array**.
3. Fill in the secrets from what it shows:
   - `TURN_URLS`: every `turn:` and `turns:` URL from the list, separated by commas, for example
     `turn:standard.relay.metered.ca:80,turn:standard.relay.metered.ca:80?transport=tcp,turn:standard.relay.metered.ca:443,turns:standard.relay.metered.ca:443?transport=tcp`
   - `TURN_USERNAME`: the `username` value
   - `TURN_PASSWORD`: the `credential` value

The relay is only used when a direct connection isn't possible. Screen sharing at this app's quality uses roughly 0.3 to 0.5 GB per relayed hour.

### 4. Build the APK

- Go to the **Actions** tab, open **Build APK**, and click **Run workflow**. Every push to `main` also starts a build.
- After 5 to 8 minutes, open the repository's **Releases**. The **latest** release contains **`RemoteView.apk`**.
- If you change a secret later, run the workflow again to get a new APK.

### 5. Install on both phones

Download `RemoteView.apk` on the phone, open it, and allow **Install unknown apps** for your browser or file manager when Android asks.

---

## Using the app

**On the phone that will be viewed:**
1. Open the app. On the **Connect** tab, tap **Allow** for every item under *Permissions for being viewed*.
2. Share the 9-digit address shown at the top.
3. When a request arrives, tap **Accept**, then tap **Start** on Android's screen-sharing dialog.
4. *(Optional)* Turn on unattended access: on the **Trusted** tab, add the viewer's address and switch on **Unattended access**. You can also tick **Add to trusted devices** on a request.

**On the viewing phone:** type the other phone's address and tap **Connect**. Use **Mute audio** or **Disconnect** at the bottom of the screen.

## How "unattended" works on Android (limits set by Android)

- Android **always** shows its own "Start recording or casting?" dialog before screen sharing, and the permission can't be saved between sessions (Android 14+). For trusted devices the app skips its own Accept step, but **someone still has to tap Start** on the viewed phone.
- The microphone starts together with the screen share. Android doesn't allow it to start silently from the background.
- Android adds its own **screen-cast icon** and **green microphone dot** during a session. No app can hide these.
- Status-bar icons are drawn in a single colour by Android. The session dot is red in the notification shade, but on most phones it is white in the top bar.

## Project layout

```
app/src/main/java/com/remoteview/lite/
  net/Signaling.kt        Firebase: addresses, requests, SDP/ICE exchange
  net/Rtc.kt              WebRTC setup (STUN + TURN), audio module
  service/StandbyService  Background listener for incoming requests
  service/ShareService    Screen + microphone capture and streaming (red-dot notification)
  ui/MainActivity         Connect / Trusted / Settings tabs
  ui/IncomingActivity     Accept / Reject screen
  ui/ViewerActivity       Remote screen viewer
database.rules.json       Firebase security rules
.github/workflows/build.yml  Builds the APK on GitHub
```

Tech: Kotlin, Jetpack Compose, WebRTC (`io.getstream:stream-webrtc-android`), Firebase Realtime Database and anonymous Auth. Min Android 8.0 (API 26), target API 35.
