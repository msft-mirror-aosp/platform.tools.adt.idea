load("@rules_android//android:rules.bzl", "android_binary")

android_binary(
    name = "tone-generator",
    testonly = True,
    srcs = glob(["app/src/main/java/**/*.java"]),
    custom_package = "com.android.tools.tonegenerator",
    javacopts = [
        "-source",
        "8",
        "-target",
        "8",
    ],
    manifest = "app/src/main/AndroidManifest.xml",
    manifest_values = {
        "minSdkVersion": "26",
        "versionCode": "1",
        "versionName": "1.0",
        "targetSdkVersion": "36",
    },
    target_compatible_with = select({
        "//tools/base/bazel/platforms:windows_host": ["@platforms//:incompatible"],
        "//conditions:default": [],
    }),
    visibility = ["//tools/adt/idea/streaming:__pkg__"],
)
