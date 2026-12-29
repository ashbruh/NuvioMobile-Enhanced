# Nuvio Enhanced + Yamtrack

This fork is [Nuvio Enhanced](https://github.com/luqmanfadlli/NuvioMobile-Enhanced)
with one addition: a **Yamtrack** tracker, so what you watch in Nuvio is recorded
on your self-hosted [Yamtrack](https://github.com/FuzzyGrim/Yamtrack).

## Install

Add this source to SideStore or AltStore:

```
https://raw.githubusercontent.com/ashbruh/NuvioMobile-Enhanced/store/source.json
```

or download the IPA from [Releases](https://github.com/ashbruh/NuvioMobile-Enhanced/releases)
and sign it yourself. The app ID is the same as Nuvio Enhanced (`com.nuvio.media`), so it
replaces an installed Enhanced and keeps its data. Remove the Enhanced source from
SideStore afterwards, or it will offer Enhanced's own build as an update.

## Connect Yamtrack

Settings → Tracking → **Yamtrack** → Connect. Enter the address you open Yamtrack at,
then your username and password (or the API token from Yamtrack's Settings →
Integrations).

The server must run the official Yamtrack image, version 0.27 or newer, with its API turned on
(`API_ENABLED=True`). If Yamtrack sits behind an auth proxy such as Pangolin or Authelia, let
`/api/*` through without the proxy's sign-in. Password sign-in also needs `/accounts/login/`
and `/settings/integrations` let through: Nuvio signs in on Yamtrack's own sign-in page once to
read your API token (the official API has no password sign-in), and keeps only the token.
Token sign-in needs only `/api/*`.

## Nuvio account and sync

Your normal Nuvio account works. Each build reads the official server's address and public
client key from [`api.nuvio.tv/.well-known/nuvio`](https://api.nuvio.tv/.well-known/nuvio),
which Nuvio publishes for client apps.

## Updates

Nuvio's in-app updater follows this fork's releases instead of Enhanced's: it offers a newer
`<tag>-yamtrack.<n>` build, downloads its IPA and opens the share sheet, where you pick
SideStore, AltStore or another installer. The SideStore source offers the same builds.
"What's New" still shows Enhanced's release history.

## What gets recorded

| In Nuvio | In Yamtrack |
| --- | --- |
| You finish a movie or episode (past 80%, or into the credits) | It's recorded as watched, once per playback |
| You mark a movie, episode, season or show as watched | Each movie/episode is recorded as watched, at the time you marked it |
| You unmark it | Episode: its latest watch is removed. Movie: back to In progress. Anime: progress steps back to before that episode |

Items are matched by IMDb/TMDB/TVDB ID (IMDb and TVDB IDs are turned into TMDB IDs with
Nuvio's TMDB key). Anime from anime addons (Kitsu, MAL, AniList IDs) is recorded on the
MAL/AniList entry with its absolute episode number; anime from IMDb-based addons is matched to
the MAL/AniList entry you track through AniBridge's anime mappings (the file Yamtrack's own
Plex/Jellyfin webhooks use, downloaded when first needed), or recorded as a TV show if that's
how you track it. All of this runs in Nuvio, on Yamtrack's official API
(`features/yamtrack/YamtrackMatching.kt`).

Yamtrack is write-only here: Nuvio doesn't read your Yamtrack library or progress.

## How the fork stays current

`.github/workflows/yamtrack-follow.yml` checks Enhanced every 3 hours. For each new release
it merges that tag into the `yamtrack` branch, builds an unsigned IPA, publishes it as
`<tag>-yamtrack.<n>` and adds it to the source on the `store` branch. A merge conflict opens
an issue instead of publishing, except when only `README.md` or `YAMTRACK.md` conflict: then this
fork's versions are kept and the build goes on.

The Yamtrack code is in new files, plus one-line hooks:

- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/yamtrack/` (the tracker)
- `composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/YamtrackProviderCard.kt`
- `composeApp/src/{iosMain,androidMain}/kotlin/com/nuvio/app/features/yamtrack/` (token storage)
- `composeApp/src/commonMain/composeResources/values/strings_yamtrack.xml`, `drawable/yamtrack_logo.png`
- Hooks: `TrackingProviderId.YAMTRACK`, `YamtrackTracker.register()` in
  `TrackingProviderBootstrap.kt`, `YamtrackProviderCard(...)` in `TrackingProviderCards.kt`,
  the Android storage init in `MainActivity.kt`,
  and in `features/updater/` the release repository and `-yamtrack.<n>` tags (`YamtrackReleases`).

### Optional secrets and variables

| Name | Kind | What it does |
| --- | --- | --- |
| `NUVIO_LOCAL_PROPERTIES_BASE64` | secret | Your own `local.properties` (base64), for the service keys Enhanced's official builds embed (Trakt, Simkl, MDBList…). Without it those sign-ins are unavailable in this build. Set `NUVIO_SUPABASE_URL` and `NUVIO_SUPABASE_ANON_KEY` in it to build against your own Nuvio server. |
| `FORK_SYNC_TOKEN` | secret | A fine-grained token with Contents + Workflows write on this repo. Lets the merge be pushed when Enhanced changes its workflow files (the default token can't). |
| `YAMTRACK_IOS_RUNNER` | variable | Runner label for the iOS build (default: whatever Enhanced uses for that release, currently `xcode-27`). |
| `YAMTRACK_DEVELOPER_DIR` | variable | Xcode to build with (default: Enhanced's choice for that release). |
| `NUVIO_KOTLIN_NATIVE_JVMARGS` | variable | Kotlin/Native heap (default: Enhanced's value for that release, currently 9 GB). |

Licensed like Nuvio, under GPL-3.0.
