# DunkBlastAdMob: Godot 4.7 Android plugin

AdMob **interstitial** and **rewarded** ads, Google **UMP consent** (GDPR/EEA/UK),
**Firebase Analytics** and **Firebase Crashlytics** for Godot 4.7 (Android plugin v2 format).

| Component | Version |
|---|---|
| Godot | 4.7.2 (`org.godotengine:godot:4.7.2.stable`) |
| Google Mobile Ads | `play-services-ads:25.5.0` |
| User Messaging Platform | `user-messaging-platform:4.0.0` |
| Firebase Analytics | `firebase-analytics:24.0.0` |
| Firebase Crashlytics | `firebase-crashlytics:20.0.6` |
| Min SDK | 24 (same as Godot 4.7) |

All versions live in one place, `plugin/build.gradle.kts`. The build substitutes
them into the export script.

## Build

```bash
./gradlew assemble
```

Output:
- `dist/addons/DunkBlastAdMob/`: `plugin.cfg`, `export_plugin.gd` and the `DunkBlastAds.gd` autoload.
- `dist/android/plugins/`: `DunkBlastAdMob.aar` and `DunkBlastAdMob.gdap`. The `.gdap` makes the plugin show up under **Export → Android → Plugins**.

## Install into a Godot project with the script

```bash
scripts/install_to_godot.sh ../DunkBlast --live-ads \
  --interstitial ca-app-pub-XXX/ZZZ --rewarded ca-app-pub-XXX/ZZZ --app-id ca-app-pub-XXX~YYY
```

The script runs `./gradlew assemble` and copies the addon into `<project>/addons/DunkBlastAdMob` and the AAR and `.gdap` into `<project>/android/plugins`. It then:
- enables the plugin
- registers the `DunkBlastAds` autoload
- writes any IDs you pass
- turns on Gradle build and the **DunkBlastAdMob** plugin for every Android preset

You can run it again safely. With no path it uses `$GODOT_PROJECT`, then `../DunkBlast`.
`SKIP_BUILD=1` skips the Gradle build. Debug exports always use Google's sample app ID and test ad units.
`--live-ads` enables configured units for release exports. `--test-ads` restores test units for release exports.
Close the project in the Godot editor before running it, because an open editor can overwrite `project.godot`.

If `google-services.json` is in the root of this repo, the script also copies it to
`<project>/android/`. You still have to run **Project → Install Android Build Template** by hand.

## Install by hand

1. Copy `dist/addons/DunkBlastAdMob` to `res://addons/DunkBlastAdMob`.
2. Copy `dist/android/plugins/DunkBlastAdMob.aar` and `.gdap` to `res://android/plugins/`.
3. **Project → Install Android Build Template**.
4. **Project Settings → Plugins**: enable *DunkBlastAdMob*. This adds the `DunkBlastAds`
   autoload and the `dunkblast_admob/android/*` settings.
