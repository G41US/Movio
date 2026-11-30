# Movio cross-platform feature parity

Movio has separate native and web clients. A source edit in one client does not automatically modify the others. Treat a user-visible feature as complete only after its behavior has been implemented and verified on every supported surface.

## Supported surfaces

- Android phone and Android TV: Kotlin / Android player and UI
- iPhone: Swift / AVPlayer and iOS UI
- Web app / installable web app: browser JavaScript and HTML
- Shared helper: Cloudflare Worker API

## Feature delivery checklist

For every feature or bug fix:

1. Identify the shared behavior and define its inputs, outputs, and failure states.
2. Put server-owned rules, provider selection, configuration, and API contracts in the shared helper when appropriate. Keep platform UI and playback-engine work in each platform client.
3. Implement the equivalent behavior in Android, iOS, and web when the feature is supported there. If a platform cannot support it, document the reason instead of silently omitting it.
4. Add or update tests for the shared contract and platform-specific behavior.
5. Confirm all Platform parity checks pass before treating the change as complete.
6. Release each native app through its platform release workflow. Web changes under `web/**` or `worker/**` are deployed by the Web workflow; native releases are not installed automatically just because source was pushed.

## CI and deployment

- `.github/workflows/platform-parity.yml` compiles Android, compiles the iOS Simulator target, and checks web/helper JavaScript and JSON on every push to `main` and every pull request targeting `main`.
- `.github/workflows/web.yml` deploys the web app and Worker when web/helper files change.
- `.github/workflows/release.yml` publishes Android APK releases when the Android version is bumped.
- `.github/workflows/ios.yml` builds and publishes the iOS IPA when iOS files change.

Passing CI proves the platforms compile; it does not prove identical runtime behavior. Playback, DRM, browser compatibility, signing, and device-specific behavior still require platform testing.
