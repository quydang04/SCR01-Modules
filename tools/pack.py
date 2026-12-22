#!/usr/bin/env python3
import hashlib
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULES_DIR = ROOT / "modules"
DIST_DIR = ROOT / "dist"

EXCLUDE_NAMES = {"update.json", "CHANGELOG.md", ".gitkeep"}
EXCLUDE_DIRS = {"generated", "__pycache__", ".git"}


def read_prop(prop_path: Path) -> dict[str, str]:
    props: dict[str, str] = {}
    for line in prop_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip()
    return props


def should_include(rel: Path) -> bool:
    if any(part in EXCLUDE_DIRS for part in rel.parts):
        return False
    if rel.name in EXCLUDE_NAMES or rel.name == "service.log" or rel.name.startswith(".sysui-state."):
        return False
    if rel.suffix == ".zip":
        return False
    return True


def pack_module(mod_dir: Path) -> tuple[Path, str]:
    prop_path = mod_dir / "module.prop"
    if not prop_path.is_file():
        raise FileNotFoundError(f"Missing {prop_path}")
    props = read_prop(prop_path)
    mod_id = props["id"]
    version = props["version"]
    v_tag = version if version.startswith("v") else f"v{version}"
    out_zip = DIST_DIR / f"{mod_id}-{v_tag}.zip"

    DIST_DIR.mkdir(parents=True, exist_ok=True)
    if out_zip.exists():
        out_zip.unlink()

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for path in sorted(mod_dir.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(mod_dir)
            if not should_include(rel):
                continue
            arcname = rel.as_posix()
            zi = zipfile.ZipInfo(arcname)
            zi.date_time = (2026, 12, 22, 12, 0, 0)
            zi.create_system = 3  # Unix
            mode = 0o755 if arcname.endswith(".sh") else 0o644
            zi.external_attr = (0o100000 | mode) << 16
            zi.compress_type = zipfile.ZIP_DEFLATED
            data = path.read_bytes()
            if path.suffix in {".sh", ".prop", ".md"} or path.name == "skip_mount":
                data = data.replace(b"\r\n", b"\n")
            z.writestr(zi, data)

    with zipfile.ZipFile(out_zip, "r") as z:
        bad = z.testzip()
        if bad is not None:
            raise RuntimeError(f"ZIP verification failed on {bad}")

    sha = hashlib.sha256(out_zip.read_bytes()).hexdigest()
    print(f"Packed {out_zip.name} ({out_zip.stat().st_size:,} bytes) sha256={sha}")
    return out_zip, sha


def main() -> int:
    targets = sys.argv[1:]
    if targets:
        mod_dirs = [MODULES_DIR / t for t in targets]
    else:
        mod_dirs = sorted(p for p in MODULES_DIR.iterdir() if p.is_dir() and (p / "module.prop").is_file())

    if not mod_dirs:
        print("No modules found to pack.", file=sys.stderr)
        return 1

    sums = []
    for mod_dir in mod_dirs:
        if not mod_dir.is_dir():
            print(f"Module directory not found: {mod_dir}", file=sys.stderr)
            return 1
        out_zip, sha = pack_module(mod_dir)
        sums.append(f"{sha}  {out_zip.name}")

    sums_path = DIST_DIR / "SHA256SUMS"
    sums_path.write_bytes(("\n".join(sums) + "\n").encode("utf-8"))
    print(f"Wrote {sums_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
