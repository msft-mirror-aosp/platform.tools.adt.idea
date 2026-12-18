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
"""Writes plugins/plugin-classpath.txt, the index that IntelliJ reads to load the bundled plugins.

Without this file, IntelliJ falls back to a deprecated loader that scans the plugins directory and
uses the plugins in the order the file system lists them. That order differs between machines, and
it leaks into the IDE: for example, it decides which plugin the searchable options builder
attributes some options to (b/595450231). The index lists the plugins sorted by directory name, so
the plugins load in the same order everywhere.

The format is defined by IntelliJ's reader (loadPluginDescriptorsForPathBasedLoader in
PluginDescriptorLoader.kt). This tool mirrors the writer in IntelliJ's build scripts
(generatePluginClassPathFromPrebuiltPluginFiles in classPath/classpath.kt):

  byte   format version (3)
  int    size of the product descriptor, followed by its content
  short  number of plugins, followed by one record per plugin:
    short  number of files
    UTF    name of the plugin directory
    int    size of the plugin descriptor (META-INF/plugin.xml), followed by its content
    UTF    each jar in the plugin's lib directory, relative to the plugin directory, starting
           with the jar that has the plugin descriptor

Numbers are big-endian, and strings use the encoding of java.io.DataOutputStream.writeUTF.
"""

import argparse
import io
import os
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile

FORMAT_VERSION = 3
PLUGIN_XML = "META-INF/plugin.xml"


def java_modified_utf8(value):
  """Encodes a string like java.io.DataOutputStream.writeUTF, without the length prefix."""
  out = bytearray()
  units = value.encode("utf-16-be")
  for i in range(0, len(units), 2):
    c = (units[i] << 8) | units[i + 1]
    if 0x0001 <= c <= 0x007F:
      out.append(c)
    elif c <= 0x07FF:
      out += bytes([0xC0 | (c >> 6), 0x80 | (c & 0x3F)])
    else:
      out += bytes([0xE0 | (c >> 12), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F)])
  return bytes(out)


def _decode_java_modified_utf8(data):
  # Modified UTF-8 differs from UTF-8 in how it encodes NUL (0xC0 0x80, which is not valid UTF-8
  # otherwise) and characters outside the BMP (as two encoded surrogates).
  text = data.replace(b"\xc0\x80", b"\x00").decode("utf-8", "surrogatepass")
  return text.encode("utf-16-be", "surrogatepass").decode("utf-16-be")


class _DataWriter:
  """Writes values like java.io.DataOutputStream."""

  def __init__(self, out):
    self.out = out

  def write_byte(self, value):
    self.out.write(struct.pack(">B", value))

  def write_short(self, value):
    if not 0 <= value <= 0xFFFF:
      raise ValueError("Value does not fit in a short: %d" % value)
    self.out.write(struct.pack(">H", value))

  def write_int(self, value):
    self.out.write(struct.pack(">i", value))

  def write_utf(self, value):
    data = java_modified_utf8(value)
    self.write_short(len(data))
    self.out.write(data)

  def write_sized(self, data):
    self.write_int(len(data))
    self.out.write(data)


def _is_versioned_library_name(name):
  i = name.rfind("-")
  if i == -1 or i + 1 >= len(name):
    return False
  c = name[i + 1]
  return c.isdecimal() or (c in "mM" and i + 2 < len(name) and name[i + 2].isdecimal())


def sort_plugin_jars(plugin_dir, names):
  """Orders the jars of a plugin like IntelliJ's putMoreLikelyPluginJarsFirst.

  See platform/util/src/com/intellij/platform/util/plugin.kt in IntelliJ. The jars are sorted by
  name first, so that jars that the heuristic ranks the same keep a fixed order.
  """
  lower_plugin_dir = plugin_dir.lower()
  return sorted(sorted(names), key=lambda name: (
      name.startswith("resources"),
      _is_versioned_library_name(name),
      not name.lower().startswith(lower_plugin_dir),
      not name.endswith("-idea.jar"),
      name != "database-plugin.jar",
      len(name),
  ))


