@tool
extends EditorPlugin

## Editor side of the DunkBlastAdMob Android plugin.
## - Registers project settings (AdMob App ID, ad unit IDs, google-services.json path).
## - Adds the DunkBlastAds autoload.
## - At Android export: ships the AAR, adds the Maven dependencies, writes the
##   AdMob App ID into the manifest, and turns google-services.json into the
##   Android string resources Firebase reads at startup.

const PLUGIN_NAME := "@PLUGIN_NAME@"
const AUTOLOAD_NAME := "DunkBlastAds"

var SETTINGS := {
	"dunkblast_admob/android/app_id": "ca-app-pub-3940256099942544~3347511713", # Google's sample App ID
	"dunkblast_admob/android/interstitial_ad_unit_id": "",
	"dunkblast_admob/android/rewarded_ad_unit_id": "",
	"dunkblast_admob/android/use_test_ad_units": true,
	"dunkblast_admob/android/test_device_ids": PackedStringArray(),
	"dunkblast_admob/android/debug_geography_eea": false,
	"dunkblast_admob/android/google_services_json": "res://android/google-services.json",
}

var _export_plugin: AndroidExportPlugin


func _enter_tree() -> void:
	_register_settings()
	_export_plugin = AndroidExportPlugin.new()
	add_export_plugin(_export_plugin)


func _exit_tree() -> void:
	remove_export_plugin(_export_plugin)
	_export_plugin = null


func _enable_plugin() -> void:
	add_autoload_singleton(AUTOLOAD_NAME, get_script().resource_path.get_base_dir().path_join("DunkBlastAds.gd"))


func _disable_plugin() -> void:
	remove_autoload_singleton(AUTOLOAD_NAME)


func _register_settings() -> void:
	var changed := false
	for key in SETTINGS:
		if not ProjectSettings.has_setting(key):
			ProjectSettings.set_setting(key, SETTINGS[key])
			changed = true
		ProjectSettings.set_initial_value(key, SETTINGS[key])
		ProjectSettings.set_as_basic(key, true)
	ProjectSettings.add_property_info({
		"name": "dunkblast_admob/android/google_services_json",
		"type": TYPE_STRING,
		"hint": PROPERTY_HINT_FILE,
		"hint_string": "*.json",
	})
	if changed:
		ProjectSettings.save()


