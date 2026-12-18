load("@com_google_protobuf//bazel:proto_library.bzl", "proto_library")
load("//tools/base/bazel:proto.bzl", "kotlin_proto_library")

package(default_visibility = ["//visibility:public"])

exports_files(["studio_cli_service.proto"])

proto_library(
    name = "studio_cli_service_proto_lib",
    srcs = ["studio_cli_service.proto"],
    strip_import_prefix = "/tools/adt/idea/cli-server/server/proto",
)

kotlin_proto_library(
    name = "studio_cli_service_kt_proto",
    srcs = ["studio_cli_service.proto"],
    grpc_support = True,
    proto_deps = ["//tools/base/bazel:grpc-common-java_proto_srcs"],
)