5. **Export → Android preset**: turn on **Gradle Build → Use Gradle Build**, then tick **DunkBlastAdMob** under **Plugins**.
6. Fill in the project settings under **dunkblast_admob/android/** (turn on *Advanced Settings* if they are hidden):

| Setting | What to put |
|---|---|
| `app_id` | AdMob App ID, `ca-app-pub-XXXX~YYYY`. The default is Google's sample ID. |
| `interstitial_ad_unit_id` | `ca-app-pub-XXXX/ZZZZ` |
| `rewarded_ad_unit_id` | `ca-app-pub-XXXX/ZZZZ` |
| `use_test_ad_units` | Set to **off** for live release ads. Debug builds always use test ads. |
| `test_device_ids` | Debug only. Hashed device IDs from logcat (`Use RequestConfiguration...setTestDeviceIds(Arrays.asList("…"))`). |
| `debug_geography_eea` | Debug only. On = test devices see the EEA consent form. |
| `google_services_json` | Path to the Firebase config, default `res://android/google-services.json`. |

### Firebase

Download `google-services.json` from the Firebase console. The Android app's package name
there must match the export preset's **Package → Unique Name**. Put the file at
`res://android/google-services.json`.

You do **not** need to edit Gradle files. On each export the plugin reads the JSON and writes
`android/build/res/values/dunkblast_firebase_values.xml`. That is the same set of resources
the `google-services` Gradle plugin generates, so Firebase starts up on its own. If the file is
missing, the export still works and both Analytics and Crashlytics calls do nothing.

Crashlytics automatically collects uncaught Java/Kotlin exceptions when Firebase is configured.
Collection is independent of ad consent and the Analytics toggle. Native engine crashes and
GDScript errors are outside automatic coverage. For the stock unminified Godot template,
the exporter generates a unique Crashlytics build ID. It does not upload R8 mappings.

To verify reporting, run these calls once on Android, restart the app online, then check
Firebase Console → Crashlytics for the non-fatal issue. Avoid personal data in messages.

```gdscript
DunkBlastAds.crashlytics_log("Loading level")
DunkBlastAds.record_error("Crashlytics test")
```

To have AdMob ad revenue show up in Analytics, link the AdMob app to the Firebase project in the AdMob console.

## Use from GDScript

```gdscript
func _ready() -> void:
	DunkBlastAds.consent_finished.connect(func(ok, err): print("consent ok=", ok, " ", err))
	DunkBlastAds.rewarded_earned.connect(_on_reward)
	DunkBlastAds.initialize()   # consent form if needed -> SDK init -> starts preloading both ad types

func _on_level_complete() -> void:
	DunkBlastAds.log_event("level_complete", {"level": 3, "time": 41.5})
	if DunkBlastAds.is_interstitial_loaded():
		DunkBlastAds.show_interstitial()

func _on_watch_ad_button_pressed() -> void:
	if DunkBlastAds.is_rewarded_loaded():
		DunkBlastAds.show_rewarded()

func _on_reward(type: String, amount: int) -> void:
	coins += amount

# Options menu: show a "Privacy settings" button only when required (EEA/UK).
func _on_options_opened() -> void:
	$PrivacyButton.visible = DunkBlastAds.is_privacy_options_required()
```

Ads are preloaded by the Mobile Ads SDK's preload policy, with a buffer of up to 6 ads per format
(`PRELOAD_BUFFER_SIZE` in `DunkBlastAdMob.kt`). The SDK refills the buffer after each ad is shown and retries failed loads itself.
`loaded` signals fire per preloaded ad, so `is_*_loaded()` stays true while any ad is buffered. On desktop and in the editor every call does nothing.

### Signals (`DunkBlastAds`)

`consent_finished(can_request_ads, error)`, `privacy_options_closed(error)`, `initialized`,
`interstitial_loaded`, `interstitial_failed_to_load(code, msg)`, `interstitial_shown`,
`interstitial_failed_to_show(code, msg)`, `interstitial_dismissed`,
`rewarded_loaded`, `rewarded_failed_to_load(code, msg)`, `rewarded_shown`,
`rewarded_failed_to_show(code, msg)`, `rewarded_dismissed`, `rewarded_earned(type, amount)`.

The raw singleton (`Engine.get_singleton("DunkBlastAdMob")`) has the same methods and also
passes the ad unit ID in its load signals.

## Layout

```
plugin/src/main/java/com/belialgames/dunkblast/admob/DunkBlastAdMob.kt   Android side (GodotPlugin)
plugin/export_scripts_template/export_plugin.gd             Editor/export plugin
plugin/export_scripts_template/DunkBlastAds.gd              Autoload wrapper
plugin/build.gradle.kts                                     Versions + packaging tasks
```

## Notes

- The plugin is built with Kotlin 2.4. play-services-ads 25.x and firebase-analytics 24.x
  ship Kotlin 2.3/2.4 metadata. Godot's template uses Kotlin 2.1.21, but its exported app
  has only Java sources, so that difference does not affect the game build.
- Publish an `app-ads.txt` on the developer website listed in your store entry.