class AndroidExportPlugin extends EditorExportPlugin:
	const DEPENDENCIES := [
		"com.google.android.gms:play-services-ads:@PLAY_SERVICES_ADS_VERSION@",
		"com.google.android.ump:user-messaging-platform:@UMP_VERSION@",
		"com.google.firebase:firebase-analytics:@FIREBASE_ANALYTICS_VERSION@",
	]
	const FIREBASE_RES_FILE := "res/values/dunkblast_firebase_values.xml"

	func _get_name() -> String:
		return PLUGIN_NAME

	func _supports_platform(platform: EditorExportPlatform) -> bool:
		return platform is EditorExportPlatformAndroid

	func _get_android_libraries(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
		# Paths are relative to res://addons/
		if debug:
			return PackedStringArray([PLUGIN_NAME + "/bin/debug/" + PLUGIN_NAME + "-debug.aar"])
		return PackedStringArray([PLUGIN_NAME + "/bin/release/" + PLUGIN_NAME + "-release.aar"])

	func _get_android_dependencies(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
		return PackedStringArray(DEPENDENCIES)

	func _get_android_manifest_application_element_contents(platform: EditorExportPlatform, debug: bool) -> String:
		# Export preset options are not readable here, so the App ID is a project setting.
		var app_id := str(ProjectSettings.get_setting("dunkblast_admob/android/app_id", ""))
		if app_id.is_empty():
			push_error("[%s] dunkblast_admob/android/app_id is empty: the app will crash on start." % PLUGIN_NAME)
		return '<meta-data android:name="com.google.android.gms.ads.APPLICATION_ID" android:value="%s" />\n' % app_id.xml_escape()

	func _get_export_option_warning(platform: EditorExportPlatform, option: String) -> String:
		if option == "gradle_build/use_gradle_build" and not get_option("gradle_build/use_gradle_build"):
			return "%s needs \"Use Gradle Build\" to add the AdMob and Firebase libraries." % PLUGIN_NAME
		return ""

	func _export_begin(features: PackedStringArray, is_debug: bool, path: String, flags: int) -> void:
		if not get_option("gradle_build/use_gradle_build"):
			return
		var build_dir := str(get_option("gradle_build/gradle_build_directory"))
		build_dir = "res://android/build" if build_dir.is_empty() else build_dir.path_join("build")
		if not DirAccess.dir_exists_absolute(build_dir):
			push_error("[%s] Android build template not found at %s. Use Project > Install Android Build Template." % [PLUGIN_NAME, build_dir])
			return
		_write_firebase_resources(build_dir.path_join(FIREBASE_RES_FILE))

	# Mirrors what the com.google.gms.google-services Gradle plugin generates.
	func _write_firebase_resources(res_path: String) -> void:
		var json_path := str(ProjectSettings.get_setting("dunkblast_admob/android/google_services_json", ""))
		if json_path.is_empty() or not FileAccess.file_exists(json_path):
			if FileAccess.file_exists(res_path):
				DirAccess.remove_absolute(res_path)
			push_warning("[%s] google-services.json not found at '%s': Firebase Analytics is disabled in this build." % [PLUGIN_NAME, json_path])
			return

		var data = JSON.parse_string(FileAccess.get_file_as_string(json_path))
		if typeof(data) != TYPE_DICTIONARY:
			push_error("[%s] Could not parse %s" % [PLUGIN_NAME, json_path])
			return

		var client := _find_client(data.get("client", []), _package_name())
		if client.is_empty():
			push_error("[%s] google-services.json has no Android app for package '%s'. Add that app in the Firebase console and download the file again." % [PLUGIN_NAME, _package_name()])
			return

		var project_info: Dictionary = data.get("project_info", {})
		var values := {
			"google_app_id": client.get("client_info", {}).get("mobilesdk_app_id", ""),
			"gcm_defaultSenderId": project_info.get("project_number", ""),
			"project_id": project_info.get("project_id", ""),
			"google_storage_bucket": project_info.get("storage_bucket", ""),
			"firebase_database_url": project_info.get("firebase_url", ""),
		}
		var api_keys: Array = client.get("api_key", [])
		if not api_keys.is_empty():
			values["google_api_key"] = api_keys[0].get("current_key", "")
			values["google_crash_reporting_api_key"] = values["google_api_key"]
		for oauth in client.get("oauth_client", []):
			if int(oauth.get("client_type", 0)) == 3:
				values["default_web_client_id"] = oauth.get("client_id", "")
				break

		var xml := '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by %s from %s. Do not edit. -->\n<resources>\n' % [PLUGIN_NAME, json_path]
		for key in values:
			var value := str(values[key])
			if not value.is_empty():
				xml += '    <string name="%s" translatable="false">%s</string>\n' % [key, value.xml_escape()]
		xml += "</resources>\n"

		DirAccess.make_dir_recursive_absolute(res_path.get_base_dir())
		var f := FileAccess.open(res_path, FileAccess.WRITE)
		if f == null:
			push_error("[%s] Could not write %s" % [PLUGIN_NAME, res_path])
			return
		f.store_string(xml)
		f.close()

	func _package_name() -> String:
		var pkg := str(get_option("package/unique_name"))
		if pkg.contains("$genname"):
			# Same rule Godot uses: project name reduced to [A-Za-z0-9_], not starting with a digit.
			var clean := ""
			for c in str(ProjectSettings.get_setting("application/config/name", "")):
				if (c >= "a" and c <= "z") or (c >= "A" and c <= "Z") or (c >= "0" and c <= "9") or c == "_":
					if clean.is_empty() and c >= "0" and c <= "9":
						continue
					clean += c
			pkg = pkg.replace("$genname", clean if not clean.is_empty() else "noname")
		return pkg

	func _find_client(clients: Array, package_name: String) -> Dictionary:
		for c in clients:
			if c.get("client_info", {}).get("android_client_info", {}).get("package_name", "") == package_name:
				return c
		return {}
