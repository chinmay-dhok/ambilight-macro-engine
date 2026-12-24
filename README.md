# Ambilight Macro Engine

An ultra-low-latency, ambient room lighting synchronization system designed for **Android TV (Google TV)**. It samples TV screen video zones in real-time and dynamically synchronizes color palettes across **WiZ local smart bulbs (UDP)** and a **Wipro smart tubelight (Cloud Run + Tuya OpenAPI)**.

Features smart **DRM detection** with automatic pastel fallback, **scene modes**, and **adaptive performance tuning** for zero-impact playback.

![Google Home TV Dashboard](android/app/src/main/res/drawable/banner.png)

---

## Architecture Overview

```
 ┌─────────────────────────────────────────────────────────────┐
 │                      Android TV (Google TV)                 │
 │  ┌───────────────────────────────────────────────────────┐  │
 │  │      AmbiCaptureService (MediaProjection)             │  │
 │  │   - Resolution: 320x180 (Zero TV GPU/VRAM Overhead)   │  │
 │  │   - Channel-Based Dispatch (Zero GC Coroutine Spam)   │  │
 │  │   - DRM Detection → Pastel Fallback                   │  │
 │  │   - VirtualDisplay Health Monitor + Auto-Recovery      │  │
 │  │   - Letterbox Cropping (14% - 86% safe active area)   │  │
 │  │   - Saturation / Vibrancy Boost (+45% in HSV space)   │  │
 │  └───────────────┬───────────────────────────┬───────────┘  │
 └──────────────────┼───────────────────────────┼──────────────┘
                    │ Local Wi-Fi (UDP :38899)  │ HTTPS (POST /scene/sync)
                    ▼                           ▼
 ┌──────────────────────────────────────┐  ┌──────────────────────────────────────┐
 │          Local WiZ Bulbs             │  │     GCP Cloud Run Macro Engine       │
 │ - Balcony Light : 192.168.1.101 (Left) │  │  FastAPI + Async Tuya OpenAPI v2     │
 │ - Bedroom Spot  : 192.168.1.102 (Right)│  │  - Tuya v2 StringToSign HMAC-SHA256  │
 │ - Desk Lamp     : 192.168.1.103 (Bot) │  │  - Auto-converts RGB to HSV (v2)     │
 │ - Delta Filter  : Δ >= 10, 1.5s beat │  │  - Powers on bulb (`switch_led`)     │
 │ - Cached InetAddress (no DNS/frame)  │  │  - Async OkHttp (fire-and-forget)    │
 └──────────────────────────────────────┘  └──────────────────┬───────────────────┘
                                                              │ Tuya OpenAPI v2
                                                              ▼
                                                   ┌──────────────────────┐
                                                   │   Wipro Smart Tube   │
                                                   │ (Full Screen Average)│
                                                   └──────────────────────┘
```

---

## Smart Light Network Mapping

| Device | Zone | Protocol / Target | Payload / Method |
|---|---|---|---|
| **Balcony Light** | Left Screen Edge (18% width) | Local UDP (`192.168.1.101:38899`) | `{"method":"setPilot","params":{"r":..,"g":..,"b":..,"dimming":100}}` |
| **Bedroom Spot** | Right Screen Edge (18% width) | Local UDP (`192.168.1.102:38899`) | `{"method":"setPilot","params":{"r":..,"g":..,"b":..,"dimming":100}}` |
| **Desk Lamp** | Bottom Screen Edge (Above Black Bar) | Local UDP (`192.168.1.103:38899`) | `{"method":"setPilot","params":{"r":..,"g":..,"b":..,"dimming":100}}` |
| **Wipro Tubelight** | Full Screen Room Macro Average | Cloud Run (`/scene/sync`) | `{"r":..,"g":..,"b":..}` -> Tuya `colour_data_v2` |

---

## Features & Performance Optimizations

1. **Zero TV Lag & YouTube Stuttering Fix:**
   * Downscales screen mirror to **320x180** (230 KB per frame vs 3.7 MB at 720p). 
   * TV hardware video decoders and SurfaceFlinger compositor run with zero stutter or frame drops during 4K/HDR YouTube playback.

2. **Channel-Based Dispatch (v2 — Zero GC Pressure):**
   * Single persistent dispatcher coroutine reads from a `Channel<ExtractedZones>` instead of spawning a new coroutine per frame.
   * Eliminates ~8 coroutine object allocations/second and associated garbage collection pauses.
   * All 3 WiZ UDP sends are parallelized within the dispatcher.

3. **Smart DRM Detection & Pastel Fallback:**
   * `DrmDetector` analyzes a sliding window of frames to distinguish DRM-blocked black screens from legitimate dark movie scenes.
   * When DRM is detected (Netflix, Crunchyroll, protected YouTube), lights transition to **soft pastel colors derived from the last known good palette** instead of going black.
   * The pastel hues gently drift over time, maintaining ambient lighting related to the video's color profile.

4. **Fully Async Cloud Run Dispatch:**
   * OkHttp `enqueue()` (fire-and-forget) replaces blocking `execute()` calls.
   * Eliminates IO thread contention with the TV's video decoder pipeline.
   * Thread-safe rate limiting via `AtomicInteger`/`AtomicLong` (no locks or `withContext` overhead).

