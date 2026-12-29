"""Print deterministic, local-only station results. No game or service inputs."""

import json
from pathlib import Path
import sys

# Isolated Python (-I) excludes even this script's directory.
if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parent))

import credit
import history
import market


def compare():
    """Each block starts with fresh funds. Never total these independent trials."""
    return {
        "scope": "fictional station experiments, no settlement or game effects",
        "market": market.run(),
        "credit": credit.run(),
        "history": history.run(),
    }


if __name__ == "__main__":
    print(json.dumps(compare(), sort_keys=True, indent=2, allow_nan=False))