def _read_entry(jar, entry):
  with zipfile.ZipFile(jar) as zip_file:
    try:
      return zip_file.read(entry)
    except KeyError:
      return None


def _plugin_record(plugin_dir, jars):
  """Returns the plugin descriptor and the ordered files of a plugin."""
  names = sort_plugin_jars(plugin_dir, jars.keys())
  for i, name in enumerate(names):
    descriptor = _read_entry(jars[name], PLUGIN_XML)
    if descriptor is not None:
      names.insert(0, names.pop(i))
      return descriptor, ["lib/" + name for name in names]
  raise ValueError("None of the jars of plugin '%s' has %s: %s" % (plugin_dir, PLUGIN_XML, ", ".join(names)))


def write_plugin_classpath(out, product_descriptor, plugins):
  """Writes the index.

  Args:
    out: A binary file to write to.
    product_descriptor: The content of the product descriptor, META-INF/<prefix>Plugin.xml.
    plugins: A map from the name of each plugin directory to a map from the names of the jars in
      its lib directory to the files to read them from.
  """
  writer = _DataWriter(out)
  writer.write_byte(FORMAT_VERSION)
  writer.write_sized(product_descriptor)
  writer.write_short(len(plugins))
  for plugin_dir in sorted(plugins):
    descriptor, files = _plugin_record(plugin_dir, plugins[plugin_dir])
    writer.write_short(len(files))
    writer.write_utf(plugin_dir)
    writer.write_sized(descriptor)
    for file in files:
      writer.write_utf(file)


def read_plugin_classpath(data):
  """Reads an index, like IntelliJ does.

  Args:
    data: The content of the index.

  Returns:
    A tuple of the format version, the product descriptor, and a list of tuples of the name of
    each plugin directory, its plugin descriptor, and its files.
  """
  stream = io.BytesIO(data)

  def read(size):
    value = stream.read(size)
    if len(value) != size:
      raise ValueError("Unexpected end of the index")
    return value

  def read_short():
    return struct.unpack(">H", read(2))[0]

  def read_sized():
    return read(struct.unpack(">i", read(4))[0])

  def read_utf():
    return _decode_java_modified_utf8(read(read_short()))

  version = read(1)[0]
  product_descriptor = read_sized()
  plugins = []
  for _ in range(read_short()):
    file_count = read_short()
    plugin_dir = read_utf()
    descriptor = read_sized()
    files = [read_utf() for _ in range(file_count)]
    plugins.append((plugin_dir, descriptor, files))
  if stream.read(1):
    raise ValueError("Unexpected data after the last plugin of the index")
  return version, product_descriptor, plugins


def _same_xml(a, b):
  """Whether two descriptors have the same XML content, however it is written (for example, CDATA)."""
  try:
    return ET.canonicalize(a.decode("utf-8"), strip_text=True) == ET.canonicalize(b.decode("utf-8"), strip_text=True)
  except (ET.ParseError, UnicodeDecodeError):
    return a == b


