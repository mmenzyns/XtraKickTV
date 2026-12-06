# XtraKick TV v1.1.0

### Changes
- Fixed VOD playback: recordings are now resolved through Kick's own playback backend, so past broadcasts play again.
- Subscriber-only VODs are now detected and shown with a "★ SUB" badge; opening them is blocked with a hint instead of a player error.
- The TV login now opens the Kick sign-in form directly.

# XtraKick TV v1.0.0

### Initial release
- Initial Android TV release for Kick.com, based on XtraATV and Xtra-Kick.
- The Git history includes XtraPlus up to 1.4.13, but only part of its newer changes is in the app: the player, home screen, chat, main screen and settings stay in their earlier Kick version.
- Live streams, VODs, clips, chat, categories and search (live and offline channels), controlled with the remote.
- Login to Kick on the TV with the remote.

### Known limitations
- Early version: VOD playback, the account picture, the offline channel search and the build after the XtraPlus merge have not been verified on a TV yet.
- Kick login on the TV (WebView) is experimental.
