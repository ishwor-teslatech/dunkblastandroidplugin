package com.belialgames.dunkblast.admob

import android.os.Bundle
import android.util.Log
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import org.godotengine.godot.Dictionary
import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.SignalInfo
import org.godotengine.godot.plugin.UsedByGodot
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Godot 4 Android plugin (v2 format): AdMob interstitial + rewarded ads,
 * Google UMP consent, and Firebase Analytics.
 *
 * GDScript gets it with `Engine.get_singleton("DunkBlastAdMob")`.
 * Methods are called from Godot's render thread; every Ads/UMP call is moved
 * to the UI thread, and results come back to GDScript as signals.
 */
class DunkBlastAdMob(godot: Godot) : GodotPlugin(godot) {

    private companion object {
        const val TAG = "DunkBlastAdMob"

        // Signals
        const val SIG_CONSENT_FINISHED = "consent_finished"
        const val SIG_PRIVACY_OPTIONS_CLOSED = "privacy_options_closed"
        const val SIG_INITIALIZED = "initialized"

        const val SIG_INTERSTITIAL_LOADED = "interstitial_loaded"
        const val SIG_INTERSTITIAL_FAILED_TO_LOAD = "interstitial_failed_to_load"
        const val SIG_INTERSTITIAL_SHOWN = "interstitial_shown"
        const val SIG_INTERSTITIAL_FAILED_TO_SHOW = "interstitial_failed_to_show"
        const val SIG_INTERSTITIAL_DISMISSED = "interstitial_dismissed"
        const val SIG_INTERSTITIAL_CLICKED = "interstitial_clicked"

        const val SIG_REWARDED_LOADED = "rewarded_loaded"
        const val SIG_REWARDED_FAILED_TO_LOAD = "rewarded_failed_to_load"
        const val SIG_REWARDED_SHOWN = "rewarded_shown"
        const val SIG_REWARDED_FAILED_TO_SHOW = "rewarded_failed_to_show"
        const val SIG_REWARDED_DISMISSED = "rewarded_dismissed"
        const val SIG_REWARDED_CLICKED = "rewarded_clicked"
        const val SIG_REWARDED_EARNED = "rewarded_earned"
    }

    private val backgroundExecutor = Executors.newSingleThreadExecutor()

    private var consentInformation: ConsentInformation? = null
    private val mobileAdsInitStarted = AtomicBoolean(false)
    @Volatile private var mobileAdsReady = false

    @Volatile private var interstitialAd: InterstitialAd? = null
    @Volatile private var interstitialLoading = false
    @Volatile private var rewardedAd: RewardedAd? = null
    @Volatile private var rewardedLoading = false

    private var analytics: FirebaseAnalytics? = null

    override fun getPluginName(): String = BuildConfig.GODOT_PLUGIN_NAME

    override fun getPluginSignals(): Set<SignalInfo> = setOf(
        // can_request_ads, error_message ("" when no error)
        SignalInfo(SIG_CONSENT_FINISHED, Boolean::class.javaObjectType, String::class.java),
        SignalInfo(SIG_PRIVACY_OPTIONS_CLOSED, String::class.java),
        SignalInfo(SIG_INITIALIZED),

        // ad_unit_id / error_code, error_message
        SignalInfo(SIG_INTERSTITIAL_LOADED, String::class.java),
        SignalInfo(SIG_INTERSTITIAL_FAILED_TO_LOAD, String::class.java, Int::class.javaObjectType, String::class.java),
        SignalInfo(SIG_INTERSTITIAL_SHOWN),
        SignalInfo(SIG_INTERSTITIAL_FAILED_TO_SHOW, Int::class.javaObjectType, String::class.java),
        SignalInfo(SIG_INTERSTITIAL_DISMISSED),
        SignalInfo(SIG_INTERSTITIAL_CLICKED),

        SignalInfo(SIG_REWARDED_LOADED, String::class.java),
        SignalInfo(SIG_REWARDED_FAILED_TO_LOAD, String::class.java, Int::class.javaObjectType, String::class.java),
        SignalInfo(SIG_REWARDED_SHOWN),
        SignalInfo(SIG_REWARDED_FAILED_TO_SHOW, Int::class.javaObjectType, String::class.java),
        SignalInfo(SIG_REWARDED_DISMISSED),
        SignalInfo(SIG_REWARDED_CLICKED),
        // reward_type, reward_amount
        SignalInfo(SIG_REWARDED_EARNED, String::class.java, Int::class.javaObjectType),
    )

    override fun onGodotSetupCompleted() {
        super.onGodotSetupCompleted()
        // FirebaseInitProvider has already run by now. It initialises the default
        // app only if the export plugin generated the google-services resources.
        val ctx = context
        if (FirebaseApp.getApps(ctx).isNotEmpty()) {
            analytics = FirebaseAnalytics.getInstance(ctx)
            Log.i(TAG, "Firebase Analytics ready")
        } else {
            Log.w(TAG, "Firebase is not configured (google-services.json missing at export). Analytics calls are ignored.")
        }
    }

