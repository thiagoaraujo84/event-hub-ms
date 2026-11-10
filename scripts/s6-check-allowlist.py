"""Regression guard: dev placeholders may be exempted only in .env.example.

Writes non-sensitive fixtures under a new temporary directory and preserves them.
No real credentials or project files are altered.
"""

import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def main():
    base = Path(tempfile.mkdtemp(prefix="eventhub-allowlist-check-"))
    config = (ROOT / ".gitleaks.toml").read_text(encoding="utf-8")
    config += """
[[rules]]
id = "s6-allowlist-fixture"
description = "Non-sensitive placeholder used only to verify allowlist scope"
regex = '''(dev-[a-z-]+)'''
secretGroup = 1
keywords = ["dev-"]
"""
    for name, filename, expected in [("allowed", ".env.example", 0), ("blocked", "fixture.txt", 10)]:
        directory = base / name
        directory.mkdir()
        (directory / ".gitleaks.toml").write_text(config, encoding="utf-8")
        (directory / filename).write_text("fixture = dev-contract-fixture\n", encoding="utf-8")
        result = subprocess.run(
            [
                "docker",
                "run",
                "--rm",
                "--mount",
                f"type=bind,src={directory.as_posix()},dst=/scan,readonly",
                "zricethezav/gitleaks:latest",
                "dir",
                "/scan",
                "--config",
                "/scan/.gitleaks.toml",
                "--redact",
                "--no-banner",
                "--exit-code",
                "10",
            ],
            capture_output=True,
            timeout=60,
        )
        assert result.returncode == expected, "allowlist must depend on both file path and full secret value"
    print("OK: exceção de desenvolvimento restrita ao .env.example")
    print(f"Fixtures não sensíveis preservadas em: {base}")


if __name__ == "__main__":
    main()
