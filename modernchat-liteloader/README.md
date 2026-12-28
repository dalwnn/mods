# Modern Chat (LiteLoader 1.12.2)

A lightweight Minecraft **1.12.2 LiteLoader** mod that brings modern (1.13+ / 1.19+) chat UX to 1.12.2, compatible with both vanilla LiteLoader and Forge + LiteLoader.

## Features

- **Live 1.13+ Command Suggestion Popup:** Automatically displays a scrollable 10-row dark suggestion box above the current word as you type `/` commands (debounced to avoid packet spam, with instant local filtering while typing within a word). No more vanilla chat spam when pressing Tab.
- **Inline Grey Ghost Preview:** Shows the remaining text of the highlighted suggestion in grey right inside the chat input bar.
- **Full Mod & Server Command Support:** Integrates with vanilla server commands, server plugins, LiteLoader client commands (e.g. `clientcommands-liteloader`), and Forge `ClientCommandHandler` commands. Also completes online player names in regular chat on `Tab`.
- **Persistent Sent History:** Keeps your sent chat & command history across disconnects/relogs and saves the last 200 entries to `.minecraft/command_history.txt` across game restarts (deduplicated).
- **Non-Destructive Navigation:**
  - `Up` / `Down`: Navigates the suggestion popup when open (never overwrites what you're typing). When the popup is closed, browses sent history while preserving both your current draft **and** any in-session edits to recalled commands.
  - `Tab` / `Shift + Tab`: Accepts or cycles through suggestions cleanly.
  - `Esc`: Closes the suggestion popup first without closing chat or discarding your text; press `Esc` again to close chat.
  - **Mouse:** Hover to highlight, left-click to insert, scroll wheel to scroll the suggestion list.

## Installation

1. Install **LiteLoader 1.12.2** (standalone or chained with Forge 1.12.2).
2. Download the `.litemod` file from **Releases**.
3. Place it into your `.minecraft/mods/` (or `.minecraft/mods/1.12.2/`) folder.

## Building from Source

Requires a **Java 8 JDK**.

```bash
chmod +x gradlew
./gradlew build
```

On Windows PowerShell (with Java 8 installed):
```powershell
$env:JAVA_HOME = "C:\Path\To\jdk-8"
& "$env:JAVA_HOME\bin\java.exe" -classpath "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain build
```

The built `.litemod` is output to `build/libs/`.

> **Note:** If `dl.liteloader.com` returns HTTP 500 during build, cache `versions.json` in `~/.gradle/caches/minecraft/com/mumfrey/liteloader/versions.json` from a mirror such as BMCLAPI before building.

## AI Disclosure

This mod was created with the assistance of AI using **Google Antigravity** powered by **Google Gemini** (design, Java/Mixin implementation, bytecode verification, and documentation), directed and tested in-game by the author.
