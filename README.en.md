<div align="center">
<img src="docs/free-launcher/banner.png" alt="Free Launcher — Automotive & Motorcycle Android Launcher" width="100%">
<br><br>
<a href="https://github.com/gagortega-collab/free-launcher/releases/latest"><img src="https://img.shields.io/github/v/release/gagortega-collab/free-launcher?color=EF4444&labelColor=0B1320&label=release&style=for-the-badge" alt="Latest release"></a>
<a href="https://github.com/gagortega-collab/free-launcher/releases"><img src="https://img.shields.io/github/downloads/gagortega-collab/free-launcher/total?color=22C55E&labelColor=0B1320&label=downloads&style=for-the-badge" alt="Downloads"></a>
<img src="https://img.shields.io/badge/Android-5.0%2B-38BDF8?labelColor=0B1320&logo=android&logoColor=white&style=for-the-badge" alt="Android 5.0+">
<a href="LICENSE"><img src="https://img.shields.io/github/license/gagortega-collab/free-launcher?color=F59E0B&labelColor=0B1320&label=license&style=for-the-badge" alt="GPL-3.0"></a>
<br><br>
<a href="README.md">Español</a> · <b>English</b> · <a href="https://github.com/gagortega-collab/free-launcher/releases/latest">Download latest APK</a>
</div>

---

**Free Launcher** is a free, ad-free, open-source (**GPL-3.0**) pure-Java Android launcher tailored for automotive head units (such as `1920 × 720` widescreen displays with physical **HMI Commander** knobs) and handlebar-mounted motorcycles (`2246 × 1080` landscape with notch support).

All themes are unlocked, centered on the **Cristal (Liquid Glass)** theme.

## Key Features
- **Hybrid Maps (`Cristal`):** **Google Maps SDK** (dark night-blue style `#0B1320` + live traffic) and **Google Routes API v2** (`TRAFFIC_AWARE` polyline with `> 45 m` & `≥ 20 s` anti-quota guard), with automatic `3 s` hysteresis switching and **OpenStreetMap offline** fallback.
- **Colombia Speed Cameras (`184` cameras):** Offline + monthly GitHub sync ([`fotomultas_co.json`](fotomultas_co.json)) for Bogotá (SIMUR), Cundinamarca, Tolima, and Boyacá. Recycled 5-marker GPU pool within `1000 m`, bearing filter `> 45°`, and pulsing screen-edge HUD alert (`≤ 450 m` amber, `> limit + 3 km/h` or `≤ 50 m` red + optional beep until `+10 m` past).
- **Colombia Pico y Placa:** Offline + GitHub sync ([`pico_y_placa.json`](pico_y_placa.json)) with separate **Car** and **Motorcycle** profiles and animated status pill.
- **Super Mario Bros. 3 (NES) Interactive Speedometer:** Integer-scaled `Nearest Neighbor` pixel-art sprites reacting to GPS/OBD speed (`30 / 55 / 85 / 130 km/h` + Tanooki Statue at red lights).
- **Android Auto-style Messages:** WhatsApp, WhatsApp Business, Telegram, and SMS notifications with a large Liquid Glass floating banner, Spanish TTS read-aloud, native `RemoteInput` quick replies, and a persistent **Messages** panel tab.
- **Car & Motorcycle Adaptive UI:** Compact-screen auto-scaling (`< 7.5"`), `DisplayCutout` notch margins, auto-hidden OBD tab when disconnected, local `.jsonl` session telemetry, and OTA updates from GitHub Releases.

## Attribution & License
Licensed under **[GPL-3.0](LICENSE)**. Forked from **[StradaOS](https://github.com/lordnordic-debug/StradaOS)** (`lordnordic-debug`), which provides the core launcher engine, themes, OBD-II ELM327 monitor, and offline Mapsforge navigation.
