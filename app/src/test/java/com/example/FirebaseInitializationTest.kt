package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.buildFirebaseOptionsFromPackageResources
import com.example.ai.ensureFirebaseAppInitialized
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseInitializationTest {

    @Test
    fun firebaseOptionsFromResource_loadsGoogleServicesConfig() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val options = FirebaseOptions.fromResource(context)
        assertNotNull("Expected FirebaseOptions from google-services.json resources", options)
        assertEquals("gen-lang-client-0969064187", options?.projectId)
    }

    @Test
    fun buildFirebaseOptionsFromPackageResources_loadsRequiredFields() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val options = buildFirebaseOptionsFromPackageResources(context)
        assertNotNull("Expected fallback FirebaseOptions from package string resources", options)
        assertEquals("1:69539795454:android:75721cd4542e9db850f0af", options?.applicationId)
        assertEquals("gen-lang-client-0969064187", options?.projectId)
    }

    @Test
    fun ensureFirebaseAppInitialized_returnsDefaultInstance() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = ensureFirebaseAppInitialized(context)
        assertNotNull("Expected default FirebaseApp to initialize", app)
        assertEquals(FirebaseApp.DEFAULT_APP_NAME, app?.name)
    }

    @Test
    fun firebaseAiGenerativeModel_initializesWithoutDefaultAppError() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = ensureFirebaseAppInitialized(context)
        assertNotNull(app)

        val model = Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = generationConfig {
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
        assertNotNull(model)
    }
}
