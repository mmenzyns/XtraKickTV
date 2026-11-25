# XtraKick TV — manual test checklist (Android TV, via ADB)

Nothing here has been verified on a device yet: the app was only built and statically reviewed.

## Install
- [ ] `adb connect <tv-ip>:5555`
- [ ] `adb install -r app/build/outputs/apk/debug/app-debug.apk` (debug, package `com.xtrakick.tv.debug`)
- [ ] Optional: `adb install -r app/build/outputs/apk/release/app-release.apk` (R8 on, debug-signed). Run the whole list on it too:
      this is where a missing keep rule for the Kick `@Serializable` models would show up (empty lists, parse errors).

## Launcher
- [ ] The app appears in the Android TV launcher with the Kick green icon and the 320x180 banner, named "XtraKick TV".
- [ ] It installs next to the original Xtra / XtraATV (different applicationId).
- [ ] Colors: Kick green `#53FC18` focus ring/accent, black text on green, dark `#0B0E0F` background. No purple (default ambiance color is "Kick green").

## Login without a mouse (Account -> Kick account)
- [ ] **QR code:** "Show QR code" shows a QR and an address `http://<lan-ip>:<port>/<secret>`.
      Open it on a phone/PC on the same network, paste the `session_token` cookie of kick.com (or a bearer token) -> the TV logs in by itself and the app reloads.
- [ ] A wrong token shows an error on the phone page and the TV stays on the QR screen. Another path on the same port gives 404.
- [ ] Back on the QR screen stops the server and returns to the account page.
- [ ] **kick.com on the TV:** "Open kick.com" -> arrows move the green cursor, OK taps (Log In, email, password, 2FA, Cloudflare checkbox),
      arrows at the top/bottom edge scroll, the TV keyboard opens on a text field. After login the screen closes by itself.
- [ ] Back inside the WebView returns to the account page, not out of the app.
- [ ] **Log out** removes the account; the Following list is empty and chat input is gone. Logging in as another account does not show the first one.
- [ ] An expired token does not crash the app (the login page offers to log in again).

## Browsing (remote only)
- [ ] Side menu: Home, Following, Browse (categories), Search, Settings all reachable with D-pad, focus never gets stuck, Back returns to the menu.
- [ ] Every card, button and menu entry has a visible green focus state.
- [ ] Following list loads (live channels, then offline) after login.
- [ ] Search: OK on search opens the TV keyboard, the "Search" key on it runs the search, results are navigable.

## Player
- [ ] A live stream starts; video, quality list (Source, 1080p60, 720p, ...) and low-latency playback work.
- [ ] OK shows/hides the HUD; quality, chat, follow and seek (VOD) work with the D-pad only.
- [ ] Chat connects, messages scroll smoothly, Kick emotes, badges and 7TV emotes render.
- [ ] Logged in: a chat message can be sent; Follow/Unfollow works.
- [ ] Change quality, then Back: first Back closes the open menu/HUD, second Back leaves the player.
- [ ] VOD and clip playback start; seeking with the D-pad works.

## Known gaps (from the build, not from testing)
- `lintDebug` reports 1055 errors: 900 are `MissingTranslation` (new strings exist only in English), the rest are 5 `NewApi`
  (API 26/28 calls with minSdk 24), 2 `WrongConstant`, 1 `FragmentBackPressedCallback`, 1 `Orientation`, 1 `AppCompatCustomView`.
- Whether Kick accepts the `session_token` cookie as a bearer on `kick.com/api/v1/user` is untested. If it does not, the QR/WebView login will say "Kick did not accept the token".
- The companion page is plain HTTP on the local network.
