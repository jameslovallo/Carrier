package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

private val firebaseInitLock = Any()

/**
 * Ensures the default [FirebaseApp] is initialized before Firebase App Check or AI Logic is used.
 *
 * Uses standard `FirebaseApp.initializeApp(context)` first, and if `FirebaseOptions.fromResource`
 * returns `null` (for example, if `StringResourceValueReader` cannot resolve resources via GMS
 * common package lookup), falls back to reading the generated `google-services.json` string
 * resources directly from [Context.getPackageName].
 */
fun ensureFirebaseAppInitialized(context: Context): FirebaseApp? {
    val appContext = context.applicationContext ?: context
    synchronized(firebaseInitLock) {
        try {
            return FirebaseApp.getInstance()
        } catch (_: IllegalStateException) {
            // Default app is not initialized yet.
        }

        val initialized = try {
            FirebaseApp.initializeApp(appContext)
        } catch (e: Exception) {
            Log.e(TAG, "Default FirebaseApp.initializeApp(context) failed", e)
            null
        }
        if (initialized != null) {
            return initialized
        }

        val fallbackOptions = buildFirebaseOptionsFromPackageResources(appContext)
        if (fallbackOptions == null) {
            Log.e(
                TAG,
                "FirebaseApp could not be initialized: google_app_id or google_api_key string " +
                    "resource is missing in package ${appContext.packageName}.",
            )
            return null
        }

        return try {
            FirebaseApp.initializeApp(appContext, fallbackOptions).also {
                Log.i(TAG, "FirebaseApp initialized via package resource fallback.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallback FirebaseApp.initializeApp(context, options) failed", e)
            null
        }
    }
}

internal fun buildFirebaseOptionsFromPackageResources(context: Context): FirebaseOptions? {
    val applicationId = context.getPackageStringResource("google_app_id") ?: return null
    val apiKey = context.getPackageStringResource("google_api_key") ?: return null
    return FirebaseOptions.Builder()
        .setApplicationId(applicationId)
        .setApiKey(apiKey)
        .apply {
            context.getPackageStringResource("project_id")?.let(::setProjectId)
            context.getPackageStringResource("gcm_defaultSenderId")?.let(::setGcmSenderId)
            context.getPackageStringResource("google_storage_bucket")?.let(::setStorageBucket)
            context.getPackageStringResource("firebase_database_url")?.let(::setDatabaseUrl)
            context.getPackageStringResource("ga_trackingId")?.let(::setGaTrackingId)
            context.getPackageStringResource(RECAPTCHA_SITE_KEY_RES)?.let(::setRecaptchaSiteKey)
        }
        .build()
}

private fun Context.getPackageStringResource(name: String): String? {
    val resId = resources.getIdentifier(name, "string", packageName)
    if (resId == 0) return null
    return getString(resId).takeIf { it.isNotBlank() }
}

/**
 * Configures Firebase App Check before any UI, ViewModel, or Firebase AI Logic call.
 *
 * Must be called from `MainActivity.onCreate()` with the launch `intent` so debug tokens passed
 * via `FIREBASE_APPCHECK_DEBUG_TOKEN` are persisted synchronously with `.commit()`.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val firebaseApp = ensureFirebaseAppInitialized(context)
        if (firebaseApp == null) {
            Log.e(TAG, "Skipping App Check setup because default FirebaseApp failed to initialize.")
            return
        }

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = firebaseApp.persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE,
                )
                // Synchronous commit() is required so DebugAppCheckProviderFactory sees the token immediately.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance(firebaseApp).installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance(),
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val siteKey = context.getPackageStringResource(RECAPTCHA_SITE_KEY_RES)
            if (siteKey != null) {
                FirebaseAppCheck.getInstance(firebaseApp).installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey),
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found or blank in package.")
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
