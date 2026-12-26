load("//tools/base/bazel:bazel.bzl", "iml_module")

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.markdown.core",
    srcs = ["src"],
    iml_files = ["intellij.android.markdown.core.iml"],
    kotlin_use_compose = True,
    resources = ["resources"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    deps = [
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/adt-ui-compose:intellij.android.adt.ui.compose",
        "@intellij//:intellij.platform.jewel.markdown.extensions.gfmStrikethrough",
        "//prebuilts/tools/common/pele",
    ],
)

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.markdown.core.tests",
    iml_files = ["intellij.android.markdown.core.tests.iml"],
    kotlin_use_compose = True,
    test_class = "com.android.tools.idea.markdown.MarkdownCoreTestSuite",
    # do not sort: must match IML order
    test_deps = [
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/markdown/core:intellij.android.markdown.core",
        "//tools/adt/idea/adt-ui-compose:intellij.android.adt.ui.compose",
        "//tools/adt/idea/adt-ui-compose:intellij.android.adt.ui.compose.tests",
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/adt/idea/.idea/libraries:kotlin-test",
        "//tools/adt/idea/.idea/libraries:jetbrains.kotlinx.coroutines.test",
        "@intellij//:test-framework",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils",
        "//tools/adt/idea/.idea/libraries:truth",
    ],
    test_friends = ["//tools/adt/idea/markdown/core:intellij.android.markdown.core"],
    test_srcs = ["testSrc"],
    visibility = ["//visibility:public"],
)
