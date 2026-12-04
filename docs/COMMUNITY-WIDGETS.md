# PhoneBox community build

This build is based on [PhoneBox 0.10.11](https://github.com/ersinkoc/phonebox/releases/tag/v0.10.11). PhoneBox is copyright Ersin KOÇ and distributed under the [MIT License](../LICENSE). The community build is published separately from the official releases.

## What's included

- Codex usage forecasts wrap above the local session and model text. The dials can shrink, and the details remain reachable by scrolling on short panels.
- Long audio output names stay inside their buttons. The playback time and shuffle and repeat controls remain readable on short panels.
- Native Android home-screen widgets come in 2 × 2 and 4 × 2 sizes. They hold four or eight shortcuts from the paired computer. Each widget can be edited independently.
- The widget editor can search configured PhoneBox shortcuts and Windows Start menu apps. It displays app icons when available. Programs outside the Windows catalog, websites, files and custom actions can be added in PhoneBox's desktop shortcut settings.

## Installation

Install the community APK on Android 5.0 or later. It uses a separate package ID and can be installed alongside the official APK. Pair the community app with the computer over Wi-Fi. Then open the Android launcher widget picker, add **PC shortcuts**, and tap **Edit** to choose what goes in each slot.

On Windows x64, the release includes a self-contained PhoneBox Agent for the Windows app tab. Exit the running PhoneBox Agent from the tray. Extract the ZIP into its own folder and run the following in that folder.

```powershell
.\PhoneBoxAgent.exe --widget-apps
```

It uses the existing PhoneBox configuration for the Windows account. Keep one agent running on the default port. To return to the official agent, exit the community agent and start the official one again. Existing configured PhoneBox shortcuts still work when the paired computer does not supply a Windows app catalog.

The Windows app tab uses the items Windows makes available in the Start menu. The agent looks up the chosen ID and uses the app's default Windows launch action. Ordinary Android control of these apps requires a paired connection. Administrator launches remain subject to Windows UAC.

## Build from source

For Android, use JDK 17, Android SDK 35 and the Gradle wrapper under `android/`. Run `gradlew.bat :app:assembleRelease :app:testReleaseUnitTest` on Windows or `./gradlew :app:assembleRelease :app:testReleaseUnitTest` on macOS or Linux. The upstream Gradle configuration uses a local debug key when no release signing credentials are configured. Android requires the same signing certificate for updates to the same package.

For the Windows agent, run this from the repository root with the .NET 10 SDK.

```powershell
dotnet publish agent/PhoneBox.Agent/PhoneBox.Agent.csproj -c Release -f net10.0-windows10.0.19041.0 -r win-x64 --self-contained true -p:PublishSingleFile=true
```

## Verification

The Huawei P9 was used to verify the original text issues, display both launcher widgets, run a configured calculator shortcut, and load and search the Windows app catalog over Wi-Fi. On a Windows development machine, the app catalog returned installed apps and PNG icons and rejected an unknown app ID. Honor WIN has not been tested with this build.
