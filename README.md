# PocketNAS Android

Turn a spare Android smartphone into a lightweight, self-hosted personal cloud / NAS server with a companion Android client app.

This repository contains **two** Android apps that work together:

| App | Package | Latest Version | Role |
| --- | --- | --- | --- |
| **PocketNAS Server** (`app/`) | `com.pocketnas` | `0.3.4` (`versionCode 6`) | Runs an ultra-lightweight HTTP server directly on the host phone (`:8080`) |
| **Vijendra Client** (`client-app/`) | `com.vijendra.client` | `1.1.3` (`versionCode 5`) | Companion client with mDNS auto-discovery, WebView UI, downloads, and health alerts |

---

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
- **Automatic LAN Discovery**: Scans local Wi-Fi via Android NSD / mDNS (`_pocketnas._tcp.`).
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

## Security Notes

- Plain `http://` traffic (including credentials and session cookies) is **unencrypted**. Use HTTP only on trusted private networks.
- If exposing the server over the internet via a **static public IP** or domain, placing it behind an **HTTPS reverse proxy / TLS tunnel** is strongly recommended.
- Leave **Notification Access** disabled on shared family devices unless everyone signed in should be able to view cached notification previews.

---

## License

Copyright © 2026 Vijendra Lodhi. **All Rights Reserved.**  
See [LICENSE](LICENSE) for details. No copying, modification, redistribution, or use is permitted without prior written permission.
