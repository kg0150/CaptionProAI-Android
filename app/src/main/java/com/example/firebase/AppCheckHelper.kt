package com.example.firebase

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

// App Check contract keys defined by the Firebase SDK and runtime harness.
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

enum class AppCheckMode {
    UNINITIALIZED,
    DEBUG_PROVIDER,
    RELEASE_RECAPTCHA,
    RELEASE_MISSING_SITE_KEY,
    INIT_FAILED
}

data class AppCheckStatus(
    val mode: AppCheckMode,
    val isReady: Boolean,
    val detail: String
)

object AppCheckRegistry {
    @Volatile
    var lastStatus: AppCheckStatus = AppCheckStatus(
        mode = AppCheckMode.UNINITIALIZED,
        isReady = false,
        detail = "App Check has not been initialized yet."
    )
        private set

    internal fun update(status: AppCheckStatus) {
        lastStatus = status
    }

    internal fun isValidReleaseSiteKey(candidate: String?): Boolean {
        val trimmed = candidate?.trim().orEmpty()
        if (trimmed.isBlank()) return false
        val upper = trimmed.uppercase()
        return !upper.startsWith("YOUR_") &&
            !upper.startsWith("REPLACE_") &&
            !upper.contains("PLACEHOLDER") &&
            trimmed != "TODO"
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    configureAppCheck(context = context, intent = intent, isDebugBuild = BuildConfig.DEBUG)
}

internal fun configureAppCheck(
    context: Context,
    intent: Intent?,
    isDebugBuild: Boolean,
    installProvider: Boolean = true
): AppCheckStatus {
    val status = try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (isDebugBuild) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Must use synchronous commit() so secret is persisted before DebugAppCheckProviderFactory reads it
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            if (installProvider) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
            }
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
            AppCheckStatus(
                mode = AppCheckMode.DEBUG_PROVIDER,
                isReady = true,
                detail = "Debug App Check provider active."
            )
        } else {
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            val rawSiteKey = if (resId != 0) context.getString(resId) else null
            if (AppCheckRegistry.isValidReleaseSiteKey(rawSiteKey)) {
                val siteKey = rawSiteKey!!.trim()
                if (installProvider) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                }
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                AppCheckStatus(
                    mode = AppCheckMode.RELEASE_RECAPTCHA,
                    isReady = true,
                    detail = "Release reCAPTCHA Enterprise App Check active."
                )
            } else {
                val reason = "Missing reCAPTCHA Enterprise Android site key (strings/recaptcha_site_key) for release build."
                Log.e(TAG, reason)
                AppCheckStatus(
                    mode = AppCheckMode.RELEASE_MISSING_SITE_KEY,
                    isReady = false,
                    detail = reason
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
        AppCheckStatus(
            mode = AppCheckMode.INIT_FAILED,
            isReady = false,
            detail = "Failed to initialize Firebase App Check: ${e.localizedMessage ?: e::class.java.simpleName}"
        )
    }

    AppCheckRegistry.update(status)
    return status
}
