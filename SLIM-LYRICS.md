# Slim Lyrics build (branch `slim-lyrics`)

For Mosaddek: app used mainly to make lyrics videos, not for listening.
Based on `lyrics-upgrade` (all lyrics/share features kept). Approach:
hide entry points + stop unneeded launch loading; dead code kept where
removing it risked breaking player/search/lyrics (compile safety first).

## Hidden / removed
- Bottom tabs: Home, Explore, Radio (mixes), Library hidden. Search is
  the only tab and the start tab; all internal redirects to hidden tabs
  now go to Search.
- Launch loading: Home feed, Library and Playlists no longer load at
  startup (account still loads for avatar/settings).
- Search filters: Albums, Artists, Playlists, Library hidden; Songs
  (default) and Videos remain.
- Settings: Account & scrobbling (Last.fm/ListenBrainz), Listen
  Together, Connect to PC, Wear OS rows hidden. Categories reduced to
  Appearance (lyrics/translation settings live here), Performance,
  Storage, Language/About ("Modified by Shams"). Downloads, Playback
  (equalizer/crossfade/sleep timer), Content preferences, Lock screen,
  Local music, Network, Your data, Miscellaneous categories hidden,
  including from Settings search.
- Top bar: Downloads button hidden; account button opens Settings.

## Kept
Search (YouTube + addons sources), player/now playing, lyrics +
translation (Google/Gemini/Custom) + custom lyrics/translation + copy,
all share-video styles/options/quality, Sources + audio quality rows,
Appearance/Performance/Storage/Language settings.

## Risks / notes
- Hidden screens' code remains in the APK (not deleted): size similar,
  but no entry points and no launch feed loading. Deleting code is a
  later, riskier step.
- Artist/album/playlist pages can still open if a song menu links to
  them; search no longer surfaces them.
- Saved state from the full build: selected tab is saveable; if it
  restores a hidden tab index the page switcher could show that tab
  once — tapping Search returns. Fresh install unaffected.
- Not compile-verified locally (no Gradle in sandbox); CI debug build
  is the check, then phone test: launch lands on Search, search/play,
  lyrics, share video save, Settings categories.
