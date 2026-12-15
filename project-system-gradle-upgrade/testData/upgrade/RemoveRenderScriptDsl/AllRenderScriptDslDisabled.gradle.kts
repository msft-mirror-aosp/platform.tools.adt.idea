plugins {
  id("com.android.application")
}

android {
  compileSdk = 34
  defaultConfig {
    minSdk = 24
    renderscriptTargetApi = 21
    renderscriptSupportModeEnabled = true
    renderscriptSupportModeBlasEnabled = false
    renderscriptNdkModeEnabled = false
  }
  flavorDimensions += listOf("tier")
  productFlavors {
    create("demo") {
      dimension = "tier"
      renderscriptTargetApi = 21
      renderscriptSupportModeEnabled = false
      renderscriptSupportModeBlasEnabled = false
      renderscriptNdkModeEnabled = true
    }
    create("full") {
      renderscriptTargetApi = 24
    }
  }
  buildTypes {
    getByName("debug") {
      isRenderscriptDebuggable = true
      renderscriptOptimLevel = 1
    }
    getByName("release") {
      isMinifyEnabled = true
      setRenderscriptDebuggable(false)
      setRenderscriptOptimLevel(3)
    }
    create("staging") {
      renderscriptOptimLevel = 2
    }
  }
  buildFeatures {
    renderScript = false
  }
  sourceSets {
    getByName("main") {
      renderscript {
        srcDir("src/main/rs")
      }
    }
  }
  sourceSets.getByName("debug").renderscript.srcDir("src/debug/rs")
}
