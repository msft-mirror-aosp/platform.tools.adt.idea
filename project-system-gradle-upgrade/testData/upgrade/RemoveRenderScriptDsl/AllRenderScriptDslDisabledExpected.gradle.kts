plugins {
  id("com.android.application")
}

android {
  compileSdk = 34
  defaultConfig {
    minSdk = 24
  }
  flavorDimensions += listOf("tier")
  productFlavors {
    create("demo") {
      dimension = "tier"
    }
    create("full") {
    }
  }
  buildTypes {
    getByName("release") {
      isMinifyEnabled = true
    }
    create("staging") {
    }
  }
}
