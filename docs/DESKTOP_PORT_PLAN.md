# Windows & Linux Desktop Port Plan

## Why a Desktop port is straightforward

The core AI agent runtime has almost no Android dependencies (audited in `0.9.9-mod.2`):

| Package | Android dependencies remaining | Desktop replacement |
|---|---|---|
| `llm/` | **None** (`StreamTrace` now uses `System.nanoTime()`) | Ready to share as-is |
| `prompt/` | Only `DeviceInfoProvider.kt` | Implement JVM `DesktopDeviceInfoProvider` (OS, arch, hostname, locale, battery if laptop) |
| `net/` | Check `OkHttpClientProvider` (pure JVM) | Ready to share as-is |
| `mcp/` | `android.util.Log`, `android.net.Uri` (`McpSignIn.kt`); Base64 already migrated to `java.util.Base64` | SLF4J/stderr logger + `java.net.URI` + loopback `http://127.0.0.1:<port>/oauth` server for OAuth |
| `conversation/` | `android.util.Log`, `BackgroundWorkService.kt` (Android foreground service); `GeneratedImages` already uses `java.util.Base64` | Tiny logger interface + no-op keep-alive on desktop |
| `data/settings/SecretCipher.kt` | `AndroidKeyStore` | OS keychain (`DPAPI` / Credential Manager on Windows, `libsecret` / Keyring on Linux, encrypted fallback file) |
| `data/db/` | Room Android | Room KMP / SQLite JVM (`sqlite-bundled`) or Exposed/SQLite JDBC |
| `system/shell/` | PRoot / Shizuku / Termux | Native `powershell.exe` / `pwsh` on Windows, `/bin/sh` / `$SHELL` on Linux |
| `system/python/` | Chaquopy | Native `python3` / `python` subprocess in isolated venv/workdir (fixes security isolation too) |
| `system/control/` | `AccessibilityService` | Optional platform adapters (Windows UI Automation / Linux AT-SPI2 / xdotool) or disabled by default |
| `ui/` / `feature/` | Jetpack Compose + Material 3 Expressive | Compose Multiplatform Desktop (`compose.desktop.currentOs`) |

## Target Gradle layout

```text
MD3-Agent/
├── core/        # pure Kotlin/JVM: llm, net, prompt contracts, mcp, conversation, tools contracts
├── app/         # Android app (existing APK, dev.huecoder.md3agent.mod)
└── desktop/     # Compose Multiplatform Desktop app (Windows .msi/.exe & Linux .AppImage/.deb)
```

## Recommended execution order

1. Extract `:core` (pure Kotlin/JVM) with a minimal `Logger` interface and `PlatformInfo` interface; move `llm/`, `net/`, `prompt/` (minus `DeviceInfoProvider`), `mcp/` (minus Android OAuth redirect), and `conversation/` (minus `BackgroundWorkService`).
2. Add `:desktop` using Compose Multiplatform Desktop, JVM `HttpClientProvider`, local SQLite database, native shell tool, native `python3` tool, and desktop secret storage.
3. Build shared chat UI screens (chat list, message timeline, markdown/code/LaTeX, model picker, settings, MCP, skills, memory) in desktop window layout with keyboard shortcuts and system tray support.
4. Package Windows (`.msi` / portable `.zip`) and Linux (`.AppImage` / `.deb`) installers via GitHub Actions matrix.
