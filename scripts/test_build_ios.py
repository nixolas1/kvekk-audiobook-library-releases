#!/usr/bin/env python3
"""Mocked CLI checks: never invoke Xcode, native dependency builds or devices."""
import contextlib
import importlib.util
import io
import pathlib
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("build_ios_cli", pathlib.Path(__file__).with_name("build_ios.py"))
BUILD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BUILD)
SIMULATOR = "platform=iOS Simulator,id=dedicated-fixture"


class BuildIOSCLITests(unittest.TestCase):
    def command(self, *args):
        with patch("sys.argv", ["build_ios.py", *args]), patch.object(BUILD.subprocess, "run") as run, contextlib.redirect_stdout(io.StringIO()):
            BUILD.main()
        self.assertEqual(run.call_count, 4)
        commands = [call.args[0] for call in run.call_args_list]
        self.assertEqual(commands[2][0], "xcodegen")
        self.assertEqual(commands[3][0], "xcodebuild")
        return commands[3]

    def configuration(self, command):
        return command[command.index("-configuration") + 1]

    def test_device_defaults_to_release_unsigned_generic_build_without_install(self):
        command = self.command("device-build")
        self.assertEqual(self.configuration(command), "Release")
        self.assertEqual(command[command.index("-destination") + 1], "generic/platform=iOS")
        self.assertIn("CODE_SIGNING_ALLOWED=NO", command)
        self.assertEqual(command[-1], "build")
        self.assertNotIn("install", command)

    def test_simulator_build_and_test_default_debug_and_named_destination(self):
        for action in ("build", "test"):
            with self.subTest(action=action):
                command = self.command(action, "--destination", SIMULATOR)
                self.assertEqual(self.configuration(command), "Debug")
                self.assertEqual(command[command.index("-destination") + 1], SIMULATOR)
                self.assertIn("CODE_SIGN_IDENTITY=-", command)
                self.assertEqual(command[-1], action)
                if action == "test":
                    self.assertEqual(command[command.index("-parallel-testing-enabled") + 1], "NO")

    def test_explicit_configurations_override_defaults(self):
        command = self.command("build", "--destination", SIMULATOR, "--configuration", "Release")
        self.assertEqual(self.configuration(command), "Release")
        command = self.command("device-build", "--configuration", "Debug")
        self.assertEqual(self.configuration(command), "Debug")
        command = self.command("test", "--destination", SIMULATOR, "--configuration", "Release", "--only-testing", "MyAudiobooksTests/SourceRuntimeTests")
        self.assertEqual(self.configuration(command), "Release")
        self.assertIn("-only-testing:MyAudiobooksTests/SourceRuntimeTests", command)

    def test_invalid_destinations_and_options_fail_before_any_build_command(self):
        invalid = [("build",), ("test",), ("device-build", "--destination", SIMULATOR),
                   ("build", "--destination", "platform=iOS,id=phone"),
                   ("device-build", "--only-testing", "Tests"),
                   ("build", "--destination", SIMULATOR, "--only-testing", "Tests"),
                   ("device-build", "--configuration", "Unknown")]
        for args in invalid:
            with self.subTest(args=args), patch("sys.argv", ["build_ios.py", *args]), patch.object(BUILD.subprocess, "run") as run, contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    BUILD.main()
                self.assertEqual(error.exception.code, 2)
                run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
