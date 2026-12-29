# Reserve Boundary

A minimal Android app that checks whether you're inside a declared Israeli nature reserve or national park, points toward the nearest boundary, and checks the same location against a military fire range map.

Results describe the bundled maps at the last GPS fix. They cannot establish whether camping or access is permitted. Distances are straight-line estimates to a boundary, without any routing or terrain information.

When you are inside a reserve, the app shows:
- The reserve/park name
- Distance to the nearest exit (boundary edge)
- A live compass arrow pointing toward the nearest exit

When you are outside any reserve, the app shows the name and distance of the nearest one, with a compass arrow pointing toward it.

The app also shows a secondary military fire range status from the bundled GovMap layer. The compass remains tied to the nature reserve/national park result.

The app compares the reported accuracy radius with the distance to the nearest boundary on each map. If the radius reaches a reserve or park boundary, the app shows **?** and hides the compass. If it reaches a fire range boundary, the app warns that you may be inside a range. When accuracy is unavailable, both results are uncertain.

The app listens for location updates while in the foreground, using Android's location providers when Google Play services are unavailable. In that mode, a GPS fix takes precedence over less accurate network readings for 10 seconds. Ignored readings do not extend the 30-second timeout. If a fix expires or no fix arrives within 30 seconds, the app clears the result and offers a retry.

## Compass

Hold the phone with the screen facing up. The green arrow turns smoothly toward the nearest boundary. Compass warnings leave the GPS result and distance visible.

- Low sensor accuracy or an estimated heading error of at least 20° turns the arrow amber.
- An unreliable sensor reading or an estimated error of at least 45° hides the arrow.
- Tilting the screen 70° or more from horizontal hides the arrow to prevent it from reversing. Lower the phone below 60° to resume.

When the compass needs calibration, follow the on-screen phone through a figure eight. The guide stays still if system animations are disabled. It disappears automatically when accuracy recovers.

The arrow and its color recover automatically after 0.4 seconds of consistent improved readings. The app uses the rotation vector and checks the magnetometer's accuracy when available.

## Screenshots

These screenshots show the app using simulated GPS and compass readings with the bundled maps.

| Inside a national park | Outside all reserves and parks |
|:---:|:---:|
| <img src="docs/screenshots/inside.png" width="300" alt="Inside Har Tavor National Park. The green arrow points toward the nearest exit, about 435 m away."> | <img src="docs/screenshots/outside.png" width="300" alt="Outside all mapped reserves and parks. The arrow points toward Mizla'ot Hamakhtesh Hagadol Nature Reserve, about 886 m away."> |

| Uncertain GPS position | Compass calibration in Hebrew |
|:---:|:---:|
| <img src="docs/screenshots/boundary.png" width="300" alt="A question mark replaces the verdict and the compass is hidden. GPS accuracy is 10 m and the Har Tavor boundary is about 5 m away."> | <img src="docs/screenshots/calibration-he.png" width="300" alt="At Zippori National Park, low compass accuracy turns the arrow amber and brings up a figure-eight guide with Hebrew instructions."> |

## Data

Reserve and national park boundaries come from the [INPA Boundaries](https://github.com/almog/inpa-boundaries) dataset, originally published by the Israel Nature and Parks Authority.

The bundled GeoJSON (`app/src/main/assets/inpa_reserves.geojson`) contains both approved and declared records. The app uses the 527 records marked `מוכרז` or `מוכרז יו"ש עם צו אלוף` for all lookups. It excludes the 357 marked `מאושר` or `מאושר יו"ש`. For exits, JTS merges overlapping polygons so the compass points to the boundary of the combined area. Holes remain possible exits.

Military fire range boundaries come from GovMap WFS layer `govmap:layer_234343`. The importer validates EPSG:4326 coordinates, records the WFS timestamp as `source.fetched_at`, normalizes field names and rounds coordinates. It reports collapsed components and geometry repairs, and fails if an entire feature loses its polygonal area.

Regenerate the bundled fire ranges asset:

```
uv run scripts/process_fire_ranges.py
```

The script writes `app/src/main/assets/fire_ranges.geojson`. `uv` installs `certifi` for TLS and Shapely for geometry validation and repair.

## Tests

Run the Android regression tests, lint, and offline fire-range checks from the repository root.

```
./gradlew testDebugUnitTest lintDebug
uv run --no-project --with certifi --with 'shapely>=2.1,<3' python -B -m unittest scripts.test_process_fire_ranges
```

## Building

Debug build, install on a connected device:

```
./gradlew installDebug
```

Release build (signed AAB for Play Store upload — see [PLAY_STORE_CHECKLIST.md](PLAY_STORE_CHECKLIST.md) for the keystore setup):

```
./gradlew bundleRelease
```

Requires Android SDK with compileSdk 35 and JDK 17.

## Permissions

- **Fine / Coarse Location** — required to test the user's position against reserve and fire range polygons. Used only on-device; no location data leaves the phone.

## Attribution

Boundary data is published by the Israel Nature and Parks Authority (INPA). The bundled dataset is sourced from the [inpa-boundaries](https://github.com/almog/inpa-boundaries) processing scripts.
