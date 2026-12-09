"""Run every offline first-party Python check used by CI.

``tools/tests`` discovers standalone tooling and release guards. The synthetic
QA suites live beside their helper modules in ``tools/qa`` and import those
helpers through the ``tools.qa`` package, so load them by module name instead of
adding package markers solely to make directory discovery work. Neither group
needs a device, model, network, or Android SDK.
"""
from __future__ import annotations

from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parent.parent
QA_TEST_MODULES = (
    "tools.qa.test_diarization_regression",
    "tools.qa.test_native_stream_options",
    "tools.qa.test_speaker_frames",
)


def build_suite() -> unittest.TestSuite:
    # Running this file puts ``tools`` on sys.path; add the repository root so
    # the QA modules can resolve their ``tools.*`` helper imports.
    sys.path.insert(0, str(ROOT))
    loader = unittest.TestLoader()
    return unittest.TestSuite((
        loader.discover(str(ROOT / "tools" / "tests")),
        loader.loadTestsFromNames(QA_TEST_MODULES),
    ))


def main() -> int:
    result = unittest.TextTestRunner().run(build_suite())
    return 0 if result.wasSuccessful() else 1


if __name__ == "__main__":
    raise SystemExit(main())
