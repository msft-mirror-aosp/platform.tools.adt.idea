load("//tools/adt/idea/emulator-snapshots:emulator_test_env.bzl", "emulator_test_jvm_flags")
load("//tools/base/bazel:bazel.bzl", "iml_module", "iml_test")
load("//tools/base/bazel:proto.bzl", "android_java_proto_library")

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.streaming",
    srcs = ["src"],
    iml_files = ["intellij.android.streaming.iml"],
    resources = ["resources"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    runtime_deps = ["//tools/adt/idea/.idea/libraries:ffmpeg-platform"],
    # do not sort: must match IML order
    deps = [
        "@intellij//:intellij-sdk",
        "@intellij//:com.intellij.java",
        "@intellij//:org.jetbrains.kotlin",
        "//tools/adt/idea/analytics",
        "//tools/analytics-library/crash:analytics-crash",
        "//tools/analytics-library/shared:analytics-shared",
        "//tools/analytics-library/tracker:analytics-tracker",
        "//tools/base/adblib:studio.android.sdktools.adblib",
        "//tools/base/adblib-tools:studio.android.sdktools.adblib.tools",
        "//tools/base/device-provisioner:studio.android.sdktools.device-provisioner",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//tools/adt/idea/android-adb:intellij.android.adb",
        "//tools/adt/idea/android-adb-ui:intellij.android.adb.ui",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui",
        "//tools/adt/idea/artwork:intellij.android.artwork",
        "//tools/adt/idea/avd:intellij.android.avd",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/android:intellij.android.core",
        "//tools/adt/idea/jps-model:intellij.android.jps.model",
        "//tools/adt/idea/project-system:intellij.android.projectSystem",
        "//tools/adt/idea/render-resources:intellij.android.render-resources",
        "//tools/adt/idea/.idea/libraries:emulator-proto",
        "//tools/adt/idea/.idea/libraries:ffmpeg",
        "//tools/adt/idea/.idea/libraries:studio-analytics-proto",
        "//tools/adt/idea/.idea/libraries:studio-grpc",
        "//tools/adt/idea/.idea/libraries:studio-proto",
    ],
)

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.streaming.tests",
    iml_files = ["intellij.android.streaming.tests.iml"],
    split_test_targets = {
        "benchmark": {
            "test_filter": "com.android.tools.idea.streaming.benchmark",
        },
        "core": {
            "test_filter": "com.android.tools.idea.streaming.core",
        },
        "device": {
            "test_filter": "com.android.tools.idea.streaming.device",
        },
        "emulator": {
            "test_filter": "com.android.tools.idea.streaming.emulator",
        },
        "uisettings": {
            "test_filter": "com.android.tools.idea.streaming.uisettings",
        },
        "other": {},
    },
    test_class = "com.android.tools.idea.streaming.StreamingTestSuite",
    test_data = [
        "//prebuilts/studio/sdk:platforms/latest",
        "//tools/adt/idea/android/testData",
        "//tools/adt/idea/artwork:device-art-resources",
        "//tools/adt/idea/streaming/native:libimage_converter.prebuilt",
        "//tools/adt/idea/streaming/native:libvideo_decoder.prebuilt",
        "//tools/adt/idea/streaming/testData",
    ],
    # do not sort: must match IML order
    test_deps = [
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/analytics-library/crash:analytics-crash",
        "//tools/base/adblib:studio.android.sdktools.adblib",
        "//tools/analytics-library/testing:android.sdktools.analytics-testing",
        "//tools/base/device-provisioner:studio.android.sdktools.device-provisioner",
        "//tools/base/fakeadbserver:studio.android.sdktools.fakeadbserver",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/android-adb:intellij.android.adb",
        "//tools/adt/idea/android-adb:intellij.android.adb.testUtil",
        "//tools/adt/idea/android-adb-ui:intellij.android.adb.ui",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui",
        "//tools/adt/idea/artwork:intellij.android.artwork",
        "//tools/adt/idea/avd:intellij.android.avd",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/android:intellij.android.core",
        "//tools/adt/idea/streaming:intellij.android.streaming",
        "//tools/adt/idea/streaming:intellij.android.streaming.testUtil",
        "//tools/adt/idea/android-test-framework:intellij.android.testFramework",
        "//tools/adt/idea/.idea/libraries:emulator-proto",
        "//tools/adt/idea/.idea/libraries:ffmpeg",
        "//tools/adt/idea/.idea/libraries:jetbrains.kotlinx.coroutines.test",
        "//tools/adt/idea/.idea/libraries:jimfs",
        "//tools/adt/idea/.idea/libraries:kotlin-test",
        "//tools/adt/idea/.idea/libraries:mockito",
        "//tools/adt/idea/.idea/libraries:mockito-kotlin",
        "//tools/adt/idea/.idea/libraries:studio-analytics-proto",
        "//tools/adt/idea/.idea/libraries:studio-grpc",
        "@intellij//:com.intellij.platform.images",
        "@intellij//:intellij.webp",
        "//tools/adt/idea/.idea/libraries:studio-proto",
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/.idea/libraries:truth",
        "//tools/adt/idea/project-system:intellij.android.projectSystem",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui.tests",
        "//tools/base/device-provisioner:studio.android.sdktools.device-provisioner.tests",
        "//tools/base/adblib:studio.android.sdktools.adblib.tests",
        "//tools/base/sdklib:studio.android.sdktools.sdklib.tests",
    ],
    test_friends = ["//tools/adt/idea/streaming:intellij.android.streaming"],
    test_srcs = ["testSrc"],
    visibility = ["//visibility:public"],
    runtime_deps = ["//tools/adt/idea/.idea/libraries:ffmpeg-platform"],
    # do not sort: must match IML order
    deps = ["@intellij//:com.intellij.java"],
)

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.streaming.integration",
    enable_tests = False,  # Integration tests have to run alone
    iml_files = ["intellij.android.streaming.integration.iml"],
    # do not sort: must match IML order
    test_deps = [
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/base/adblib-tools:studio.android.sdktools.adblib.tools",
        "//tools/base/device-provisioner:studio.android.sdktools.device-provisioner",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/as-driver:as-driver.utils",
        "//tools/adt/idea/android-adb:intellij.android.adb",
        "//tools/adt/idea/android-adb:intellij.android.adb.testUtil",
        "//tools/adt/idea/android-adb-ui:intellij.android.adb.ui",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui",
        "//tools/adt/idea/artwork:intellij.android.artwork",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/android:intellij.android.core",
        "//tools/adt/idea/project-system:intellij.android.projectSystem",
        "//tools/adt/idea/project-system-gradle:intellij.android.projectSystem.gradle",
        "//tools/adt/idea/project-system-gradle-models:intellij.android.projectSystem.gradle.models",
        "//tools/adt/idea/streaming:intellij.android.streaming",
        "//tools/adt/idea/android-test-framework:intellij.android.testFramework",
        "//tools/adt/idea/.idea/libraries:kotlin-test",
        "//tools/adt/idea/.idea/libraries:mockito",
        "@intellij//:intellij-sdk",
        "@intellij//:com.intellij.java",
        "//tools/adt/idea/.idea/libraries:truth",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui.tests",
        "//tools/base/flags:studio.android.sdktools.flags.tests",
    ],
    test_friends = ["//tools/adt/idea/streaming:intellij.android.streaming"],
    test_srcs = ["integration"],
    visibility = ["//visibility:public"],
    # do not sort: must match IML order
    deps = ["//tools/base/adblib:studio.android.sdktools.adblib"],
)

