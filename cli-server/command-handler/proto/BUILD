load("@com_google_protobuf//bazel:proto_library.bzl", "proto_library")
load("//tools/base/bazel:proto.bzl", "kotlin_proto_library")

package(default_visibility = ["//visibility:public"])

exports_files(["cli_commands.proto"])

proto_library(
    name = "cli_commands_proto_lib",
    srcs = ["cli_commands.proto"],
    strip_import_prefix = "/tools/adt/idea/cli-server/command-handler/proto",
)

kotlin_proto_library(
    name = "cli_commands_proto",
    srcs = ["cli_commands.proto"],
    grpc_support = True,
    proto_deps = ["//tools/base/bazel:grpc-common-java_proto_srcs"],
)
