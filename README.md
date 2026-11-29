# Dima Toon — CloudStream Extension

An unofficial [CloudStream](https://github.com/recloudstream/cloudstream) extension for
[dima-toon.com](https://www.dima-toon.com), an Arabic cartoon streaming site.

The provider uses the site's open WordPress REST API (no HTML scraping) and plays
the direct MP4 files the site embeds via its Plyr player.

## Features

- Home page with "أحدث الحلقات" (latest episodes) and all series, paginated
- Search across all series/seasons
- Series pages with ordered episode lists
- Direct MP4 playback (no third-party extractors needed)

## Installing (users)

In CloudStream: **Settings → Extensions → Add repository**, then paste:

```
https://raw.githubusercontent.com/ismailchaida/cloudstream-extension/builds/repo.json
```

(or the repository short code shown in the app). Then install **Dima Toon** from the list.

## Building (developers)

Requirements: JDK 17+ and an Android SDK (`ANDROID_HOME` set).

```bash
./gradlew make makePluginsJson ensureJarCompatibility
```

Artifacts: `DimaToonProvider/build/DimaToonProvider.cs3` (installable in the app) and
`build/plugins.json`.

To test locally, open the built `.cs3` file in CloudStream (Settings → Extensions → local install),
or push to GitHub — the [CI workflow](.github/workflows/build.yml) publishes `.cs3`/`.jar`
artifacts and `plugins.json` to the `builds` branch on every push to `master`/`main`.

## Site data model (how the provider works)

- Series (each season/part) = terms of the `cartoon` taxonomy
  → `GET /wp-json/wp/v2/cartoon?per_page=24&page=N`, `?search=`, `?slug=`
- Episodes = `cartoon-episode` posts, filtered by `?cartoon=<term id>`
  → `GET /wp-json/wp/v2/cartoon-episode?cartoon=<id>&per_page=100`
- Episode numbers are parsed from titles (`… الحلقة N`); posters come from the term
  description HTML / embedded featured media (`?_embed`)

## Disclaimer

This project only implements a third-party client for a public website and hosts no
media itself.
