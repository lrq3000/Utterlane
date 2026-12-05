"""Fetch exact source revisions needed by the Android Parakeet JNI runtime.

Run before Gradle builds. No binary downloads. Apply the minimal source-pinned
CMake embedding adaptation; any other dirty checkout is never overwritten.
"""
import argparse
import pathlib
import subprocess
from native_stream_options import adapt_header, adapt_source

# PR 624's standard Q2_0 conversion and pinned Redux default, followed by its ggml and c2pa-audio gitlinks.
CRISP_PINS = pathlib.Path(__file__).with_name("crispasr-revisions.txt")
CRISP_REVISION, GGML_REVISION, C2PA_AUDIO_REVISION = CRISP_PINS.read_text(encoding="ascii").splitlines()
TRANSCRIBE_REVISION = "ba949120d60f29daaaa13eec65b9c28c2c2112a6"


class NativeSources:
    def __init__(self, root):
        self.source = root / ".native-cache" / "crispasr"

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.source), *args], text=True).strip()

    def adaptations(self, failure_state=True):
        cmake = self.git("show", "HEAD:src/CMakeLists.txt")
        cache = self.git("show", "HEAD:src/crispasr_cache.cpp")
        entry = "static bool fetch_download(const std::string& url, const std::string& dest, bool quiet) {"
        if cache.count(entry) != 1:
            raise RuntimeError("Pinned native download entry point changed; review the Android offline adaptation")
        return {
            "src/nemotron3_diar.h": adapt_header(self.git("show", "HEAD:src/nemotron3_diar.h") + "\n", failure_state).strip(),
            "src/nemotron3_diar.cpp": adapt_source(self.git("show", "HEAD:src/nemotron3_diar.cpp") + "\n", failure_state).strip(),
            "src/CMakeLists.txt": cmake.replace("${CMAKE_SOURCE_DIR}", "${PROJECT_SOURCE_DIR}"),
            # Missing companion weights must be imported by the user, not fetched
            # by a hidden native curl/wget subprocess on rooted Android devices.
            "src/crispasr_cache.cpp": cache.replace(entry, entry + "\n#ifdef __ANDROID__\n"
                '    fprintf(stderr, "Utterlane: import the missing companion model; native downloads are disabled.\\n");\n'
                "    return false;\n#endif"),
        }

    def prepare(self):
        self.source.parent.mkdir(parents=True, exist_ok=True)
        if not self.source.exists():
            subprocess.run(["git", "clone", "--quiet", "--depth", "1", "https://github.com/CrispStrobe/CrispASR.git", str(self.source)], check=True)
        # Inspect the parent and ggml separately. A clean checkout at the old ggml pin is not a local edit.
        if self.git("diff", "--cached", "--name-only", "--ignore-submodules=none"):
            raise RuntimeError("Native source checkout has staged changes; refusing to overwrite it")
        dirty = self.git("status", "--porcelain", "--untracked-files=no", "--ignore-submodules=all")
        changing_pin = self.git("rev-parse", "HEAD") != CRISP_REVISION
        if dirty:
            known = self.adaptations()
            previous = self.adaptations(failure_state=False)
            changed = self.git("diff", "--name-only", "--ignore-submodules=all", "HEAD").splitlines()
            # Permit only the exact earlier application-generated adaptation to
            # upgrade. Unrelated local native edits are still never overwritten.
            if not changed or any(name not in known or not (self.source / name).is_file()
                    or (self.source / name).read_text(encoding="utf-8").strip() not in (known[name], previous[name]) for name in changed):
                raise RuntimeError("Native source checkout has changes; refusing to overwrite it")
            if changing_pin:
                # The new upstream versions may touch the same generated lines.
                self.git("restore", "--", *changed)
        if changing_pin:
            if subprocess.run(["git", "-C", str(self.source), "cat-file", "-e", f"{CRISP_REVISION}^{{commit}}"]).returncode:
                self.git("fetch", "--quiet", "--depth", "1", "origin", CRISP_REVISION)
            self.git("checkout", "--quiet", "--detach", CRISP_REVISION)
        # CrispASR's generic library includes a SHA-256 header from c2pa-audio even when Android excludes the signer.
        for module, expected in (("ggml", GGML_REVISION), ("third_party/c2pa-audio", C2PA_AUDIO_REVISION)):
            if (self.source / module / ".git").exists() and self.git("-C", module, "status", "--porcelain"):
                raise RuntimeError(f"Native {module} source checkout has changes; refusing to overwrite it")
            self.git("submodule", "update", "--init", "--checkout", "--depth", "1", module)
            actual = self.git("-C", module, "rev-parse", "HEAD")
            if actual != expected:
                raise RuntimeError(f"{module} revision mismatch: {actual}")
        # Upstream's library CMake refers to the embedding app root for bundled
        # llama, WebRTC and codec sources. PROJECT_SOURCE_DIR is CrispASR's root.
        for name, adapted in self.adaptations().items():
            path = self.source / name
            if path.read_text(encoding="utf-8").strip() != adapted:
                path.write_text(adapted + "\n", encoding="utf-8")
        # CMake can verify source preparation even when a distribution scanner strips Git metadata.
        prepared = self.source / ".utterlane-revisions"
        pins = CRISP_PINS.read_bytes()
        if not prepared.is_file() or prepared.read_bytes() != pins:
            prepared.write_bytes(pins)
        print(f"Native sources ready: CrispASR {CRISP_REVISION[:12]}, ggml {GGML_REVISION[:12]}, c2pa-audio {C2PA_AUDIO_REVISION[:12]}")


class TranscribeSources:
    """This upstream vendors its patched ggml in the pinned commit, not a submodule."""
    def __init__(self, root):
        self.source = root / ".native-cache" / "transcribe"

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.source), *args], text=True).strip()

    def prepare(self):
        self.source.parent.mkdir(parents=True, exist_ok=True)
        if not self.source.exists():
            subprocess.run(["git", "clone", "--quiet", "--depth", "1", "https://github.com/NairoDorian/transcribe.cpp.git", str(self.source)], check=True)
        if self.git("status", "--porcelain", "--untracked-files=no"):
            raise RuntimeError("transcribe.cpp source checkout has changes; refusing to overwrite it")
        if self.git("rev-parse", "HEAD") != TRANSCRIBE_REVISION:
            self.git("fetch", "--quiet", "--depth", "1", "origin", TRANSCRIBE_REVISION)
            self.git("checkout", "--quiet", TRANSCRIBE_REVISION)
        if "GGML_TYPE_TQ1_G128" not in (self.source / "ggml/include/ggml.h").read_text(encoding="utf-8"):
            raise RuntimeError("Pinned transcribe.cpp is missing its ternary ggml type")
        print(f"Native sources ready: transcribe.cpp {TRANSCRIBE_REVISION[:12]} (vendored ternary ggml)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1])
    root = parser.parse_args().root
    NativeSources(root).prepare()
    TranscribeSources(root).prepare()
