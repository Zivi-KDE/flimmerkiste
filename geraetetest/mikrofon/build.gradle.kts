// Winzige App nur für den Gerätetest. Sie nimmt ein paar Sekunden auf, ohne den Audiofokus anzufordern.
plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "de.zivi.mikrofontest"
    compileSdk = 36
    defaultConfig { minSdk = 26; targetSdk = 36 }
}