iml_test(
    name = "ScreenSharingAgentTest",
    size = "large",  # Involves starting an emulator, and running multiple tests on that emulator
    data = [
        "//prebuilts/studio/sdk:emulator_next",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        "//tools/adt/idea/streaming/integration/event-logger",
        "//tools/adt/idea/streaming/integration/tone-generator",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = emulator_test_jvm_flags(
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        is_emu_next = True,
    ),
    module = ":intellij.android.streaming.integration",
    tags = [
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_mac = ["manual"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.device.ScreenSharingAgentTestSuite",
)

iml_test(
    name = "ScreenSharingAgentDeviceTest",
    size = "large",  # Runs manually against a local or remote physical device. Remote devices are connected to via `android device remote`.
    data = [
        "//tools/adt/idea/streaming/integration/event-logger",
        "//tools/adt/idea/streaming/integration/tone-generator",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/arm64-v8a/libscreen-sharing-agent.so",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/armeabi-v7a/libscreen-sharing-agent.so",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86/libscreen-sharing-agent.so",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = [
        # Local physical device: --test_env=SCREEN_SHARING_AGENT_TEST_DEVICE_SERIAL=<serial>
        # Remote device (via `android device remote`): --test_env=HOME
        #   and --test_env=SCREEN_SHARING_AGENT_TEST_REMOTE_DEVICE=<codename>/<api>
        #   or --test_env=SCREEN_SHARING_AGENT_TEST_REMOTE_RESERVATION=<id>
        #   (optional: SCREEN_SHARING_AGENT_TEST_REMOTE_PROJECT=<project>, SCREEN_SHARING_AGENT_TEST_ANDROID_CLI=<path>)
        # Matching JVM flags (-Dscreen.sharing.agent.test.*) are also supported.
        "-Dscreen.sharing.agent.test.device.required=true",
    ],
    module = ":intellij.android.streaming.integration",
    tags = [
        "local",
        "manual",
        "noci:studio-win",
    ],
    test_class = "com.android.tools.idea.streaming.device.ScreenSharingAgentTestSuite",
)

iml_test(
    name = "RemoteDeviceConnectionTest",
    size = "small",
    module = ":intellij.android.streaming.integration",
    tags = [
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.device.RemoteDeviceConnectionTest",
)

iml_test(
    name = "ScreenSharingAgentApi33Test",
    size = "large",  # Involves starting an emulator, and running multiple tests on that emulator
    data = [
        "//prebuilts/studio/sdk:emulator",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:system_image_android-33_default",
        "//tools/adt/idea/streaming/integration/event-logger",
        "//tools/adt/idea/streaming/integration/tone-generator",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = emulator_test_jvm_flags(
        "//prebuilts/studio/sdk:system_image_android-33_default",
    ) + [
        "-Dscreen.sharing.agent.test.system.image=API_33",
    ],
    module = ":intellij.android.streaming.integration",
    tags = [
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_mac = ["manual"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.device.ScreenSharingAgentTestSuite",
)

iml_test(
    name = "ScreenSharingAgentFoldableTest",
    size = "large",  # Involves starting a foldable emulator and exercising device state transitions
    data = [
        "//prebuilts/studio/sdk:emulator_next",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        "//tools/adt/idea/streaming/integration/event-logger",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = emulator_test_jvm_flags(
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        is_emu_next = True,
    ),
    module = ":intellij.android.streaming.integration",
    tags = [
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_mac = ["manual"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.device.ScreenSharingAgentFoldableTestSuite",
)

iml_test(
    name = "EmulatorUiSettingsIntegrationTest",
    size = "large",  # Involves starting an emulator, and running a test on that emulator
    data = [
        "//prebuilts/studio/sdk:emulator_next",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:platforms/latest",
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        "//tools/adt/idea/streaming/integration/languages",
        "//tools/adt/idea/streaming/integration/languages:resource-files",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = emulator_test_jvm_flags(
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        is_emu_next = True,
    ),
    module = ":intellij.android.streaming.integration",
    tags = [
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_mac = ["manual"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.uisettings.EmulatorUiSettingsIntegrationTestSuite",
)

iml_test(
    name = "DeviceUiSettingsIntegrationTest",
    size = "large",  # Involves starting an emulator, and running a test on that emulator
    data = [
        "//prebuilts/studio/sdk:emulator_next",
        "//prebuilts/studio/sdk:platform-tools",
        "//prebuilts/studio/sdk:platforms/latest",
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        "//tools/adt/idea/streaming/integration/languages",
        "//tools/adt/idea/streaming/integration/languages:resource-files",
        "//tools/adt/idea/streaming/screen-sharing-agent",
        "//tools/adt/idea/streaming/screen-sharing-agent:native/x86_64/libscreen-sharing-agent.so",
    ],
    jvm_flags = emulator_test_jvm_flags(
        "//prebuilts/studio/sdk:system_image_android-37.2_default",
        is_emu_next = True,
    ),
    module = ":intellij.android.streaming.integration",
    tags = [
        "ci:studio-linux_very_flaky",
        "noci:studio-linux",
        "noci:studio-win",
    ],
    tags_linux = ["block-network"],
    tags_mac = ["manual"],
    tags_windows = ["manual"],
    test_class = "com.android.tools.idea.streaming.uisettings.DeviceUiSettingsIntegrationTestSuite",
)

# managed by go/iml_to_build
iml_module(
    name = "intellij.android.streaming.testUtil",
    iml_files = ["intellij.android.streaming.testUtil.iml"],
    # do not sort: must match IML order
    test_deps = [
        "//tools/adt/idea/.idea/libraries:junit4",
        "//tools/base/adblib:studio.android.sdktools.adblib",
        "//tools/base/annotations:studio.android.sdktools.android-annotations",
        "//tools/base/common:studio.android.sdktools.common",
        "//tools/base/device-provisioner:studio.android.sdktools.device-provisioner",
        "//tools/base/fakeadbserver:studio.android.sdktools.fakeadbserver",
        "//tools/base/flags:studio.android.sdktools.flags",
        "//tools/base/testutils:studio.android.sdktools.testutils",
        "//tools/adt/idea/android-adb:intellij.android.adb",
        "//tools/adt/idea/android-adb:intellij.android.adb.testUtil",
        "//tools/adt/idea/adt-testutils:intellij.android.adt.testutils",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui",
        "//tools/adt/idea/android-common:intellij.android.common",
        "//tools/adt/idea/android:intellij.android.core",
        "//tools/adt/idea/streaming:intellij.android.streaming",
        "//tools/adt/idea/android-test-framework:intellij.android.testFramework",
        "//tools/adt/idea/.idea/libraries:emulator-proto",
        "//tools/adt/idea/.idea/libraries:ffmpeg",
        "//tools/adt/idea/.idea/libraries:mockito",
        "//tools/adt/idea/.idea/libraries:mockito-kotlin",
        "//tools/adt/idea/.idea/libraries:studio-grpc",
        "//tools/adt/idea/.idea/libraries:studio-proto",
        "@intellij//:intellij-sdk",
        "//tools/adt/idea/.idea/libraries:truth",
        "//tools/adt/idea/artwork:intellij.android.artwork",
        "//tools/adt/idea/project-system:intellij.android.projectSystem",
        "//tools/adt/idea/adt-ui:intellij.android.adt.ui.tests",
        "//tools/base/adblib:studio.android.sdktools.adblib.tests",
        "//tools/base/sdklib:studio.android.sdktools.sdklib.tests",
    ],
    test_friends = ["//tools/adt/idea/streaming:intellij.android.streaming"],
    test_srcs = ["testUtil"],
    test_tags = ["manual"],  # testUtil is TEST scoped but contains no runnable tests
    visibility = ["//visibility:public"],
    runtime_deps = ["//tools/adt/idea/.idea/libraries:ffmpeg-platform"],
    # do not sort: must match IML order
    deps = ["@intellij//:com.intellij.java"],
)

android_java_proto_library(
    name = "emulator_java_proto",
    srcs = [
        "@aemu//protos/services/emulator-controller:emulator_controller.proto",
        "@aemu//protos/services/incubating/car:VehicleHalProto.proto",
        "@aemu//protos/services/incubating/car:car_service.proto",
        "@aemu//protos/services/incubating/car:sensor_session.proto",
        "@aemu//protos/services/incubating/car:vehicle_service.proto",
        "@aemu//protos/services/incubating/modem:modem_service.proto",
        "@aemu//protos/services/incubating/virtualscene:virtual_scene_service.proto",
        "@aemu//protos/services/snapshot:snapshot.proto",
        "@aemu//protos/services/snapshot:snapshot_service.proto",
        "@aemu//protos/services/ui-controller:ui_controller_service.proto",
        "@aemu//protos/services/webrtc:ice_config.proto",
        "@aemu//protos/services/webrtc:rtc_service_v2.proto",
    ],
    grpc_support = True,
    visibility = ["//visibility:public"],
)
