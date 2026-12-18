import io
import os
import shutil
import unittest
import subprocess
import tempfile
from tools.adt.idea.studio import plugin_classpath
from tools.adt.idea.studio.tests import test_utils

PRODUCT_DESCRIPTOR = "<idea-plugin><id>com.intellij</id></idea-plugin>"


def with_plugin_classpath(files, home):
  """Adds the plugins/plugin-classpath.txt that IntelliJ's build writes for the plugins in files."""
  jar_dir = tempfile.mkdtemp()
  plugins = {}
  plugins_dir = home + "plugins/"
  for i, (path, entries) in enumerate(files.items()):
    parts = path[len(plugins_dir):].split("/")
    if path.startswith(plugins_dir) and len(parts) == 3 and parts[1] == "lib":
      jar = os.path.join(jar_dir, "%d.jar" % i)
      test_utils.create(jar, entries)
      plugins.setdefault(parts[0], {})[parts[2]] = jar
  out = io.BytesIO()
  plugin_classpath.write_plugin_classpath(out, PRODUCT_DESCRIPTOR.encode("utf-8"), plugins)
  return {**files, plugins_dir + "plugin-classpath.txt": out.getvalue()}


class UpdateSdkTest(unittest.TestCase):

  def test_update_sdk(self):
    deploy_files = os.environ['update_sdk_files'].split(" ")
    deploy_dir = test_utils.deploy_py("update_sdk_files")

    product_info = {
        "launch": [{
            "bootClassPathJarNames": [],
            "additionalJvmArguments": ["-Didea.platform.prefix=AndroidStudio"],
        }],
        "layout": [
          {
            "name": "com.sample.only_linux",
            "kind": "plugin",
            "classPath": ["plugins/only_linux/lib/foo.jar"]
          }, {
            "name": "com.sample.linux_windows",
            "kind": "plugin",
            "classPath": ["plugins/linux_windows/lib/foo.jar"]
          }, {
            "name": "com.sample.common",
            "kind": "plugin",
            "classPath": ["plugins/common/lib/common.jar"]
          }, {
            "name": "com.sample.common.submodule",
            "kind": "moduleV2",
            "classPath": ["plugins/common/lib/modules/com.sample.common.submodule.jar"]
          },
        ]
    }

    download = tempfile.mkdtemp()
    linux = with_plugin_classpath({
        "android-studio/lib/app.jar": {
            "__index__": "data",
        },
        "android-studio/lib/resources.jar": {
            "idea/AndroidStudioApplicationInfo.xml": "<version major=\"2024\" minor=\"1\">",
            "META-INF/AndroidStudioPlugin.xml": PRODUCT_DESCRIPTOR,
        },
        "android-studio/plugins/only_linux/lib/foo.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.only_linux</id></xml>"},
        "android-studio/plugins/linux_windows/lib/foo.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.linux_windows</id></xml>"},
        "android-studio/plugins/common/lib/common.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.common</id></xml>"},
        "android-studio/plugins/common/lib/modules/com.sample.common.submodule.jar": {"META-INF/plugin.xml": "<idea-plugin></idea-plugin>"},
        "android-studio/product-info.json": product_info,
    }, "android-studio/")
    test_utils.create(download + "/android-studio-1.2.3-no-jbr.tar.gz", linux)
    test_utils.create(download + "/android-studio-1.2.3-no-jbr.win.zip", with_plugin_classpath({
        "android-studio/lib/app.jar": {
            "__index__": "data",
        },
        "android-studio/lib/resources.jar": {
            "idea/AndroidStudioApplicationInfo.xml": "<version major=\"2024\" minor=\"1\">",
            "META-INF/AndroidStudioPlugin.xml": PRODUCT_DESCRIPTOR,
        },
        "android-studio/product-info.json": product_info,
        "android-studio/plugins/linux_windows/lib/foo.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.linux_windows</id></xml>"},
        "android-studio/plugins/common/lib/common.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.common</id></xml>"},
        "android-studio/plugins/common/lib/modules/com.sample.common.submodule.jar": {"META-INF/plugin.xml": "<idea-plugin></idea-plugin>"},
    }, "android-studio/"))
    test_utils.create(download + "/android-studio-1.2.3.mac.aarch64-no-jdk.zip", with_plugin_classpath({
        "android-studio/Contents/lib/app.jar": {
            "__index__": "data",
        },
        "android-studio/Contents/lib/resources.jar": {
            "idea/AndroidStudioApplicationInfo.xml": "<version major=\"2024\" minor=\"1\">",
            "META-INF/AndroidStudioPlugin.xml": PRODUCT_DESCRIPTOR,
        },
        "android-studio/Contents/Resources/product-info.json": product_info,
        "android-studio/Contents/plugins/common/lib/common.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.common</id></xml>"},
        "android-studio/Contents/plugins/common/lib/modules/com.sample.common.submodule.jar": {"META-INF/plugin.xml": "<idea-plugin></idea-plugin>"},
    }, "android-studio/Contents/"))
    test_utils.create(download + "/android-studio-1.2.3.mac.x64-no-jdk.zip", with_plugin_classpath({
        "android-studio/Contents/lib/app.jar": {
            "__index__": "data",
        },
        "android-studio/Contents/lib/resources.jar": {
            "idea/AndroidStudioApplicationInfo.xml": "<version major=\"2024\" minor=\"1\">",
            "META-INF/AndroidStudioPlugin.xml": PRODUCT_DESCRIPTOR,
        },
        "android-studio/Contents/Resources/product-info.json": product_info,
        "android-studio/Contents/plugins/common/lib/common.jar": {"META-INF/plugin.xml": "<xml><id>com.sample.common</id></xml>"},
        "android-studio/Contents/plugins/common/lib/modules/com.sample.common.submodule.jar": {"META-INF/plugin.xml": "<idea-plugin></idea-plugin>"},
    }, "android-studio/Contents/"))

    test_utils.create(download + "/android-studio-1.2.3-sources.zip", {})
    test_utils.create(download + "/updater-full.jar", {})

    workspace = tempfile.mkdtemp()
    os.makedirs(workspace + "/prebuilts/studio/intellij-sdk/AI")
    os.makedirs(workspace + "/tools/adt/idea/.idea/libraries")
    os.makedirs(workspace + "/tools/adt/idea/studio")

    ret = subprocess.run(deploy_dir + "/tools/adt/idea/studio/update_sdk.py --path " + download + " --workspace " + workspace, shell=True, env = {})
    ret.check_returncode()

    # Assert things are created the expected way

    expected = {
      "prebuilts/studio/intellij-sdk/AI/spec.bzl" : """# Auto-generated file, do not edit manually.
SPEC = struct(
    major_version = "2024",
    minor_version = "1",
    jars = [
    ],
    jars_darwin = [
    ],
    jars_darwin_aarch64 = [
    ],
    jars_linux = [
    ],
    jars_windows = [
    ],
    plugin_jars = {
        "com.sample.common": [
            "plugins/common/lib/common.jar",
        ],
        "com.sample.common.submodule": [
            "plugins/common/lib/modules/com.sample.common.submodule.jar",
        ],
    },
    plugin_jars_darwin = {
    },
    plugin_jars_darwin_aarch64 = {
    },
    plugin_jars_linux = {
        "com.sample.linux_windows": [
            "plugins/linux_windows/lib/foo.jar",
        ],
        "com.sample.only_linux": [
            "plugins/only_linux/lib/foo.jar",
        ],
    },
    plugin_jars_windows = {
        "com.sample.linux_windows": [
            "plugins/linux_windows/lib/foo.jar",
        ],
    },
    add_exports = [
    ],
    add_opens = [
    ],
)
""",
      "tools/adt/idea/.idea/libraries/studio_sdk.xml" : """<component name="libraryTable">
  <library name="studio-sdk">
    <CLASSES>
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
      "tools/adt/idea/.idea/libraries/intellij_updater.xml" : """<component name="libraryTable">
  <library name="intellij-updater">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/updater-full.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",

      "tools/adt/idea/.idea/libraries/intellij_test_framework.xml" : """<component name="libraryTable">
  <library name="intellij-test-framework">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/$SDK_PLATFORM$/lib/testFramework.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
      "tools/adt/idea/studio/studio-sdk-all-modules.iml" : """<?xml version="1.0" encoding="UTF-8"?>
<module type="JAVA_MODULE" version="4">
  <component name="NewModuleRootManager" inherit-compiler-output="true">
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
    <orderEntry type="library" scope="RUNTIME" name="studio-plugin-com.sample.common.submodule" level="project" />
  </component>
</module>""",
      "tools/adt/idea/studio/studio-sdk-all-plugins.iml" : """<?xml version="1.0" encoding="UTF-8"?>
<module type="JAVA_MODULE" version="4">
  <component name="NewModuleRootManager" inherit-compiler-output="true">
    <orderEntry type="inheritedJdk" />
    <orderEntry type="sourceFolder" forTests="false" />
    <orderEntry type="library" scope="RUNTIME" name="studio-sdk" level="project" />
    <orderEntry type="library" scope="RUNTIME" name="studio-plugin-com.sample.common" level="project" />
    <orderEntry type="library" scope="RUNTIME" name="studio-plugin-com.sample.common.submodule" level="project" />
  </component>
</module>""",
      "tools/adt/idea/.idea/libraries/studio_plugin_com.sample.common.xml" : """<component name="libraryTable">
  <library name="studio-plugin-com.sample.common">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/$SDK_PLATFORM$/plugins/common/lib/common.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
      "tools/adt/idea/.idea/libraries/studio_plugin_com.sample.common.submodule.xml" : """<component name="libraryTable">
  <library name="studio-plugin-com.sample.common.submodule">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/$SDK_PLATFORM$/plugins/common/lib/modules/com.sample.common.submodule.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
      "tools/adt/idea/.idea/libraries/studio_plugin_com.sample.only_linux.xml" : """<component name="libraryTable">
  <library name="studio-plugin-com.sample.only_linux">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/$SDK_PLATFORM$/plugins/only_linux/lib/foo.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
      "tools/adt/idea/.idea/libraries/studio_plugin_com.sample.linux_windows.xml" : """<component name="libraryTable">
  <library name="studio-plugin-com.sample.linux_windows">
    <CLASSES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/$SDK_PLATFORM$/plugins/linux_windows/lib/foo.jar!/" />
    </CLASSES>
    <JAVADOC />
    <SOURCES>
      <root url="jar://$PROJECT_DIR$/../../../prebuilts/studio/intellij-sdk/AI/android-studio-sources.zip!/" />
    </SOURCES>
  </library>
</component>""",
    }

    generated = []
    for root, directories, filenames in os.walk(workspace):
        for filename in filenames:
            for ext in ["xml", "bzl", "iml"]:
                if filename.endswith(ext):
                    generated.append(os.path.relpath(os.path.join(root, filename), workspace))

    self.assertEqual(sorted(expected.keys()), sorted(generated))

    for file, content in expected.items():
        self.assertEqual(content, test_utils.readstr(workspace + "/" + file))

    # update_sdk.py stops if plugin_classpath.py does not write the same index as IntelliJ's build.
    mismatch = tempfile.mkdtemp()
    shutil.copytree(download, mismatch, dirs_exist_ok=True)
    without_only_linux = {path: content for path, content in linux.items() if "/only_linux/" not in path}
    test_utils.create(mismatch + "/android-studio-1.2.3-no-jbr.tar.gz", {
        **linux,
        "android-studio/plugins/plugin-classpath.txt": with_plugin_classpath(without_only_linux, "android-studio/")["android-studio/plugins/plugin-classpath.txt"],
    })
    workspace = tempfile.mkdtemp()
    os.makedirs(workspace + "/prebuilts/studio/intellij-sdk/AI")
    os.makedirs(workspace + "/tools/adt/idea/.idea/libraries")
    os.makedirs(workspace + "/tools/adt/idea/studio")
    ret = subprocess.run(deploy_dir + "/tools/adt/idea/studio/update_sdk.py --path " + mismatch + " --workspace " + workspace, shell=True, env = {}, capture_output=True, text=True)
    self.assertNotEqual(0, ret.returncode)
    self.assertIn("The plugins/plugin-classpath.txt of the linux platform does not match", ret.stderr)
    self.assertIn("Only this tool's index has plugin only_linux", ret.stderr)

if __name__ == "__main__":
  unittest.main()