def compare_with_platform(home, product_descriptor):
  """Compares this tool with the plugins/plugin-classpath.txt in an IntelliJ platform distribution.

  IntelliJ's build writes plugins/plugin-classpath.txt for the platform's own plugins. This runs this
  tool on the same plugins and checks that it writes the same index, so that a change in IntelliJ's
  format does not go unnoticed. The descriptors are compared by their XML content, because IntelliJ
  rewrites them (for example, CDATA sections as escaped text), and the files of each plugin are
  compared regardless of order, because IntelliJ breaks ties between them differently.

  Args:
    home: The home directory of the distribution.
    product_descriptor: The path of the product descriptor in lib/resources.jar.

  Returns:
    A list of the differences, which is empty if there are none.
  """
  with open(os.path.join(home, "plugins", "plugin-classpath.txt"), "rb") as f:
    data = f.read()
  if not data or data[0] != FORMAT_VERSION:
    return ["IntelliJ writes format version %s, but this tool writes version %d" % (data[0] if data else "(none)", FORMAT_VERSION)]
  try:
    _, platform_product_descriptor, platform_plugins = read_plugin_classpath(data)
  except ValueError as e:
    return ["Cannot read IntelliJ's index: %s" % e]

  differences = []
  product_jar = os.path.join(home, "lib", "resources.jar")
  product = _read_entry(product_jar, product_descriptor)
  if product is None:
    differences.append("%s does not have %s" % (product_jar, product_descriptor))
  elif not _same_xml(product, platform_product_descriptor):
    differences.append("The product descriptor differs")

  plugins = {}
  plugins_dir = os.path.join(home, "plugins")
  for plugin_dir in os.listdir(plugins_dir):
    lib = os.path.join(plugins_dir, plugin_dir, "lib")
    if os.path.isdir(lib):
      jars = {name: os.path.join(lib, name) for name in os.listdir(lib)
              if name.lower().endswith((".jar", ".zip")) and os.path.isfile(os.path.join(lib, name))}
      if jars:
        plugins[plugin_dir] = jars

  platform = {plugin_dir: (descriptor, files) for plugin_dir, descriptor, files in platform_plugins}
  for plugin_dir in sorted(platform.keys() - plugins.keys()):
    differences.append("Only IntelliJ's index has plugin %s" % plugin_dir)
  for plugin_dir in sorted(plugins.keys() - platform.keys()):
    differences.append("Only this tool's index has plugin %s" % plugin_dir)
  for plugin_dir in sorted(platform.keys() & plugins.keys()):
    try:
      descriptor, files = _plugin_record(plugin_dir, plugins[plugin_dir])
    except ValueError as e:
      differences.append(str(e))
      continue
    platform_descriptor, platform_files = platform[plugin_dir]
    if not _same_xml(descriptor, platform_descriptor):
      differences.append("The descriptor of plugin %s differs" % plugin_dir)
    if sorted(files) != sorted(platform_files):
      differences.append("The files of plugin %s differ: IntelliJ's index has %s, this tool's has %s" % (
          plugin_dir, ", ".join(sorted(platform_files)), ", ".join(sorted(files))))
  return differences


def main(argv):
  parser = argparse.ArgumentParser(
      description=__doc__,
      formatter_class=argparse.RawDescriptionHelpFormatter,
      fromfile_prefix_chars="@")
  parser.add_argument("--out", required=True, help="The file to write.")
  parser.add_argument(
      "--product_jar",
      required=True,
      help="The jar that has the product descriptor, for example lib/resources.jar.")
  parser.add_argument(
      "--product_descriptor",
      required=True,
      help="The path of the product descriptor in the jar, for example META-INF/AndroidStudioPlugin.xml.")
  parser.add_argument(
      "--plugin_jar",
      action="append",
      default=[],
      metavar="DIR/lib/NAME=FILE",
      help="A jar of a bundled plugin: its path in the plugins directory, and the file to read it from.")
  args = parser.parse_args(argv)

  plugins = {}
  for spec in args.plugin_jar:
    path, sep, file = spec.partition("=")
    parts = path.split("/")
    if not sep or not file or len(parts) != 3 or not parts[0] or parts[1] != "lib" or not parts[2]:
      parser.error("Expected --plugin_jar <plugin dir>/lib/<jar>=<file>, got " + spec)
    jars = plugins.setdefault(parts[0], {})
    if parts[2] in jars:
      parser.error("Duplicate plugin jar " + path)
    jars[parts[2]] = file

  product_descriptor = _read_entry(args.product_jar, args.product_descriptor)
  if product_descriptor is None:
    parser.error("%s does not have %s" % (args.product_jar, args.product_descriptor))

  with open(args.out, "wb") as out:
    write_plugin_classpath(out, product_descriptor, plugins)


if __name__ == "__main__":
  main(sys.argv[1:])
