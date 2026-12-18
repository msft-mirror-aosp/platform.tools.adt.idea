#  Copyright (C) 2026 The Android Open Source Project
#
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#
#       http://www.apache.org/licenses/LICENSE-2.0
#
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

import os
import unittest
import zipfile
from tools.adt.idea.studio import plugin_classpath


def get_path(name):
  return os.path.join(os.getenv("TEST_TMPDIR"), name)


def create_jar(name, contents):
  path = get_path(name)
  with zipfile.ZipFile(path, "w") as jar:
    for entry, content in contents.items():
      jar.writestr(entry, content)
  return path


def read_file(path):
  with open(path, "rb") as f:
    return f.read()


def write_jar(path, contents):
  os.makedirs(os.path.dirname(path), exist_ok=True)
  with zipfile.ZipFile(path, "w") as jar:
    for entry, content in contents.items():
      jar.writestr(entry, content)


def write_index(path, version, product_descriptor, plugins):
  """Writes an index the way IntelliJ's build would, with the plugins and files in the given order."""
  with open(path, "wb") as f:
    writer = plugin_classpath._DataWriter(f)
    writer.write_byte(version)
    writer.write_sized(product_descriptor)
    writer.write_short(len(plugins))
    for plugin_dir, descriptor, files in plugins:
      writer.write_short(len(files))
      writer.write_utf(plugin_dir)
      writer.write_sized(descriptor)
      for file in files:
        writer.write_utf(file)