    override fun onMainDestroy() {
        backgroundExecutor.shutdown()
        super.onMainDestroy()
    }

    // ------------------------------------------------------------------
    // Consent (UMP) + SDK initialisation
    // ------------------------------------------------------------------

    /**
     * Gathers consent with UMP, then initialises the Mobile Ads SDK.
     * Emits `consent_finished(can_request_ads, error)` and then, if ads may be
     * requested, `initialized()`.
     *
     * @param testDeviceIds hashed device IDs (printed in logcat by the SDK) that
     *   get test ads and can use the consent debug geography.
     * @param debugGeographyEea treat test devices as if they were in the EEA, to
     *   test the consent form. Only honoured for IDs in [testDeviceIds].
     */
    @UsedByGodot
    fun initialize(testDeviceIds: Array<String>, debugGeographyEea: Boolean) {
        val activity = activity ?: return logNoActivity("initialize")
        val ids = testDeviceIds.filter { it.isNotBlank() }

        MobileAds.setRequestConfiguration(
            RequestConfiguration.Builder().setTestDeviceIds(ids).build()
        )

        val paramsBuilder = ConsentRequestParameters.Builder()
        if (debugGeographyEea || ids.isNotEmpty()) {
            val debug = ConsentDebugSettings.Builder(activity)
            if (debugGeographyEea) {
                debug.setDebugGeography(ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA)
            }
            ids.forEach { debug.addTestDeviceHashedId(it) }
            paramsBuilder.setConsentDebugSettings(debug.build())
        }

        val info = UserMessagingPlatform.getConsentInformation(activity)
        consentInformation = info

        runOnHostThread {
            info.requestConsentInfoUpdate(
                activity,
                paramsBuilder.build(),
                {
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                        val error = formError?.let { "${it.errorCode}: ${it.message}" } ?: ""
                        if (formError != null) Log.w(TAG, "Consent form error $error")
                        onConsentGathered(error)
                    }
                },
                { requestError ->
                    val error = "${requestError.errorCode}: ${requestError.message}"
                    Log.w(TAG, "Consent info update failed $error")
                    // Consent from a previous session may still allow ads.
                    onConsentGathered(error)
                }
            )
        }

