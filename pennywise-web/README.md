# Autocent Web (`pennywise-web`)

Ktor server that hosts the Autocent user guide (`/` and `/guide`), the live SMS and email parser tester (`/tools/parse`), supported bank pages (`/banks`), and feedback and roadmap routes. The directory and Gradle project name stay `pennywise-web` so upstream pulls merge cleanly.

> Attribution: Autocent is built on top of [PennyWise](https://pennywise.zynth.dev).

## Structure

| Path | Description |
| --- | --- |
| `server` | Runnable Ktor server (`BrandConfig.kt` holds branding and `SITE_ORIGIN` / `BRAND_NAME` env overrides) |
| `server/src/main/resources/static/guide/` | WebP screenshots shown in `GuideViews.kt` |

## Testing

```bash
cd pennywise-web
./gradlew test
```

## License

AGPL-3.0, see `../LICENSE`.
