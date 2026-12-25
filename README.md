<h1 align="center">
  <img src="design/ClashFest.png" alt="ClashFest" width="240" />
</h1>

<p align="center">
  <b>Clash Meta (Mihomo)</b> client for <b>Android</b> — phone &amp; Android&nbsp;TV<br />
  Redesigned Home · cleaner subscriptions &amp; nodes · routing tools · safe defaults
</p>

<p align="center">
  <a href="https://nemu-x.github.io/ClashFest/"><b>⬇️ Download</b></a> ·
  <a href="https://github.com/Nemu-x/ClashFest/wiki"><b>📖 Wiki</b></a> ·
  <a href="https://t.me/nemux_dev">Telegram</a> ·
  <a href="https://github.com/Nemu-x/ClashFest/releases">Releases</a> ·
  <a href="https://github.com/Nemu-x/ClashFest/issues">Issues</a> ·
  <a href="ROADMAP.md">Roadmap</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/license-GPLv3-green.svg" alt="License: GPL v3" />
  <img src="https://img.shields.io/badge/platform-Android-3DDC84" alt="Platform: Android" />
  <img src="https://img.shields.io/github/v/release/Nemu-x/ClashFest?display_name=tag" alt="Latest Release" />
  <a href="https://f-droid.org/packages/com.nemu.clashfest.clash.alpha/"><img src="https://img.shields.io/f-droid/v/com.nemu.clashfest.clash.alpha?logo=fdroid" alt="F-Droid" /></a>
  <img src="https://img.shields.io/badge/status-Active%20development-1f8bff" alt="Status: Active development" />
</p>

---

**ClashFest** is an Android client in the **Clash Meta / Mihomo** family — a redesigned Home
experience, cleaner subscription/node flows, routing-focused tools, and practical safety
defaults for everyday use.