class PluginClasspathTest(unittest.TestCase):
  """Tests the generator of plugins/plugin-classpath.txt."""

  def test_format(self):
    product_jar = create_jar("product.jar", {"META-INF/AndroidStudioPlugin.xml": "P"})
    jar = create_jar("a.jar", {"META-INF/plugin.xml": "D"})
    out = get_path("format.txt")
    plugin_classpath.main([
        "--out", out,
        "--product_jar", product_jar,
        "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
        "--plugin_jar", "a/lib/a.jar=" + jar,
    ])
    self.assertEqual(
        b"\x03"  # format version
        b"\x00\x00\x00\x01P"  # product descriptor
        b"\x00\x01"  # number of plugins
        b"\x00\x01"  # number of files of the plugin
        b"\x00\x01a"  # plugin directory
        b"\x00\x00\x00\x01D"  # plugin descriptor
        b"\x00\x09lib/a.jar",  # file
        read_file(out))

  def test_plugin_classpath(self):
    product_jar = create_jar("resources.jar", {
        "META-INF/AndroidStudioPlugin.xml": "<idea-plugin>product</idea-plugin>",
        "idea/AndroidStudioApplicationInfo.xml": "<component/>",
    })
    plugin_jars = {
        # The jar named after the plugin does not have the descriptor, so core.jar goes first.
        "alpha/lib/alpha.jar": create_jar("alpha.jar", {"a/A.class": ""}),
        "alpha/lib/core.jar": create_jar("core.jar", {"META-INF/plugin.xml": "<idea-plugin>alpha</idea-plugin>"}),
        "zeta/lib/resources_en.jar": create_jar("resources_en.jar", {"messages/Bundle.properties": ""}),
        "zeta/lib/gson-2.8.0.jar": create_jar("gson-2.8.0.jar", {"com/google/gson/Gson.class": ""}),
        "zeta/lib/zeta.jar": create_jar("zeta.jar", {"META-INF/plugin.xml": "<idea-plugin>zeta</idea-plugin>"}),
    }
    args_file = get_path("args.txt")
    with open(args_file, "w") as f:
      # Passed in reverse order to check that the output does not depend on it.
      for path, file in reversed(list(plugin_jars.items())):
        f.write("--plugin_jar\n%s=%s\n" % (path, file))

    out = get_path("plugin-classpath.txt")
    plugin_classpath.main([
        "--out", out,
        "--product_jar", product_jar,
        "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
        "@" + args_file,
    ])

    version, product_descriptor, plugins = plugin_classpath.read_plugin_classpath(read_file(out))
    self.assertEqual(3, version)
    self.assertEqual(b"<idea-plugin>product</idea-plugin>", product_descriptor)
    self.assertEqual([
        ("alpha", b"<idea-plugin>alpha</idea-plugin>", ["lib/core.jar", "lib/alpha.jar"]),
        ("zeta", b"<idea-plugin>zeta</idea-plugin>", ["lib/zeta.jar", "lib/gson-2.8.0.jar", "lib/resources_en.jar"]),
    ], plugins)

  def test_plugin_without_descriptor(self):
    product_jar = create_jar("product.jar", {"META-INF/AndroidStudioPlugin.xml": "<idea-plugin/>"})
    jar = create_jar("lib.jar", {"a/A.class": ""})
    with self.assertRaisesRegex(ValueError, "None of the jars of plugin 'broken' has META-INF/plugin.xml"):
      plugin_classpath.main([
          "--out", get_path("out.txt"),
          "--product_jar", product_jar,
          "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
          "--plugin_jar", "broken/lib/lib.jar=" + jar,
      ])

  def test_missing_product_descriptor(self):
    product_jar = create_jar("empty.jar", {"a/A.class": ""})
    with self.assertRaises(SystemExit):
      plugin_classpath.main([
          "--out", get_path("out.txt"),
          "--product_jar", product_jar,
          "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
      ])

  def test_plugin_jar_must_be_in_lib(self):
    product_jar = create_jar("product.jar", {"META-INF/AndroidStudioPlugin.xml": "<idea-plugin/>"})
    jar = create_jar("module.jar", {"module.xml": "<idea-plugin/>"})
    with self.assertRaises(SystemExit):
      plugin_classpath.main([
          "--out", get_path("out.txt"),
          "--product_jar", product_jar,
          "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
          "--plugin_jar", "plugin/lib/modules/module.jar=" + jar,
      ])

  def test_sort_plugin_jars(self):
    # The examples from the documentation of putMoreLikelyPluginJarsFirst.
    self.assertEqual(
        [
            "kotlin-plugin.jar",
            "all-open.jar",
            "completion-ranking.jar",
            "junit-m5.jar",
            "gson-2.8.0.jar",
            "resources_en.jar",
        ],
        plugin_classpath.sort_plugin_jars("kotlin", [
            "resources_en.jar",
            "gson-2.8.0.jar",
            "junit-m5.jar",
            "completion-ranking.jar",
            "all-open.jar",
            "kotlin-plugin.jar",
        ]))
    self.assertEqual(
        ["android.jar", "android-base-common.jar"],
        plugin_classpath.sort_plugin_jars("android", ["android-base-common.jar", "android.jar"]))
    # Jars that the heuristic ranks the same are sorted by name.
    self.assertEqual(["a.jar", "b.jar"], plugin_classpath.sort_plugin_jars("plugin", ["b.jar", "a.jar"]))

  def test_java_modified_utf8(self):
    self.assertEqual(b"lib/a.jar", plugin_classpath.java_modified_utf8("lib/a.jar"))
    self.assertEqual(b"\xc0\x80", plugin_classpath.java_modified_utf8("\0"))
    self.assertEqual(b"\xc3\xa9", plugin_classpath.java_modified_utf8("\u00e9"))
    self.assertEqual(b"\xe2\x82\xac", plugin_classpath.java_modified_utf8("\u20ac"))
    # Characters outside the BMP are written as two surrogates.
    self.assertEqual(b"\xed\xa0\xbd\xed\xb8\x80", plugin_classpath.java_modified_utf8("\U0001f600"))

  def test_read_non_ascii_names(self):
    product_jar = create_jar("product.jar", {"META-INF/AndroidStudioPlugin.xml": "<idea-plugin/>"})
    jar = create_jar("plugin.jar", {"META-INF/plugin.xml": "<idea-plugin/>"})
    out = get_path("non_ascii.txt")
    plugin_classpath.main([
        "--out", out,
        "--product_jar", product_jar,
        "--product_descriptor", "META-INF/AndroidStudioPlugin.xml",
        "--plugin_jar", "caf\u00e9\U0001f600/lib/\u20ac.jar=" + jar,
    ])
    _, _, plugins = plugin_classpath.read_plugin_classpath(read_file(out))
    self.assertEqual([("caf\u00e9\U0001f600", b"<idea-plugin/>", ["lib/\u20ac.jar"])], plugins)

  def test_compare_with_platform(self):
    home = get_path("platform")
    write_jar(os.path.join(home, "lib", "resources.jar"), {
        "META-INF/AndroidStudioPlugin.xml": "<idea-plugin><name><![CDATA[<b>Studio</b>]]></name></idea-plugin>",
    })
    write_jar(os.path.join(home, "plugins", "alpha", "lib", "alpha.jar"), {
        "META-INF/plugin.xml": "<idea-plugin><id>alpha</id><description><![CDATA[<p>Alpha</p>]]></description></idea-plugin>",
    })
    write_jar(os.path.join(home, "plugins", "beta", "lib", "beta.jar"), {"META-INF/plugin.xml": "<idea-plugin><id>beta</id></idea-plugin>"})
    write_jar(os.path.join(home, "plugins", "beta", "lib", "x.jar"), {"x/X.class": ""})
    write_jar(os.path.join(home, "plugins", "beta", "lib", "y.jar"), {"y/Y.class": ""})
    index = os.path.join(home, "plugins", "plugin-classpath.txt")
    product_descriptor = b"<idea-plugin><name>&lt;b&gt;Studio&lt;/b&gt;</name></idea-plugin>"
    platform_plugins = [
        # IntelliJ rewrites the descriptors (here, CDATA as escaped text) and breaks ties between files differently.
        ("beta", b"<idea-plugin><id>beta</id></idea-plugin>", ["lib/beta.jar", "lib/y.jar", "lib/x.jar"]),
        ("alpha", b"<idea-plugin><id>alpha</id><description>&lt;p&gt;Alpha&lt;/p&gt;</description></idea-plugin>", ["lib/alpha.jar"]),
    ]

    write_index(index, 3, product_descriptor, platform_plugins)
    self.assertEqual([], plugin_classpath.compare_with_platform(home, "META-INF/AndroidStudioPlugin.xml"))

    write_index(index, 4, product_descriptor, platform_plugins)
    self.assertEqual(
        ["IntelliJ writes format version 4, but this tool writes version 3"],
        plugin_classpath.compare_with_platform(home, "META-INF/AndroidStudioPlugin.xml"))

    write_index(index, 3, b"<idea-plugin/>", [
        ("alpha", b"<idea-plugin><id>alpha</id></idea-plugin>", ["lib/alpha.jar"]),
        ("beta", b"<idea-plugin><id>beta</id></idea-plugin>", ["lib/beta.jar", "lib/x.jar"]),
        ("gamma", b"<idea-plugin><id>gamma</id></idea-plugin>", ["lib/gamma.jar"]),
    ])
    self.assertEqual([
        "The product descriptor differs",
        "Only IntelliJ's index has plugin gamma",
        "The descriptor of plugin alpha differs",
        "The files of plugin beta differ: IntelliJ's index has lib/beta.jar, lib/x.jar, this tool's has lib/beta.jar, lib/x.jar, lib/y.jar",
    ], plugin_classpath.compare_with_platform(home, "META-INF/AndroidStudioPlugin.xml"))


if __name__ == "__main__":
  unittest.main()