        // Consent obtained in a previous session: start the SDK in parallel.
        if (info.canRequestAds()) initializeMobileAds()
    }

    private fun onConsentGathered(error: String) {
        val canRequest = consentInformation?.canRequestAds() == true
        emitSignal(SIG_CONSENT_FINISHED, canRequest, error)
        if (canRequest) initializeMobileAds()
    }

    private fun initializeMobileAds() {
        if (!mobileAdsInitStarted.compareAndSet(false, true)) return
        val ctx = context
        backgroundExecutor.execute {
            MobileAds.initialize(ctx) {
                mobileAdsReady = true
                Log.i(TAG, "Mobile Ads SDK initialised")
                emitSignal(SIG_INITIALIZED)
            }
        }
    }

    @UsedByGodot
    fun is_initialized(): Boolean = mobileAdsReady

    @UsedByGodot
    fun can_request_ads(): Boolean = consentInformation?.canRequestAds() == true

    /** True when the game must offer a "Privacy settings" button (required in the EEA/UK). */
    @UsedByGodot
    fun is_privacy_options_required(): Boolean =
        consentInformation?.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    /** Shows the UMP privacy options form. Emits `privacy_options_closed(error)`. */
    @UsedByGodot
    fun show_privacy_options_form() {
        val activity = activity ?: return logNoActivity("show_privacy_options_form")
        runOnHostThread {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                emitSignal(SIG_PRIVACY_OPTIONS_CLOSED, formError?.let { "${it.errorCode}: ${it.message}" } ?: "")
            }
        }
    }

    /** Testing only: forgets the stored consent so the form shows again. */
    @UsedByGodot
    fun reset_consent() {
        val activity = activity ?: return logNoActivity("reset_consent")
        UserMessagingPlatform.getConsentInformation(activity).reset()
    }

    // ------------------------------------------------------------------
    // Interstitial
    // ------------------------------------------------------------------

    @UsedByGodot
    fun load_interstitial(adUnitId: String) {
        val activity = activity ?: return logNoActivity("load_interstitial")
        if (!checkCanLoad("interstitial")) {
            emitSignal(SIG_INTERSTITIAL_FAILED_TO_LOAD, adUnitId, -1, "Ads not initialised or consent not given")
            return
        }
        if (interstitialLoading) return
        interstitialLoading = true
        runOnHostThread {
            InterstitialAd.load(activity, adUnitId, AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        interstitialLoading = false
                        interstitialAd = ad
                        ad.fullScreenContentCallback = interstitialCallbacks()
                        emitSignal(SIG_INTERSTITIAL_LOADED, adUnitId)
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        interstitialLoading = false
                        interstitialAd = null
                        emitSignal(SIG_INTERSTITIAL_FAILED_TO_LOAD, adUnitId, error.code, error.message)
                    }
                })
        }
    }

    @UsedByGodot
    fun is_interstitial_loaded(): Boolean = interstitialAd != null

    @UsedByGodot
    fun show_interstitial() {
        val activity = activity ?: return logNoActivity("show_interstitial")
        val ad = interstitialAd
        if (ad == null) {
            emitSignal(SIG_INTERSTITIAL_FAILED_TO_SHOW, -1, "No interstitial loaded")
            return
        }
        interstitialAd = null // an ad object can only be shown once
        runOnHostThread { ad.show(activity) }
    }

    private fun interstitialCallbacks() = object : FullScreenContentCallback() {
        override fun onAdShowedFullScreenContent() = emitSignal(SIG_INTERSTITIAL_SHOWN)
        override fun onAdDismissedFullScreenContent() = emitSignal(SIG_INTERSTITIAL_DISMISSED)
        override fun onAdClicked() = emitSignal(SIG_INTERSTITIAL_CLICKED)
        override fun onAdFailedToShowFullScreenContent(error: AdError) =
            emitSignal(SIG_INTERSTITIAL_FAILED_TO_SHOW, error.code, error.message)
    }

    // ------------------------------------------------------------------
    // Rewarded
    // ------------------------------------------------------------------

    @UsedByGodot
    fun load_rewarded(adUnitId: String) {
        val activity = activity ?: return logNoActivity("load_rewarded")
        if (!checkCanLoad("rewarded")) {
            emitSignal(SIG_REWARDED_FAILED_TO_LOAD, adUnitId, -1, "Ads not initialised or consent not given")
            return
        }
        if (rewardedLoading) return
        rewardedLoading = true
        runOnHostThread {
            RewardedAd.load(activity, adUnitId, AdRequest.Builder().build(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        rewardedLoading = false
                        rewardedAd = ad
                        ad.fullScreenContentCallback = rewardedCallbacks()
                        emitSignal(SIG_REWARDED_LOADED, adUnitId)
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        rewardedLoading = false
                        rewardedAd = null
                        emitSignal(SIG_REWARDED_FAILED_TO_LOAD, adUnitId, error.code, error.message)
                    }
                })
        }
    }

    @UsedByGodot
    fun is_rewarded_loaded(): Boolean = rewardedAd != null

    @UsedByGodot
    fun show_rewarded() {
        val activity = activity ?: return logNoActivity("show_rewarded")
        val ad = rewardedAd
        if (ad == null) {
            emitSignal(SIG_REWARDED_FAILED_TO_SHOW, -1, "No rewarded ad loaded")
            return
        }
        rewardedAd = null
        runOnHostThread {
            ad.show(activity) { reward ->
                emitSignal(SIG_REWARDED_EARNED, reward.type, reward.amount)
            }
        }
    }

    private fun rewardedCallbacks() = object : FullScreenContentCallback() {
        override fun onAdShowedFullScreenContent() = emitSignal(SIG_REWARDED_SHOWN)
        override fun onAdDismissedFullScreenContent() = emitSignal(SIG_REWARDED_DISMISSED)
        override fun onAdClicked() = emitSignal(SIG_REWARDED_CLICKED)
        override fun onAdFailedToShowFullScreenContent(error: AdError) =
            emitSignal(SIG_REWARDED_FAILED_TO_SHOW, error.code, error.message)
    }

    // ------------------------------------------------------------------
    // Firebase Analytics
    // ------------------------------------------------------------------

    @UsedByGodot
    fun is_firebase_ready(): Boolean = analytics != null

    /**
     * Logs an Analytics event. Param values may be String, int, float or bool
     * (bools are sent as 1/0, since Analytics has no boolean type).
     */
    @UsedByGodot
    fun log_event(name: String, params: Dictionary) {
        val a = analytics ?: return
        val bundle = Bundle()
        for ((key, value) in params) {
            when (value) {
                is String -> bundle.putString(key, value)
                is Int -> bundle.putLong(key, value.toLong())
                is Long -> bundle.putLong(key, value)
                is Float -> bundle.putDouble(key, value.toDouble())
                is Double -> bundle.putDouble(key, value)
                is Boolean -> bundle.putLong(key, if (value) 1L else 0L)
                null -> Unit
                else -> bundle.putString(key, value.toString())
            }
        }
        a.logEvent(name, bundle)
    }

    @UsedByGodot
    fun set_user_property(name: String, value: String) {
        analytics?.setUserProperty(name, value.ifEmpty { null })
    }

    @UsedByGodot
    fun set_user_id(id: String) {
        analytics?.setUserId(id.ifEmpty { null })
    }

    @UsedByGodot
    fun set_analytics_collection_enabled(enabled: Boolean) {
        analytics?.setAnalyticsCollectionEnabled(enabled)
    }

    // ------------------------------------------------------------------

    private fun checkCanLoad(format: String): Boolean {
        val ok = mobileAdsInitStarted.get() && can_request_ads()
        if (!ok) Log.w(TAG, "Cannot load $format ad: call initialize() and wait for consent_finished first")
        return ok
    }

    private fun logNoActivity(method: String) {
        Log.e(TAG, "$method: no activity available")
    }
}
