# GROK VOICE API TEST

This repository contains an example **Android application** that demonstrates the easy integration
of the **[Grok Voice Agent API](https://docs.x.ai/docs/guides/voice/agent)** using plain websocket communication.  No text-to-speech or
speech-to-text lib is needed, as the Grok Voice Agent API uses base64 encoded voice data directly.

## Use cases

The app uses **custom tools configuration** to let the voice model call Android functions for some use-cases:

- Use voice command for navigation between the different app screens (NavGraph).
  ```
  Navigate to the "home" screen.
  ```
  ```
  Navigate to the "favorites" screen.
  ```
  ```
  Navigate to the "settings" screen.
  ```
  ```
  Navigate to the "music" screen.
  ```

- Use voice command to scroll to an item inside the list (favorites screen).
  ```
  Goto item 5.
  ```
  
- Use voice command to analyze the content of the current screen.
  ```
  Analyze the screen.
  ```

## Demo Video

https://github.com/user-attachments/assets/2b04e8b2-741a-4d42-92be-8fd016355cdc

https://github.com/user-attachments/assets/0b63de3d-aa86-498b-8cd5-dd6bca516b18


## App Screenshots

| Analyze Screen Command                   | Navigation Command                       |
|------------------------------------------|------------------------------------------|
| <img src="screenshot1.png" width="400"/> | <img src="screenshot2.png" width="400"/> |

## Installation

1. Add your API key as `XAI_API_KEY` in `local.properties`. See [Credentials](#credentials).
2. Open the project in Android Studio.
3. Start Android Emulator with enabled microphone and install the app.
4. Toggle "Connect" button to start the Grok Voice Agent session.
5. Toggle "Speak" button and start speaking.

## Credentials

A debug build reads `XAI_API_KEY` from `local.properties`. When that property is missing or blank, the build uses the `XAI_API_KEY` environment variable. When both are unset, the field is empty. The app shows a status and does not open the voice socket. Create a key in the [xAI console](https://console.x.ai/).

A release build always leaves `XAI_API_KEY` empty. Mint a short-lived token on your backend. Pass that token to `BearerTokenProvider`. The backend calls `POST https://api.x.ai/v1/realtime/client_secrets` and sends the long-lived key as `Authorization: Bearer`. The body sets `expires_after.seconds`. The voice socket sends the response field `value` as `Authorization: Bearer`.

`VisionApiClient` calls `/v1/chat/completions` with the debug `XAI_API_KEY` and cannot use a Realtime ephemeral token, so a release app should proxy vision calls through its backend.

The accessibility service `UiTreeDumpService` can also be enabled using adb commands.

```
adb shell settings put secure enabled_accessibility_services com.example.voiceapitest/.UiTreeDumpService
adb shell settings put secure accessibility_enabled 1
```

## License

This project is licensed under the [MIT License](LICENSE).