5. **VirtualDisplay Health Monitoring:**
   * Detects frame stalls (no `acquireLatestImage()` for 5+ seconds).
   * Automatically tears down and recreates the VirtualDisplay without re-prompting for permissions.
   * Up to 3 retry attempts before giving up.

6. **Buffer Leak & Capture Freeze Prevention:**
   * `ImageReader` configured with 4 triple-buffering images.
   * Every acquired image is strictly recycled inside a guaranteed `try { ... } finally { image.close() }` block, preventing frame freezes.

7. **Movie Letterbox Black-Bar Cropping:**
   * Widescreen (2.39:1 / 16:9) movie black bars (top/bottom 14%) are dynamically cropped out so desk and edge lights never sample pure black.

8. **Vibrancy & Saturation Boosting:**
   * Raw video pixel averages are boosted by +45% in HSV space with a 20% minimum brightness floor, preventing muddy brown/grey lighting.

9. **WiZ Delta Smoothing with Cached DNS:**
   * Throttled to ~8 FPS with a $\Delta \ge 10$ threshold and 1.5s heartbeat to prevent ESP8266 microcontroller Wi-Fi buffer congestion.
   * Pre-cached `InetAddress` objects eliminate per-frame DNS lookups.

10. **Google Home TV Dashboard v2:**
    * Google TV dark slate styling with premium glassmorphism card effects.
    * **DRM Status Indicator**: Shows capture state (Active/DRM Detected/Dark Scene).
    * **Scene Mode Selector**: Full Sync, Movie, Gaming, Relax presets.
    * **Performance Mode Toggle**: Balanced (8 FPS) or High Perf (4 FPS) capture.
    * **Per-Device Status**: Live hex color readout on each device card.
    * **D-Pad Accessible Logs**: Properly focusable log toggle and scrollable console.
    * Interactive device cards with live glowing color orbs.
    * **1-Click Test Buttons:**
      * `[ ⚡ Test All Lights ]`: Pulses all 4 smart lights without requiring screen permissions.
      * `[ ☁ Ping Cloud Run ]`: Directly tests Cloud Run and prints HTTP latency.

---

## Repository Structure

```
├── .github/
│   └── workflows/
│       └── android.yml         # GitHub Actions CI for automatic APK builds
├── android/                    # Android TV (Google TV) Native Application
│   ├── app/
│   │   ├── build.gradle.kts    # App build configuration (minSdk 29, targetSdk 33)
│   │   └── src/main/
│   │       ├── AndroidManifest.xml # TV Leanback launcher banner & permissions
│   │       ├── java/com/smarthome/ambilight/
│   │       │   ├── MainActivity.kt        # Google Home TV dashboard UI & D-pad controls
│   │       │   ├── AmbiCaptureService.kt  # MediaProjection background service (v2: Channel-based)
│   │       │   ├── DrmDetector.kt         # Smart DRM detection & pastel fallback engine
│   │       │   ├── ZoneExtractor.kt       # Subsampled RGB extraction & vibrancy boost
│   │       │   ├── WizUdpDispatcher.kt    # Local Wi-Fi UDP light controller (cached DNS)
│   │       │   └── CloudRunDispatcher.kt  # Async Cloud Run HTTP scene sync client
│   │       └── res/                       # TV layout, drawables, banner & launcher icons
├── backend/                    # Cloud Run Macro Engine (Python FastAPI)
│   ├── Dockerfile
│   ├── main.py                 # /scene/sync & /health endpoints
│   ├── tuya_client.py          # Tuya OpenAPI v2 client with HMAC-SHA256 signing
│   ├── color_utils.py          # RGB to Tuya colour_data_v2 {h,s,v} converter
│   └── requirements.txt
├── deploy/
│   └── deploy.sh               # Cloud Run & Secret Manager deployment script
├── .gitignore
└── README.md
```

---

## Getting Started

### 1. Build and Install Android TV App

#### Option A: Download Pre-built APK from GitHub Actions
1. Go to the repository **Actions** tab on GitHub.
2. Select the latest **Build Android APK** workflow run.
3. Download the `AmbilightMacroEngine-APK` artifact and extract `app-debug.apk`.
4. Sideload onto your Android TV using USB or a network file manager (e.g. File Commander / Send Files to TV).

#### Option B: Build Locally
```bash
cd android
./gradlew assembleDebug
# The output APK will be located at:
# android/app/build/outputs/apk/debug/app-debug.apk
```

---

### 2. Deploy Cloud Run Backend

Prerequisites: Google Cloud SDK (`gcloud`) installed and authenticated.

```bash
cd deploy
chmod +x deploy.sh
./deploy.sh
```

Or deploy directly via `gcloud`:
```bash
gcloud run deploy ambient-macro-engine \
  --source ./backend \
  --region asia-south1 \
  --project your-gcp-project-id \
  --allow-unauthenticated
```

---

## DRM Content & Limitations

> **Note:** Streaming apps (Netflix, Crunchyroll, YouTube Premium) use Widevine L1 DRM with hardware-protected video surfaces. Android's `MediaProjection` API **cannot** capture these secure surfaces by design. When DRM content is detected, the app automatically switches to a **soft pastel ambient glow** derived from the last captured color palette.
>
> For full ambilight during DRM-protected content, consider an **HDMI capture card** setup (HDMI Splitter → USB Capture Card → Raspberry Pi running Hyperion/HyperHDR).

---

## License
MIT License. Created by Chinmay Dhok.
