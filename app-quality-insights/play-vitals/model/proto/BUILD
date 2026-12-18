load("@com_google_protobuf//bazel:proto_library.bzl", "proto_library")
load("@rules_rust_prost//:defs.bzl", "rust_prost_library")
load("//tools/base/bazel:proto.bzl", "kotlin_proto_library")

package(default_visibility = ["//visibility:public"])

# The Play Vitals protos, for languages other than Kotlin.
proto_library(
    name = "play_vitals_proto_lib",
    srcs = glob(["**/*.proto"]),
    # The protos import each other by file name ("common.proto").
    strip_import_prefix = "/tools/adt/idea/app-quality-insights/play-vitals/model/proto",
    visibility = ["//visibility:public"],
    deps = [
        "@com_google_protobuf//:duration_proto",
        "@com_google_protobuf//:timestamp_proto",
        "@googleapis//google/type:datetime_proto",
        "@googleapis//google/type:decimal_proto",
    ],
)

rust_prost_library(
    name = "play_vitals_rust_proto",
    proto = ":play_vitals_proto_lib",
    visibility = ["//visibility:public"],
)

kotlin_proto_library(
    name = "play_vitals_kt_proto",
    srcs = glob(["**/*.proto"]),
    grpc_support = True,
    proto_deps = ["//tools/base/bazel:grpc-common-java_proto_srcs"],
)
