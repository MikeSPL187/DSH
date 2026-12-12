"""Check workflow launcher arguments without booting or downloading an AVD."""
import importlib.util
import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LAUNCHER = ROOT / '.github/scripts/run-device-qa.sh'
_SPEC = importlib.util.spec_from_file_location('android_device', ROOT / 'infra/qa/android-device.py')
ANDROID_DEVICE = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(ANDROID_DEVICE)


class DeviceProfileTest(unittest.TestCase):
    def launch(self, api, profile=None):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            capture = directory / 'arguments'
            python = directory / 'python3'
            python.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > "$QA_CAPTURE"\n')
            python.chmod(0o755)
            env = dict(os.environ, PATH=str(directory) + os.pathsep + os.environ['PATH'],
                       QA_CAPTURE=str(capture))
            env.pop('QA_PROFILE', None)
            if profile is not None:
                env['QA_PROFILE'] = profile
            result = subprocess.run(['bash', str(LAUNCHER), str(api)], cwd=ROOT, env=env,
                                    check=False, text=True, capture_output=True)
            return result, capture.read_text().splitlines() if capture.exists() else None

    def test_full_and_default_require_rootfs_on_all_three_apis(self):
        for api in (30, 33, 35):
            for profile in (None, 'full'):
                with self.subTest(api=api, profile=profile):
                    result, argv = self.launch(api, profile)
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual([
                        'infra/qa/android-device.py', '--api', str(api),
                        '--rootfs', 'qa-rootfs/rootfs-x86_64.bin',
                        '--output', f'device-evidence/api-{api}',
                    ], argv)

    def test_ui_only_omits_linux_without_changing_api_or_output(self):
        for api in (30, 33, 35):
            with self.subTest(api=api):
                result, argv = self.launch(api, 'ui-layout')
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual([
                    'infra/qa/android-device.py', '--api', str(api),
                    '--output', f'device-evidence/api-{api}', '--ui-only',
                ], argv)

    def test_focused_profiles_keep_host_integration_and_its_pinned_image(self):
        for profile in ('integration-only', 'host-probe'):
            result, argv = self.launch(30, profile)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn('--integration-only', argv)
            self.assertIn('--rootfs', argv)
            self.assertEqual(profile == 'host-probe', '--host-probe' in argv)
            self.assertNotIn('--ui-only', argv)

    def test_focused_profiles_cannot_silently_run_on_other_apis(self):
        for api in (33, 35):
            for profile in ('integration-only', 'host-probe'):
                result, argv = self.launch(api, profile)
                self.assertEqual(2, result.returncode)
                self.assertIsNone(argv)

    def test_unknown_api_or_profile_fails_before_launch(self):
        for api, profile in ((29, 'full'), (30, 'typo'), ('30;exit', 'full')):
            result, argv = self.launch(api, profile)
            self.assertEqual(2, result.returncode)
            self.assertIsNone(argv)

    def test_click_scroll_nudges_edge_to_edge_bottom_item_into_viewport(self):
        class FakeDevice(ANDROID_DEVICE.Device):
            def __init__(self, dumps):
                self._dumps = iter(dumps)
                self.actions = []

            def dump(self):
                return list(ET.fromstring(next(self._dumps)).iter('node'))

            def adb(self, *args, **kwargs):
                self.actions.append(args)
                return b''

        dev = FakeDevice([
            '<hierarchy><node bounds="[0,0][720,1440]">'
            '<node text="Plugins" clickable="true" bounds="[34,1385][686,1440]" />'
            '</node></hierarchy>',
            '<hierarchy><node bounds="[0,0][720,1440]">'
            '<node text="Plugins" clickable="true" bounds="[34,853][686,957]" />'
            '</node></hierarchy>',
        ])
        dev.click('Plugins', scroll=True)
        self.assertEqual(2, len(dev.actions))
        self.assertEqual('swipe', dev.actions[0][2])
        self.assertEqual(('shell', 'input', 'tap', '360', '905'), dev.actions[1])

    def test_click_scroll_taps_if_bottom_item_does_not_move_after_nudge(self):
        class FakeDevice(ANDROID_DEVICE.Device):
            def __init__(self, dumps):
                self._dumps = iter(dumps)
                self.actions = []

            def dump(self):
                return list(ET.fromstring(next(self._dumps)).iter('node'))

            def adb(self, *args, **kwargs):
                self.actions.append(args)
                return b''

        same_xml = (
            '<hierarchy><node bounds="[0,0][720,1440]">'
            '<node text="Add" clickable="true" bounds="[34,1340][686,1420]" />'
            '</node></hierarchy>'
        )
        dev = FakeDevice([same_xml, same_xml])
        dev.click('Add', scroll=True)
        self.assertEqual(2, len(dev.actions))
        self.assertEqual('swipe', dev.actions[0][2])
        self.assertEqual(('shell', 'input', 'tap', '360', '1380'), dev.actions[1])

    def test_wait_detects_system_anr_before_predicate_and_ignores_app_text(self):
        class FakeDevice(ANDROID_DEVICE.Device):
            def __init__(self, dumps):
                self._dumps = iter(dumps)

            def dump(self):
                return list(ET.fromstring(next(self._dumps)).iter('node'))

        # DSH-215: system ANR dialog fails wait even if predicate would match background app node.
        anr_xml = (
            '<hierarchy>'
            '<node package="app.dsh.mobile.debug" text="Ready" />'
            '<node package="android" text="DSH isn\'t responding" />'
            '</hierarchy>'
        )
        dev_anr = FakeDevice([anr_xml])
        with self.assertRaisesRegex(AssertionError, 'ANR during native QA'):
            dev_anr.wait(lambda nodes: any(n.get('text') == 'Ready' for n in nodes), seconds=5)

        # DSH-215: normal app text containing "responding" does not trigger false ANR.
        app_text_xml = (
            '<hierarchy>'
            '<node package="app.dsh.mobile.debug" text="Server is not responding yet" />'
            '</hierarchy>'
        )
        done_xml = (
            '<hierarchy>'
            '<node package="app.dsh.mobile.debug" text="Done" />'
            '</hierarchy>'
        )
        dev_ok = FakeDevice([app_text_xml, done_xml])
        nodes = dev_ok.wait(lambda ns: any(n.get('text') == 'Done' for n in ns), seconds=5)
        self.assertTrue(any(n.get('text') == 'Done' for n in nodes))


if __name__ == '__main__':
    unittest.main()
