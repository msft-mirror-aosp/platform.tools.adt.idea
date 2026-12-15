This is data for:

 * FileResourceReaderTest
 * ApkResourceRepositoryTest

The content of `apk-for-local-test.ap_` was produced by the following steps:

1. running `./gradlew :feature:interests:testDemoDebugUnitTest` in the
`nowinandroid` app source code
2. copying entries required for the tests from `feature/interests/build/intermediates/apk_for_local_test/demoDebugUnitTest/apk-for-local-test.ap_`
into this `apk-for-local-test.ap_` archive with `zip -U <path to demoDebugUnitTest folder>/apk-for-local-test.ap_ "res/drawable-anydpi-v24/ic_placeholder_default.xml" "resources.arsc" --out apk-for-local-test.ap_`

The content of `apk-with-plurals.ap_` was produced by the following steps:

1. running `./gradlew :compose:animation:animation:integration-tests:animation-demos:testDebugUnitTest` in the
`frameworks/support` of `androidx`
2. copying entries required for the tests from `out/androidx/compose/animation/animation/integration-tests/animation-demos/build/intermediates/apk_for_local_test/debugUnitTest/packageDebugUnitTestForUnitTest/apk-for-local-test.ap_`
   into this `apk-with-plurals.ap_` archive with `zip -U <path to demoUnitTest folder>/apk-for-local-test.ap_ "resources.arsc" --out apk-with-plurals.ap_`

The content of `apk-all-resources.ap_` was produced bby the following steps:

1. running `./gradlew :lib:testDebugUnitTest` in the `Allresources`
2. copying `Allresources/lib/build/intermediates/apk_for_local_test/debugUnitTest/apk-for-local-test.ap_` to `apk-all-resources.ap_`

The content of `apk-resource-aliases.ap_` was produced by the following steps (using `aapt2` from
`prebuilts/studio/sdk/linux/build-tools/36.0.0` and `android.jar` from `prebuilts/studio/sdk/linux/platforms/android-36`):

1. `aapt2 compile --dir ResourceAliases/res -o compiled.zip`
2. `aapt2 link -I prebuilts/studio/sdk/linux/platforms/android-36/android.jar --manifest ResourceAliases/AndroidManifest.xml -o out.apk compiled.zip`
3. copying `resources.arsc` from `out.apk` into `apk-resource-aliases.ap_` with `zip -X apk-resource-aliases.ap_ resources.arsc`

The content of `apk-density-bitmaps.ap_` was produced the same way from `DensityBitmaps` (the mdpi and nodpi PNGs are 2x2 and the xxhdpi PNG is 6x6, all opaque red squares):

1. `aapt2 compile --dir DensityBitmaps/res -o compiled.zip`
2. `aapt2 link -I prebuilts/studio/sdk/linux/platforms/android-36/android.jar --manifest DensityBitmaps/AndroidManifest.xml -o out.apk compiled.zip`
3. copying `resources.arsc` from `out.apk` into `apk-density-bitmaps.ap_` with `zip -X apk-density-bitmaps.ap_ resources.arsc`
