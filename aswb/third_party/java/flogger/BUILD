load("@rules_java//java:defs.bzl", "java_library")

java_library(
    name = "flogger",
    visibility = ["//visibility:public"],
    exports = [
        "@maven//:com.google.flogger.flogger",
    ],
    runtime_deps = [
        "@maven//:com.google.flogger.flogger-system-backend",
    ],
)
