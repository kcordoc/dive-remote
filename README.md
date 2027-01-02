# Dive Remote

A native iPhone and Android app for [BUA Dive](https://github.com/AliSharjeell/BUADive). Control a Mac or a Windows PC from either phone. Ask your computer to do a task, look back at past ones, approve what it wants to do, tap its controls as large native rows, watch the screen live, use a trackpad, and type straight to the computer from the phone's keyboard, with a key row for esc, tab, the arrows and the modifier keys your computer uses. Hands-free mode recognizes speech on the phone.

Dive Remote talks straight to BUA Dive on your computer over Wi-Fi. If you use [Tailscale](https://tailscale.com), it also works away from home.

## What you need

- A Mac or a Windows PC running a version of BUA Dive that has **Settings → Phone**
- An iPhone on iOS 26 or later, or an Android phone on Android 10 or later
- For the iPhone, Xcode and [XcodeGen](https://github.com/yonaskolb/XcodeGen) to build the app, which isn't on the App Store yet
- For Android, JDK 17 and the Android SDK, or Android Studio

## Build the iPhone app

1. `cp .env.example .env` and fill it in. `.env` stays out of git.
2. `./generate.sh`
3. Open `DiveRemote.xcodeproj` and run it on your iPhone.

## Build the Android app

1. Connect the phone with USB debugging on.
2. `cd android && ./gradlew installDebug`

Android reads `BUNDLE_PREFIX` from the same `.env`, and works without one. To sign a release, create `android/keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, then run `./gradlew bundleRelease`. That file stays out of git too.

## Pair with your computer

1. Put the phone on the same Wi-Fi as the computer.
2. On the computer, open BUA Dive, go to **Settings → Phone**, turn on **Allow control from your phone** and press **Pair phone**.
3. Scan the code with the phone's camera, open the link and tap **Pair**. If the phone asks, let Dive Remote find devices on your local network.

The code works once and expires after two minutes. You can also press **Copy link** on the computer and paste the link into Dive Remote.

To use it away from home, have Tailscale running on the computer when you pair and on the phone when you're out. If you start using Tailscale later, pair again.

If the phone can't reach the computer, check that the computer is awake. Guest and office networks often keep devices apart, and the firewall may need to allow BUA Dive. On Windows, set the network to **Private** in Windows Settings and allow BUA Dive through Windows Firewall.

The modifier keys and shortcuts follow the computer: ⌃, ⌥ and ⌘ for a Mac, Ctrl, Alt and the Windows key for a PC. Versions of the app from before Windows support always send Mac shortcuts, so update the app before you pair with a PC.

## Advanced: set up the connection yourself

On a Mac, BUA Dive can also serve the phone on the Mac itself, with a key you make, for `tailscale serve` to publish. This works without **Settings → Phone**, and **Disconnect phones** doesn't affect it.

1. Make a key: `openssl rand -hex 32 > remote-key && chmod 600 remote-key`
2. Create `remote.json` next to BUA Dive's `config.json`:

   ```json
   { "bind": "127.0.0.1:8787", "key_file": "/full/path/to/remote-key" }
   ```

3. Restart BUA Dive.
4. Share it inside your tailnet: `tailscale serve --bg --https=8447 http://127.0.0.1:8787`. Never use `tailscale funnel`, which would put it on the public internet.
5. With the iPhone unlocked and connected, pair it: `./pair-phone.sh`

## TestFlight

To upload your own build, create the app record in App Store Connect, add `ASC_KEY_ID` and `ASC_ISSUER_ID` to `.env`, put the key file in `~/.private_keys`, and run `scripts/upload-testflight.sh`.

## Safety

A paired phone can control your computer, so pair only phones you trust. The connection is encrypted, and the app checks the computer's certificate before it sends anything. Every request needs the key, which the phone keeps encrypted, and an unanswered approval counts as a no. If you lose a phone, press **Disconnect phones** on the computer. If you set up the connection yourself, replace the key file instead and restart BUA Dive.

## License

MIT
