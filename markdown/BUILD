load("//tools/base/bazel:bazel.bzl", "iml_module")

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.markdown",
    srcs = ["src"],
    iml_files = ["intellij.android.markdown.iml"],
    kotlin_use_compose = True,
    resources = ["resources"],
    visibility = ["//visibility:public"],
    exports = ["//tools/adt/idea/markdown/core:intellij.android.markdown.core"],
    # do not sort: must match IML order
    deps = [
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/markdown/core:intellij.android.markdown.core",
        "//tools/adt/idea/adt-ui-compose:intellij.android.adt.ui.compose",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/studio-flags",
        "//tools/base/flags:studio.android.sdktools.flags",
        "@intellij//:com.intellij.java",
        "@intellij//:intellij.java.indexing",
        "@intellij//:intellij.libraries.coil",
        "@intellij//:intellij.platform.jewel.markdown.extensions.gfmStrikethrough",
        "@intellij//:intellij.platform.jewel.markdown.extensions.images",
        "@intellij//:org.intellij.plugins.markdown",
    ],
)

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.markdown.tests",
    iml_files = ["intellij.android.markdown.tests.iml"],
    kotlin_use_compose = True,
    test_class = "com.android.tools.idea.markdown.MarkdownTestSuite",
    # do not sort: must match IML order
    test_deps = [
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/markdown:intellij.android.markdown",
        "//tools/adt/idea/adt-ui-compose:intellij.android.adt.ui.compose",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/studio-flags",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//tools/base/flags:studio.android.sdktools.flags.tests",
        "@intellij//:org.intellij.plugins.markdown",
        "@intellij//:com.intellij.java",
        "@intellij//:intellij.platform.jewel.markdown.extensions.gfmStrikethrough",
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/adt/idea/.idea/libraries:jetbrains.kotlinx.coroutines.test",
        "@intellij//:test-framework",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils",
        "//tools/adt/idea/.idea/libraries:truth",
    ],
    test_friends = ["//tools/adt/idea/markdown:intellij.android.markdown"],
    test_srcs = ["testSrc"],
    visibility = ["//visibility:public"],
)
