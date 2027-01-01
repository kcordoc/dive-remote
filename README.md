# Dive Remote

A native iPhone app for [BUA Dive](https://github.com/AliSharjeell/BUADive). Ask your Mac to do a task, approve what it wants to do, tap its controls as large native rows, watch the screen live, use a trackpad, and type straight to the Mac from the iPhone keyboard, with a key row for ⌘, ⌥, ⌃, esc, tab and the arrows. Hands-free mode recognizes speech on the phone.

Dive Remote talks to a small phone server inside BUA Dive (`remote.rs`), over your own [Tailscale](https://tailscale.com) network.

## What you need

- A Mac running BUA Dive built with the phone server
- An iPhone on iOS 26 or later, and Tailscale on both devices
- Xcode and [XcodeGen](https://github.com/yonaskolb/XcodeGen)

## Set up the Mac

1. Make a key: `openssl rand -hex 32 > remote-key && chmod 600 remote-key`
2. Create `remote.json` next to BUA Dive's `config.json`:

   ```json
   { "bind": "127.0.0.1:8787", "key_file": "/full/path/to/remote-key" }
   ```

3. Restart BUA Dive.
4. Share it inside your tailnet: `tailscale serve --bg --https=8447 http://127.0.0.1:8787`

## Build the app

1. `cp .env.example .env` and fill it in. `.env` stays out of git.
2. `./generate.sh`
3. Open `DiveRemote.xcodeproj` and run it on your iPhone.
4. With the iPhone unlocked and connected, pair it: `./pair-phone.sh`

## TestFlight

To upload your own build, create the app record in App Store Connect, add `ASC_KEY_ID` and `ASC_ISSUER_ID` to `.env`, put the key file in `~/.private_keys`, and run `scripts/upload-testflight.sh`.

## Safety

Anyone holding the key can control your Mac, so keep it private. The server listens only on the Mac itself, every request needs the key, and an unanswered approval counts as a no. Use `tailscale serve`, and never `tailscale funnel`, which would put it on the public internet.

## License

MIT
