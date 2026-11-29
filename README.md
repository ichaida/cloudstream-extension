# CloudStream Extensions — Dima Toon & Shahiid Anime

Unofficial [CloudStream](https://github.com/recloudstream/cloudstream) extensions
for Arabic streaming sites:

| Provider | Site | Content |
|---|---|---|
| `DimaToonProvider` | [dima-toon.com](https://www.dima-toon.com) | Arabic cartoons (fully open WordPress REST API, direct MP4 playback) |
| `ShahiidAnimeProvider` | [shahiid-anime.net](https://shahiid-anime.net) | Arabic subbed & dubbed anime (HTML scraping + Share4Max/Megamax extractor) |

## Installing (users)

In CloudStream: **Settings → Extensions → Add repository**, then paste:

```
https://raw.githubusercontent.com/ichaida/cloudstream-extension/master/repo.json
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

## Site data model (how the providers work)

**DimaToonProvider**
- Series (each season/part) = terms of the `cartoon` taxonomy
  → `GET /wp-json/wp/v2/cartoon?per_page=24&page=N`, `?search=`, `?slug=`
- Episodes = `cartoon-episode` posts, filtered by `?cartoon=<term id>`
  → `GET /wp-json/wp/v2/cartoon-episode?cartoon=<id>&per_page=100`
- Episode numbers are parsed from titles (`… الحلقة N`); posters come from the term
  description HTML / embedded featured media (`?_embed`)

**ShahiidAnimeProvider**
- Movies: `/anime/`, seasons: `/seasons|seasonsDubbed/`, series (season
  collections, merged into one episode list): `/series|serieses|seriesDubbed/`,
  episodes: `/episodes|episodesDubbed|episodeses/`; search via `/?s=`
- Cards are `.one-poster` blocks; listing pagination via `<link rel="next">`
- Player iframes resolve through `wp-admin/admin-ajax.php?action=codecanal_ajax_request`
  (`post` + `server_id`); Share4Max/Megamax players are Inertia apps whose stream
  mirrors are fetched with a partial reload (`X-Inertia` headers) and delegated to
  CloudStream's built-in extractors

## Disclaimer

This project only implements a third-party client for a public website and hosts no
media itself.
