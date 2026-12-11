import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("boundaries", Path(__file__).resolve().parents[1] / "check-module-boundaries.py")
boundaries = importlib.util.module_from_spec(spec)
spec.loader.exec_module(boundaries)


class ModuleBoundariesTest(unittest.TestCase):
    def test_core_cannot_import_runtime_plugins_features_or_tooling(self):
        for dependency in (":runtime:host", ":plugin:surface", ":feature:chat", ":tooling:contract", ":app"):
            self.assertTrue(boundaries.violations("core:data", f'implementation(project("{dependency}"))'))

    def test_outer_and_tooling_modules_respect_boundaries(self):
        for module in ("feature:chat", "runtime:host", "plugin:surface", "tooling:contract"):
            self.assertTrue(boundaries.violations(module, 'api(project(":app"))'))
        for dependency in (":feature:chat", ":runtime:host", ":plugin:surface", ":app"):
            self.assertTrue(boundaries.violations("tooling:contract", f'implementation(project("{dependency}"))'))

    def test_existing_direction_and_test_dependencies_are_allowed(self):
        self.assertEqual([], boundaries.violations("feature:chat", 'implementation(project(":core:data"))'))
        self.assertEqual([], boundaries.violations("tooling:contract", 'implementation(project(":core:protocol"))'))
        self.assertEqual([], boundaries.violations("core:data", 'testImplementation(project(":feature:chat"))'))

    def test_comments_are_ignored_and_multiline_calls_are_checked(self):
        self.assertEqual([], boundaries.violations("core:data", '// implementation(project(":app"))'))
        self.assertTrue(boundaries.violations("core:data", 'api(\n project(":app")\n)'))


if __name__ == "__main__":
    unittest.main()
