# PocketNAS Android

Turn a spare Android smartphone into a lightweight, self-hosted personal cloud / NAS server with a companion Android client app.

This repository contains **two** Android apps that work together:

| App | Package | Latest Version | Role |
| --- | --- | --- | --- |
| **PocketNAS Server** (`app/`) | `com.pocketnas` | `0.4.0` (`versionCode 7`) | Runs an ultra-lightweight HTTP server directly on the host phone (`:8080`) |
| **Vijendra Client** (`client-app/`) | `com.vijendra.client` | `1.2.0` (`versionCode 6`) | Companion client with mDNS auto-discovery, WebView UI, downloads, and health alerts |

---

## Resources

- [Download PocketNAS Server 0.4.0](https://github.com/vijendra-lodhi/pocketnas-android/releases/download/v0.4.0/PocketNAS-v0.4.0.apk) for each phone sharing files.
- [Download Vijendra Client 1.2.0](https://github.com/vijendra-lodhi/pocketnas-android/releases/download/v0.4.0/Vijendra-Client-v1.2.0.apk) for the phone accessing them.
- [Release notes and SHA-256 checksums](https://github.com/vijendra-lodhi/pocketnas-android/releases/tag/v0.4.0)

Update both apps. The server provides the web interface. These sideload builds use the same local Android debug certificate as the previous APKs.

## Connecting multiple phones

1. On each server, tap **Network name** and choose a distinct label such as Kitchen or Studio. The name is visible on the network and independent of your login. Save credentials and start each server.
2. Join the same Wi-Fi network, or turn on the client phone’s hotspot and connect both servers to it. Internet access and port forwarding are unnecessary for local connections.
3. Open **Remote** in the client. Choose a name and address, then enter that device’s username and password. Return to **Remote** to switch devices. The client displays one server at a time and keeps separate sessions for different hosts. Health alerts monitor the selected server.
4. If a server is missing, tap **Rescan** or enter its displayed Wi-Fi address. Discovery uses mDNS and short IPv4 broadcasts on UDP 38080. File access uses TCP 8080. Guest networks and some hotspots isolate devices, which can prevent connections even by address.

**Hide app** moves the server screen to the background. Open PocketNAS from the launcher or tap **Show app** on the server notification. **Stop server** stops sharing and disables automatic restart until you start it again.

## Message previews

With the server owner’s permission, open **Messages → WhatsApp → Raju** to see the cached previews for Raju in chronological order. Instagram and Snapchat have separate lists. Back moves up one level. Refresh loads new previews. Clear removes all cached previews for everyone signed in.

Android supplies the notification text and sender details. The server holds up to 100 previews in memory across all apps. It cannot retrieve chat history, hidden content, or messages that never produced a notification. Identical display names in the same app can share a thread.

## What It Can Do

### PocketNAS Server (`app/`)
- **Self-hosted HTTP/1.1 Server**: Built directly on Kotlin `ServerSocket` with zero heavy server frameworks for low RAM and battery usage.
- **File Browsing & Management**: Full internal storage browsing (`/api/browse`), category views (`images`, `videos`, `audio`, `docs`, `downloads`, `recent`), and file uploads (`/api/upload`) with duplicate-name protection.
- **Smooth Media Streaming**: Supports HTTP `Range` requests (`206 Partial Content`) so videos and audio seek cleanly.
- **Authentication & Persistent Sessions**: Username + password login (minimum 8 characters), `HttpOnly; SameSite=Strict` session cookies persisted across restarts/reboots, per-IP brute-force rate limiting (`429`), and `POST` `Origin` validation for both `http://` and `https://`.
- **Optional Notification Bridge**: Opt-in `NotificationListenerService` that stores the latest 100 notification previews in memory (filters group summaries and deduplicates repeats) grouped by app and sender in the client UI.
- **Background Reliability**: Foreground service (`specialUse`), optional auto-start on boot (`RECEIVE_BOOT_COMPLETED`), battery-optimization exemption guidance, and a configurable **11 PM – 2 AM** background sync window (`/api/sync-window`).
- **Shared Profile**: Synchronized display name and avatar across server and signed-in clients (`/api/profile`).
- **Installed Apps Inventory**: Lists user-installed apps with package name, version, and APK size (`/api/apps`).
- **Remote / Static IP Toggle**: Includes an **Allow internet / static IP access** switch (`KEY_ALLOW_REMOTE`) in addition to local Wi-Fi and Tailscale (`100.64.0.0/10`) support.

### Vijendra Client (`client-app/`)
- **Automatic LAN Discovery**: Finds servers using local UDP discovery and Android NSD / mDNS (`_pocketnas._tcp.`).
- **Flexible Server Addresses**: Accepts LAN IPs, static public IPv4 addresses, custom `IP:port`, domain names, Tailscale `100.x.x.x` addresses, and `http(s)://` URLs.
- **Modern Web UI**: Dark/light themes (pitch-black dark mode + translucent light mode), animated `Vijendra` logo, 3-column home grid, touch-friendly swipe sidebar, built-in media viewer, and 3-level **Messages** view (App → Sender → Chat thread with unread badges).
- **Silent Session Restore**: Restores valid sessions automatically on app launch without forcing repeated logins.
- **Background Health Alerts**: Opt-in `JobScheduler` checks against `/api/health` (works with Wi-Fi for LAN IPs and general internet / cellular for public IPs & domains, including chunked transfer responses).
- **Native Downloads & Uploads**: Integrates Android `DownloadManager` (with session cookie) and file chooser for uploads.

---

## Technologies Used

- **Language**: Kotlin (JVM 17)
- **Platform**: Android SDK (`minSdk 29` / Android 10, `compileSdk 35`, `targetSdk 35`)
- **Build System**: Gradle 8.7 (Kotlin DSL), Android Gradle Plugin 8.5.0, R8 minification & resource shrinking (`home` build type)
- **UI**: AndroidX AppCompat, Material Components 1.12.0, Android System WebView, HTML5 / CSS3 / Vanilla JavaScript
- **Networking**: Pure Kotlin `java.net.ServerSocket`, HTTP/1.1 with Range (`206 Partial Content`), Android `NsdManager` (mDNS/DNS-SD), `HttpURLConnection`
- **Background & System APIs**: Foreground Service (`specialUse`), `BroadcastReceiver` (`BOOT_COMPLETED`), `JobScheduler`, `NotificationListenerService`, `DownloadManager`, `SharedPreferences`
- **Persistence & Formats**: JSON (`org.json`), Base64 JPEG avatars, local filesystem storage

---

## Architecture

```text
+--------------------------+        HTTP / Range 206         +--------------------------+
|     Vijendra Client      | <-----------------------------> |     PocketNAS Server     |
|  (Android System WebView |    LAN / Static IP / Domain /   |  (TinyHttpServer :8080)  |
|   + NSD + JobScheduler)  |     Tailscale / HTTPS Proxy     |  + NotificationBridge   |
+--------------------------+                                 +--------------------------+
                                                                        |
                                                                 Internal Storage
                                                                (PocketNAS/, etc.)
```

---

## Key API Endpoints

| Endpoint | Method | Auth | Purpose |
| --- | --- | --- | --- |
| `/api/health` | `GET` | No | Readiness probe (`{"service":"PocketNAS","ready":true}`) |
| `/api/login` | `POST` | No | Authenticate with `{ "name", "pin" }` and set session cookie |
| `/api/logout` | `POST` | Optional | End current session and clear cookie |
| `/api/status` | `GET` | Yes | Storage totals, permissions, profile version, remote/sync flags |
| `/api/sync-window` | `GET` | Yes | Night window (`23:00–02:00`) status for background backups |
| `/api/profile` | `GET`, `POST` | Yes | Read or update shared `displayName` and `photo` |
| `/api/browse?path=/` | `GET` | Yes | List directory contents inside shared storage |
| `/api/category?type=...` | `GET` | Yes | List up to 200 files by category (`images`, `videos`, `audio`, `docs`, `downloads`, `recent`) |
| `/api/apps` | `GET` | Yes | List non-system installed apps |
| `/api/notifications` | `GET` | Yes | Return latest cached notification previews (when enabled) |
| `/api/notifications/clear` | `POST` | Yes | Clear cached notification previews |
| `/api/upload` | `POST` | Yes | Stream a file upload (`X-File-Name`, `X-Target-Folder-Encoded`) |
| `/files/<path>` | `GET` | Yes | Download or stream files with HTTP `Range` (`206`) support |

---

## Getting Started

### Server Setup
1. Install **PocketNAS Server** on the spare Android phone.
2. Grant **All Files Access** (to share internal storage), disable battery optimization, and enable **Auto-start after reboot**.
3. Save a username and a unique password (**8+ characters**).
4. Leave **Allow internet / static IP access** enabled only if you plan to connect remotely.
5. Tap **Start Server**. The app displays the server's LAN address (`http://<ip>:8080`).

### Client Setup
1. Install **Vijendra Client** on your phone.
2. Pick the server discovered automatically on Wi-Fi, **or** enter:
   - Local Wi-Fi IP: `192.168.1.20`
   - Static public IP: `203.0.113.10` or `203.0.113.10:8080`
   - Custom port: `http://203.0.113.10:9090`
   - Tailscale: `100.x.x.x`
   - Domain / HTTPS tunnel: `https://nas.example.com`
3. Sign in with the exact username and password saved in **PocketNAS Server**.

---

## Building From Source

Requirements: **JDK 17**, **Android SDK 35** (`minSdk 29`), **Gradle 8.7**.

```bash
# Build PocketNAS Server (optimized home APK)
gradle assembleHome

# Build Vijendra Client (optimized home APK)
gradle -p client-app assembleHome
```

Output APKs are generated at:
- `app/build/outputs/apk/home/app-home.apk`
- `client-app/app/build/outputs/apk/home/app-home.apk`

> Note: The `home` build type uses the local debug keystore so sideloaded updates share the same certificate. For public distribution, configure your own release signing key.

---

## Regression tests

Run the following from the repository root with Node.js and the Kotlin compiler installed.

```bash
node --test tests/messages.test.js
kotlinc app/src/main/java/com/pocketnas/ChatTitle.kt tests/ChatTitleTest.kt -include-runtime -d /tmp/pocketnas-chats.jar
java -jar /tmp/pocketnas-chats.jar
```

## Security Notes

- Plain `http://` traffic (including credentials and session cookies) is **unencrypted**. Use HTTP only on trusted private networks.
- If exposing the server over the internet via a **static public IP** or domain, placing it behind an **HTTPS reverse proxy / TLS tunnel** is strongly recommended.
- Leave **Notification Access** disabled on shared family devices unless everyone signed in should be able to view cached notification previews.

---

## License

Copyright © 2026 Vijendra Lodhi. **All Rights Reserved.**  
See [LICENSE](LICENSE) for details. No copying, modification, redistribution, or use is permitted without prior written permission.