> 💬 Questions, bugs, feature requests → **[Telegram (EN / RU)](https://t.me/nemux_dev)** or **[GitHub issues](https://github.com/Nemu-x/ClashFest/issues)**.

---

## Downloads

<a href="https://f-droid.org/packages/com.nemu.clashfest.clash.alpha/"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" alt="Get it on F-Droid" height="80" /></a>

**F-Droid** builds ClashFest from source and, because the build is reproducible, ships the very same APK with the same signature as the downloads below. You can move between the F-Droid and GitHub versions without reinstalling or losing your subscriptions. The F-Droid version is updated by F-Droid and has no built-in update check.

**Latest release — direct downloads** (always point to the newest version; also on the [download page](https://nemu-x.github.io/ClashFest/)):

| Device | Download |
| --- | --- |
| Phone / tablet (64-bit ARM — every phone of the last decade) | [clashfest-alpha-arm64-v8a.apk](https://github.com/Nemu-x/ClashFest/releases/latest/download/clashfest-alpha-arm64-v8a.apk) |
| 32-bit ARM (very old phones, some TV boxes) | [clashfest-alpha-armeabi-v7a.apk](https://github.com/Nemu-x/ClashFest/releases/latest/download/clashfest-alpha-armeabi-v7a.apk) |
| Universal (all ABIs in one, largest) | [clashfest-alpha-universal.apk](https://github.com/Nemu-x/ClashFest/releases/latest/download/clashfest-alpha-universal.apk) |
| x86_64 (emulators, Chromebooks, x86 TV boxes) | [clashfest-alpha-x86_64.apk](https://github.com/Nemu-x/ClashFest/releases/latest/download/clashfest-alpha-x86_64.apk) |
| x86 (32-bit Intel) | [clashfest-alpha-x86.apk](https://github.com/Nemu-x/ClashFest/releases/latest/download/clashfest-alpha-x86.apk) |

Dev builds from the `dev` branch: [dev-latest pre-release](https://github.com/Nemu-x/ClashFest/releases/tag/dev-latest) (debug-signed — installs alongside the release, not over it). All releases & changelog: [Releases](https://github.com/Nemu-x/ClashFest/releases). The app checks for updates itself under **Settings → About & updates**.

## Highlights

| Area | What you get |
|------|----------------|
| **Home** | Active node card, compact subscription actions, circular tab swipe, import from URL / QR / clipboard |
| **Widget** | Home-screen speed widget — live ↑/↓ rate, tap to connect/disconnect (responsive: 1 cell = on/off, wider = live speed) |
| **Modes** | Rule / Global quick switch from Home |
| **Profiles** | Dedicated Profiles tab manager with collapsible proxy groups (with the icons your config sets) + per-profile **read-only config viewer** (YAML highlighting, copy / share) |
| **Proxy chain** | Chain two proxies per profile (first hop → exit) with explicit *save* vs *use-now* and optional YAML preview |
| **Rules & routing** | Dedicated Routing hub, rule snippets, effective rules, app routing (per‑app VPN policy) |
| **DNS & network** | Per-profile DNS / hosts editor, **Block IPv6 (AAAA)** toggle, VPN options, security-oriented toggles |
| **Features** | Safe “every‑day” toggles (unified delay, geodata mode, TCP concurrent) + entry to **Geo Data Source** |
| **Geo Data Source** | Presets for **geox-url** mirrors (same upstream data, different CDN paths), custom URLs, on-device geo DB import; databases are downloaded only when a profile uses them |
| **Desync for services** | YouTube, Discord and others directly, with the strategy chosen by data that really arrived and remembered per network |
| **Browser fingerprints** | Modern (Chrome 155 / Firefox 160) by default, Compatibility for older servers |
| **Subscriptions** | HTTP(S) / `content:` profiles; **`mierus://`** shares parsed via the same pipeline as other URL imports |
| **Updates** | In-app manual update check, merged **About & updates**, Home indicator when an update is available |
| **Quick start** | Quick Settings tile flow with VPN permission handling and one-tap startup |
| **Android TV** | D-pad-friendly layout with focus navigation and a leanback banner — the same app on the big screen |
| **Companion / remote** | Pair a device over LAN via QR and drive ClashFest remotely — the external controller doubles as a **TV remote** |
| **Connections** | Live connections view, a list of connections that could not be opened, resilient snapshot decoding and lower polling load |
| **App** | Dark mode, pure-black (OLED), optional **UI language** (system / EN / RU / ZH), notification & recents options |
| **Look** | **Lumen** design language — obsidian surfaces, single-accent glow, Manrope + Space Grotesk type; sleeping-sloth branding |

## Screenshots

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/home_on.png" /><br /><sub><b>Home — connected</b> — connect orb, mode, active node, live speed</sub></td>
    <td width="50%" align="center"><img src="docs/screenshots/home_off.png" /><br /><sub><b>Home — idle</b> — disconnected state, one-tap connect</sub></td>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/proxy_picker.png" /><br /><sub><b>Nodes</b> — grouped picker with latency, search &amp; protocol chips</sub></td>
    <td width="50%" align="center"><img src="docs/screenshots/profiles.png" /><br /><sub><b>Profiles</b> — subscriptions, proxy groups, per-profile tools</sub></td>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/rule_editor.png" /><br /><sub><b>Rules</b> — intent-style add / edit, DIRECT · REJECT · route to group</sub></td>
    <td width="50%" align="center"><img src="docs/screenshots/routing.png" /><br /><sub><b>Routing</b> — subscription + user rules in effective order</sub></td>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="docs/screenshots/add_profile.jpg" /><br /><sub><b>Import</b> — add a subscription / profile from URL, QR or clipboard</sub></td>
    <td width="50%" align="center"><img src="docs/screenshots/about.jpg" /><br /><sub><b>Settings</b> — about &amp; updates, appearance, language, network</sub></td>
  </tr>
</table>

---

## Roadmap

What we're building next, what's planned, and what's out of scope lives in
**[ROADMAP.md](ROADMAP.md)** — including community feature requests and why some
are or aren't a fit. Have an idea? Open an [issue](https://github.com/Nemu-x/ClashFest/issues).

**Current focus**

- Stability and regression-free releases on top of the redesigned Home
- Routing and profile management polish without breaking upstream compatibility
- Performance and battery optimizations in high-refresh screens
- Localization quality (EN / RU / ZH first, others incremental)
- Post-release cleanup of medium-risk technical debt

---

## Repository layout

| Module | Role |
|--------|------|
| `app/` | Activities, navigation, packaging |
| `common/` | Shared helpers (imports, naming, ping helpers, …) |
| `core/` | JNI bridge, native **Mihomo** integration |
| `design/` | UI, themes, layouts, preference screens |
| `service/` | VPN service, profiles, rule merge / **Geo** presets |

---

## Build

**Requirements**

- Android Studio (or compatible IDE)
- Android SDK + **NDK** as required by the project
- **JDK 21** (required — the native `:hideapi` step fails silently on older JDKs)
- Gradle wrapper (included)

**Debug (default `alpha` flavor)**

```bash
# Linux / macOS
./gradlew assembleAlphaDebug
```

```powershell
# Windows
.\gradlew.bat assembleAlphaDebug
```

---

## Branding

- App icon & README logo: the **sleeping-sloth** mark — part of the same brand family as
  [SlothClash](https://github.com/Nemu-x/SlothClash). Source art: `design/ClashFest.png`
  (with wordmark) · `design/ClashFest_notxt.png` (mark only).
- Screenshots & notes live in `docs/`.

---

## License

Licensed under the **GNU General Public License v3.0**. See `LICENSE` and `NOTICE`.

**Disclaimer** — ClashFest is provided **as-is**, without warranty. Use it responsibly and in
compliance with local law, provider terms, and upstream licenses.

---

## Upstream & related projects

ClashFest builds on the open Clash / Meta stack. If you use or ship derivatives, keep
**copyright and license notices** intact. If ClashFest is useful for you, consider giving the
project a star ⭐

| Project | What it is | Link |
|---------|----------------|------|
| **Clash Meta for Android** | Upstream Android client this tree forked from | [MetaCubeX/ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid) |
| **mihomo** | Clash.Meta core (Go) used under the hood | [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) |
| **Meta rules dat** | Community geo / ruleset data releases (our **Geo Data Source** presets mirror these) | [MetaCubeX/meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat) |
| **Mieru** | UDP port hopping VPN protocol; **mierus://** subscription links are supported as imports | [enfein/mieru](https://github.com/enfein/mieru) |
| **SlothClash (Desktop)** | Companion desktop client in the same ecosystem (Wails · Go · React) | [Nemu-x/SlothClash](https://github.com/Nemu-x/SlothClash) |
| **Documentation** | Mihomo / Meta docs (rules, parsers, …) | [wiki.metacubex.one](https://wiki.metacubex.one/) |
