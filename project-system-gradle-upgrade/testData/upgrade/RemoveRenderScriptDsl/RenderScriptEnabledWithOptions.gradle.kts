plugins {
  id("com.android.application")
}

android {
  compileSdk = 34
  defaultConfig {
    renderscriptTargetApi = 21
  }
  buildFeatures {
    renderScript = true
  }
}
