#!/usr/bin/env python3
"""Windows-native deterministic upstream sync tool for PennyWise fork.

See docs/UPSTREAM_SYNC_GUIDE.md for the mandatory workflow and fork invariants.
This script performs only deterministic git, file-move, 3-way merge, and Gradle
verification tasks; semantic conflicts and feature decisions always stop for
human/AI review.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from datetime import datetime
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parent.parent
STATE_FILE = ROOT / "scripts" / "upstream_sync_state.json"
DEFAULT_BASE = "55edab802c8023dd62cc3af8bf4ebe807e104df5"
APP_PKG = "com.pennywiseai.tracker"
APP_PKG_PATH = "com/pennywiseai/tracker"

FORK_ONLY_PARSER_FILES = {
    "parser-core/src/main/kotlin/com/pennywiseai/parser/core/InvestmentDetector.kt",
}
FORK_ONLY_PARSER_PREFIXES = (
    "parser-core/src/main/kotlin/com/pennywiseai/parser/core/email/",
    "parser-core/src/test/kotlin/com/pennywiseai/parser/core/email/",
)
FORK_BUILD_PRESERVED_FILES = {
    "parser-core/build.gradle.kts",
    "shared/build.gradle.kts",
}
IOS_ONLY_PREFIXES = (
    "iosApp/",
    "parser-core/src/iosMain/",
    "parser-core/src/iosTest/",
    "shared/src/iosMain/",
)
IOS_ONLY_FILES = {
    "parser-core/src/test/kotlin/com/pennywiseai/parser/core/IosCompatibilityTest.kt",
    "parser-core/src/test/kotlin/com/pennywiseai/parser/core/IosParityFixture.kt",
    "parser-core/src/test/resources/ios-parity.tsv",
}
FORK_EXTRA_INVESTMENT_KEYWORDS = [
    '            "indian clearing corp",',
    '            "indmoney",',
    '            "ind money",',
    '            "prudent corporate advisory",',
]

VIEWMODEL_MOVES = {
    "AppLockViewModel.kt": "applock",
    "PermissionViewModel.kt": "permission",
    "RulesViewModel.kt": "rules",
    "BackgroundAccessViewModel.kt": "settings",
}

SEMANTIC_FLAGS = (
    "RefundLink",
    "refund_links",
    "ReimbursementStatus",
    "reimbursement_status",
    "refunded_total",
    "InsightsScreen",
    "InsightsEngine",
    "wrangler.jsonc",
    "phone.ts",
    "SettingsScreen",
    "SCHEMA_VERSION",
    "MIGRATION_",
    "SafeToSpend",
    "AmountCalculatorSheet",
)


@dataclass
class CmdResult:
    returncode: int
    stdout: str
    stderr: str


def run_cmd(
    args: list[str],
    *,
    cwd: Path = ROOT,
    env: dict[str, str] | None = None,
    check: bool = True,
) -> CmdResult:
    proc = subprocess.run(
        args,
        cwd=str(cwd),
        env=env,
        text=True,
        encoding="utf-8",
        errors="replace",
        capture_output=True,
    )
    if check and proc.returncode != 0:
        raise RuntimeError(
            f"Command failed ({proc.returncode}): {' '.join(args)}\n{proc.stderr.strip()}"
        )
    return CmdResult(proc.returncode, proc.stdout, proc.stderr)


def git(*args: str, check: bool = True) -> CmdResult:
    return run_cmd(["git", *args], check=check)


def load_state() -> dict:
    if STATE_FILE.exists():
        return json.loads(STATE_FILE.read_text(encoding="utf-8"))
    return {
        "upstream_remote": "upstream",
        "upstream_branch": "upstream/main",
        "base_commit": DEFAULT_BASE,
        "fork_schema_version": 76,
    }


def save_state(state: dict) -> None:
    STATE_FILE.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")


def extract_schema_version(ref: str) -> int | None:
    res = git(
        "show",
        f"{ref}:app/src/main/java/{APP_PKG_PATH}/data/database/PennyWiseDatabase.kt",
        check=False,
    )
    if res.returncode != 0:
        return None
    m = re.search(r"const\s+val\s+SCHEMA_VERSION\s*=\s*(\d+)", res.stdout)
    return int(m.group(1)) if m else None


def find_jdk21() -> Path | None:
    """Locate JDK 21 on Windows (JAVA_HOME first, then standard install dirs)."""
    candidates: list[Path] = []
    if env_home := os.environ.get("JAVA_HOME"):
        candidates.append(Path(env_home))

    search_roots = [
        Path(r"C:\Program Files\Java"),
        Path(r"C:\Program Files\Eclipse Adoptium"),
        Path(r"C:\Program Files\Microsoft"),
        Path(r"C:\Program Files\Android\Android Studio\jbr"),
        Path.home() / ".jdks",
    ]
    for root in search_roots:
        if not root.exists():
            continue
        if (root / "bin" / "java.exe").exists():
            candidates.append(root)
        else:
            for child in sorted(root.iterdir(), reverse=True):
                if child.is_dir() and (child / "bin" / "java.exe").exists():
                    candidates.append(child)

    for candidate in candidates:
        java_exe = candidate / "bin" / "java.exe"
        if not java_exe.exists():
            continue
        res = run_cmd([str(java_exe), "-version"], check=False)
        output = f"{res.stdout}\n{res.stderr}"
        m = re.search(r'version\s+"(\d+)', output)
        if m and m.group(1) == "21":
            return candidate
    return None


def cmd_snapshot(args: argparse.Namespace) -> int:
    head_branch = git("branch", "--show-current").stdout.strip() or "DETACHED"
    head_sha = git("rev-parse", "--short", "HEAD").stdout.strip()
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    backup_branch = f"backup/pre-sync-{ts}"
    backup_tag = f"pre-sync-{ts}"
    work_branch = f"sync/upstream-{ts}"

    dirty = git("status", "--porcelain").stdout.strip()
    if dirty:
        print("Working tree status before snapshot (untracked files will remain untouched):")
        print(dirty)
        print()

    if args.dry_run:
        print(f"[dry-run] Would create branch {backup_branch} and tag {backup_tag} at {head_sha} ({head_branch})")
        print(f"[dry-run] Would switch to new working branch {work_branch}")
        return 0

    git("branch", backup_branch, "HEAD")
    git("tag", backup_tag, "HEAD")
    git("checkout", "-b", work_branch)

    print(f"Created safety branch : {backup_branch} ({head_sha})")
    print(f"Created safety tag    : {backup_tag} ({head_sha})")
    print(f"Switched to branch    : {work_branch}")
    print(f"Rollback command      : git switch {head_branch} && git reset --hard {backup_branch}")
    return 0


def is_ios_path(path: str) -> bool:
    return path.startswith(IOS_ONLY_PREFIXES) or path in IOS_ONLY_FILES


def classify_commit(subject: str, files: list[str]) -> str:
    if files and all(is_ios_path(f) for f in files):
        return "iosApp (ignored)"
    if any(f.startswith("parser-core/") for f in files):
        return "parser-core"
    if any("PennyWiseDatabase" in f or "PennyWiseMigrations" in f or "/database/" in f for f in files):
        return "database"
    if any(f.startswith("relay/") or "/aiaccess/" in f for f in files):
        return "aiaccess/relay"
    if any("/backup/" in f for f in files):
        return "backup"
    if any("/presentation/" in f or "/ui/" in f for f in files):
        return "ui/presentation"
    if subject.lower().startswith("fix"):
        return "bugfix"
    return "other"


def cmd_status(args: argparse.Namespace) -> int:
    state = load_state()
    base = state["base_commit"]
    upstream_ref = state["upstream_branch"]

    if args.fetch:
        print(f"Fetching {state['upstream_remote']}...")
        git("fetch", state["upstream_remote"], "main")

    base_short = git("rev-parse", "--short", base).stdout.strip()
    upstream_short = git("rev-parse", "--short", upstream_ref).stdout.strip()
    head_short = git("rev-parse", "--short", "HEAD").stdout.strip()

    count_str = git("rev-list", "--count", f"{base}..{upstream_ref}").stdout.strip()
    total = int(count_str or "0")

    local_schema = extract_schema_version("HEAD")
    upstream_schema = extract_schema_version(upstream_ref)

    print(f"HEAD            : {head_short} ({git('branch', '--show-current').stdout.strip() or 'DETACHED'})")
    print(f"Recorded base   : {base_short} ({base})")
    print(f"Upstream target : {upstream_short} ({upstream_ref})")
    print(f"New commits     : {total}")
    print(f"Schema version  : local={local_schema} | upstream={upstream_schema}")

    if local_schema and upstream_schema and upstream_schema != state.get("fork_schema_version"):
        print("WARNING: Local schema differs from fork_schema_version in state file.")
    if total == 0:
        print("No new upstream commits since recorded base.")
        return 0

    raw_log = git(
        "log", "--name-only", "--pretty=format:__COMMIT__\t%H\t%s", f"{base}..{upstream_ref}"
    ).stdout
    buckets: dict[str, list[str]] = {
        "parser-core": [],
        "database": [],
        "aiaccess/relay": [],
        "backup": [],
        "ui/presentation": [],
        "bugfix": [],
        "iosApp (ignored)": [],
        "other": [],
    }
    commits: list[tuple[str, str, list[str]]] = []
    cur_sha, cur_subj, cur_files = "", "", []
    for line in raw_log.splitlines():
        if line.startswith("__COMMIT__\t"):
            if cur_sha:
                commits.append((cur_sha, cur_subj, cur_files))
            _, cur_sha, cur_subj = line.split("\t", 2)
            cur_files = []
        elif line.strip() and cur_sha:
            cur_files.append(line.strip())
    if cur_sha:
        commits.append((cur_sha, cur_subj, cur_files))

    for sha, subj, files in commits:
        cat = classify_commit(subj, files)
        buckets[cat].append(f"{sha[:9]} {subj}")

    print("\nCommit breakdown:")
    for cat, items in buckets.items():
        print(f"  {cat:<16}: {len(items)}")

    if buckets["parser-core"]:
        print("\nLatest parser-core commits (up to 10):")
        for item in buckets["parser-core"][:10]:
            print(f"  - {item}")

    return 0


def map_upstream_path_locally(path: str) -> str:
    if is_ios_path(path):
        return f"{path} [ignored: Android-only fork, iOS removed]"
    if f"/{APP_PKG_PATH}/presentation/" in path:
        if (ROOT / path).exists():
            return f"{path} [exact match]"
        candidate = path.replace(f"/{APP_PKG_PATH}/presentation/", f"/{APP_PKG_PATH}/ui/screens/")
        if (ROOT / candidate).exists():
            return f"{path} -> {candidate} (pre-reorg ui/screens)"
        return f"{path} [split/new upstream path]"
    return path


def cmd_inspect(args: argparse.Namespace) -> int:
    sha = args.commit
    header = git("show", "-s", "--format=%h %ci %s", sha).stdout.strip()
    stat = git("show", "--stat", "--format=", sha).stdout.strip()
    files = git("diff-tree", "--no-commit-id", "--name-only", "-r", sha).stdout.splitlines()
    patch = git("show", "--format=", sha).stdout

    print(f"Commit: {header}\n")
    print("Files & local path mapping:")
    for f in files:
        print(f"  - {map_upstream_path_locally(f)}")

    hits = [kw for kw in SEMANTIC_FLAGS if kw in patch]
    if hits:
        print("\nSemantic / fork-boundary flags found in patch:")
        for h in hits:
            print(f"  ! {h}")

    print("\nDiff stat:")
    print(stat)
    return 0


def rewrite_kotlin_references(
    path_replacements: list[tuple[str, str]], *, dry_run: bool
) -> int:
    """Update package lines, imports, and FQNs across app/src after git mv."""
    src_files = git("ls-files", "app/src").stdout.splitlines()
    kt_files = [ROOT / p for p in src_files if p.endswith((".kt", ".kts", ".xml"))]
    touched = 0
    for file_path in kt_files:
        if not file_path.exists():
            continue
        text = file_path.read_text(encoding="utf-8")
        new_text = text
        for old_pkg, new_pkg in path_replacements:
            new_text = new_text.replace(old_pkg, new_pkg)
        if new_text != text:
            touched += 1
            if not dry_run:
                file_path.write_text(new_text, encoding="utf-8")
    return touched


def cmd_reorg(args: argparse.Namespace) -> int:
    """Mechanically fold ui/screens/* and 4 feature ViewModels into presentation/*."""
    tracked = git("ls-files", "app/src").stdout.splitlines()
    moves: list[tuple[str, str]] = []
    pkg_rewrites: dict[str, str] = {}

    ui_screens_re = re.compile(
        rf"^(app/src/[^/]+/java/{re.escape(APP_PKG_PATH)})/ui/screens/(.+)$"
    )
    for src in tracked:
        m = ui_screens_re.match(src)
        if m:
            prefix, rest = m.group(1), m.group(2)
            dst = f"{prefix}/presentation/{rest}"
            moves.append((src, dst))
            rel_dir = Path(rest).parent.as_posix()
            if rel_dir == ".":
                # Top-level screen like AppLockScreen.kt -> presentation/applock/
                stem = Path(rest).stem.removesuffix("Screen").lower()
                dst = f"{prefix}/presentation/{stem}/{Path(rest).name}"
                moves[-1] = (src, dst)
                pkg_rewrites[f"{APP_PKG}.ui.screens.{Path(rest).stem}"] = (
                    f"{APP_PKG}.presentation.{stem}.{Path(rest).stem}"
                )
            else:
                old_sub = rel_dir.replace("/", ".")
                pkg_rewrites[f"{APP_PKG}.ui.screens.{old_sub}"] = (
                    f"{APP_PKG}.presentation.{old_sub}"
                )
            continue

        vm_re = re.compile(
            rf"^(app/src/[^/]+/java/{re.escape(APP_PKG_PATH)})/ui/viewmodel/([^/]+)$"
        )
        vm_match = vm_re.match(src)
        if vm_match and vm_match.group(2) in VIEWMODEL_MOVES:
            prefix, filename = vm_match.group(1), vm_match.group(2)
            target_pkg = VIEWMODEL_MOVES[filename]
            dst = f"{prefix}/presentation/{target_pkg}/{filename}"
            moves.append((src, dst))
            cls = Path(filename).stem
            pkg_rewrites[f"{APP_PKG}.ui.viewmodel.{cls}"] = (
                f"{APP_PKG}.presentation.{target_pkg}.{cls}"
            )
            file_text = (ROOT / src).read_text(encoding="utf-8")
            for decl_m in re.finditer(
                r"^(?:data |sealed |enum |open )?(?:class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)",
                file_text,
                re.MULTILINE,
            ):
                sym = decl_m.group(1)
                pkg_rewrites[f"{APP_PKG}.ui.viewmodel.{sym}"] = (
                    f"{APP_PKG}.presentation.{target_pkg}.{sym}"
                )

    if not moves:
        print("No ui/screens or feature ViewModel moves needed (already reorganized).")
        return 0

    print(f"Planned git mv operations: {len(moves)}")
    for src, dst in moves:
        print(f"  {src} -> {dst}")

    if args.dry_run:
        print("[dry-run] No files moved or rewritten.")
        return 0

    for src, dst in moves:
        dst_path = ROOT / dst
        dst_path.parent.mkdir(parents=True, exist_ok=True)
        git("mv", src, dst)

    # Fix moved files' own package declarations first, then all imports/FQNs.
    for _, dst in moves:
        dst_path = ROOT / dst
        content = dst_path.read_text(encoding="utf-8")
        m_pkg = re.match(r"^(package\s+)([^\r\n]+)", content)
        if m_pkg:
            old_decl = m_pkg.group(2).strip()
            if old_decl.startswith(f"{APP_PKG}.ui.screens"):
                # Derive exact new package from destination directory.
                rel_pkg = (
                    Path(dst)
                    .parent.as_posix()
                    .split(f"java/{APP_PKG_PATH}/", 1)[1]
                    .replace("/", ".")
                )
                new_decl = f"{APP_PKG}.{rel_pkg}"
                content = content.replace(
                    f"package {old_decl}", f"package {new_decl}", 1
                )
                dst_path.write_text(content, encoding="utf-8")
            elif old_decl == f"{APP_PKG}.ui.viewmodel":
                rel_pkg = (
                    Path(dst)
                    .parent.as_posix()
                    .split(f"java/{APP_PKG_PATH}/", 1)[1]
                    .replace("/", ".")
                )
                content = content.replace(
                    f"package {old_decl}", f"package {APP_PKG}.{rel_pkg}", 1
                )
                dst_path.write_text(content, encoding="utf-8")

    # Sort longest-first so nested packages replace cleanly before parent prefixes.
    ordered_rewrites = sorted(
        pkg_rewrites.items(), key=lambda kv: len(kv[0]), reverse=True
    )
    touched = rewrite_kotlin_references(ordered_rewrites, dry_run=False)
    print(f"Updated package/import references across {touched} files.")
    return 0


def resolve_bank_parser_conflict(merged_text: str) -> tuple[str, bool]:
    """Deterministically resolve the single expected BankParser.kt conflict."""
    conflict_pattern = re.compile(
        r"<<<<<<< .*?\n(.*?)=======\n(.*?)>>>>>>> .*?\n", re.DOTALL
    )
    matches = list(conflict_pattern.finditer(merged_text))
    if len(matches) != 1:
        return merged_text, False

    ours_block, theirs_block = matches[0].group(1), matches[0].group(2)
    if '"indmoney"' not in ours_block or "AUTO_PAY_RAIL" not in theirs_block:
        return merged_text, False

    # Inject the 4 fork keywords right after `// Investment platforms` in upstream block.
    anchor = "            // Investment platforms\n"
    if anchor not in theirs_block:
        return merged_text, False
    resolved_block = theirs_block.replace(
        anchor,
        anchor + "\n".join(FORK_EXTRA_INVESTMENT_KEYWORDS) + "\n",
        1,
    )
    resolved = conflict_pattern.sub(lambda _: resolved_block, merged_text, count=1)
    return resolved, True


def git_bytes(*args: str) -> bytes:
    proc = subprocess.run(["git", *args], cwd=str(ROOT), capture_output=True)
    if proc.returncode != 0:
        err = proc.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"git {' '.join(args)} failed ({proc.returncode}): {err}")
    return proc.stdout


def merge_three_way(base_ref: str, upstream_ref: str, rel_path: str) -> tuple[bool, str]:
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        base_f = tmp_dir / "base"
        ours_f = tmp_dir / "ours"
        theirs_f = tmp_dir / "theirs"

        base_f.write_bytes(git_bytes("show", f"{base_ref}:{rel_path}").replace(b"\r\n", b"\n"))
        ours_f.write_bytes((ROOT / rel_path).read_bytes().replace(b"\r\n", b"\n"))
        theirs_f.write_bytes(git_bytes("show", f"{upstream_ref}:{rel_path}").replace(b"\r\n", b"\n"))

        res = run_cmd(
            [
                "git",
                "merge-file",
                "-p",
                "-L",
                "fork",
                "-L",
                "base",
                "-L",
                "upstream",
                str(ours_f),
                str(base_f),
                str(theirs_f),
            ],
            check=False,
        )
        return res.returncode == 0, res.stdout


def cmd_sync_parser_core(args: argparse.Namespace) -> int:
    state = load_state()
    base = state["base_commit"]
    upstream_ref = state["upstream_branch"]

    diff_lines = git(
        "diff", "--no-renames", "--name-status", base, upstream_ref, "--", "parser-core/"
    ).stdout.splitlines()
    fork_touched = set(
        git("diff", "--name-only", base, "HEAD", "--", "parser-core/").stdout.splitlines()
    )

    print(f"Upstream parser-core changed files: {len(diff_lines)}")
    conflicts: list[str] = []
    skipped_build: list[str] = []

    for line in diff_lines:
        parts = line.split("\t")
        status, rel_path = parts[0], parts[-1]

        if rel_path in FORK_ONLY_PARSER_FILES or rel_path.startswith(FORK_ONLY_PARSER_PREFIXES) or is_ios_path(rel_path):
            continue
        if rel_path in FORK_BUILD_PRESERVED_FILES:
            skipped_build.append(rel_path)
            continue

        if args.dry_run:
            tag = "3-way-merge" if rel_path in fork_touched else f"upstream-{status}"
            print(f"  [dry-run] {tag}: {rel_path}")
            continue

        if status == "D":
            if rel_path in fork_touched:
                conflicts.append(rel_path)
            else:
                target = ROOT / rel_path
                if target.exists():
                    git("rm", "-f", rel_path)
            continue

        if rel_path in fork_touched and status == "M":
            clean, merged = merge_three_way(base, upstream_ref, rel_path)
            if not clean and rel_path.endswith("BankParser.kt"):
                merged, clean = resolve_bank_parser_conflict(merged)
                if clean:
                    print("Auto-resolved BankParser.kt (kept LOAN_REPAYMENT/AUTO_PAY_RAIL + 4 fork keywords).")
            (ROOT / rel_path).write_text(merged, encoding="utf-8")
            if not clean:
                conflicts.append(rel_path)
        else:
            git("checkout", upstream_ref, "--", rel_path)

    if skipped_build:
        print("\nPreserved build files (check gradle/libs.versions.toml manually if desired):")
        for f in skipped_build:
            print(f"  - {f}")

    if conflicts:
        print("\nCONFLICTS requiring manual review:")
        for c in conflicts:
            print(f"  ! {c}")
        return 2

    if not args.dry_run and args.update_banks_docs:
        print("\nRegenerating supported-banks.json / bank-samples.json / README.md...")
        rc = run_update_supported_banks()
        if rc != 0:
            return rc
        return run_verify("parser")

    return 0


def run_update_supported_banks() -> int:
    jdk21 = find_jdk21()
    if not jdk21:
        print(
            "ERROR: JDK 21 not found. Install JDK 21 or set JAVA_HOME to a JDK 21 directory.",
            file=sys.stderr,
        )
        return 1
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk21)
    env["PATH"] = f"{jdk21 / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["UPDATE_SUPPORTED_BANKS"] = "true"
    proc = subprocess.run(
        [
            str(ROOT / "gradlew.bat"),
            ":parser-core:jvmTest",
            "--tests",
            "com.pennywiseai.parser.core.SupportedBanksDocTest",
            "--tests",
            "com.pennywiseai.parser.core.BankSamplesDocTest",
            "--rerun-tasks",
        ],
        cwd=str(ROOT),
        env=env,
    )
    return proc.returncode


def run_verify(target: str) -> int:
    jdk21 = find_jdk21()
    if not jdk21:
        print(
            "ERROR: JDK 21 not found. Install JDK 21 or set JAVA_HOME to a JDK 21 directory.",
            file=sys.stderr,
        )
        return 1

    print(f"Using JDK 21: {jdk21}")
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk21)
    env["PATH"] = f"{jdk21 / 'bin'}{os.pathsep}{env.get('PATH', '')}"

    gradlew = str(ROOT / "gradlew.bat")
    tasks: list[str] = []
    if target in ("parser", "all"):
        tasks.append(":parser-core:test")
    if target in ("app", "all"):
        tasks.extend([":app:compileStandardDebugKotlin", ":app:testStandardDebugUnitTest"])

    proc = subprocess.run([gradlew, *tasks], cwd=str(ROOT), env=env)
    return proc.returncode


def cmd_verify(args: argparse.Namespace) -> int:
    return run_verify(args.target)


def cmd_prune_ios(args: argparse.Namespace) -> int:
    removed: list[str] = []
    tracked = git("ls-files", *IOS_ONLY_PREFIXES, *IOS_ONLY_FILES).stdout.splitlines()
    for p in tracked:
        if args.dry_run:
            print(f"  [dry-run] remove tracked: {p}")
        else:
            removed.append(p)
    if tracked and not args.dry_run:
        git("rm", "-rf", "--ignore-unmatch", *tracked)

    for rel in [*IOS_ONLY_PREFIXES, *IOS_ONLY_FILES]:
        target = ROOT / rel.rstrip("/")
        if target.exists():
            if args.dry_run:
                print(f"  [dry-run] clean untracked: {rel}")
            else:
                import shutil
                if target.is_dir():
                    shutil.rmtree(target)
                else:
                    target.unlink()
                removed.append(rel)

    settings_file = ROOT / "settings.gradle.kts"
    if settings_file.exists():
        content = settings_file.read_text(encoding="utf-8")
        cleaned = re.sub(r'\r?\n?include\(":iosApp"\)\r?\n?', "\n", content)
        if cleaned != content:
            if args.dry_run:
                print('  [dry-run] strip include(":iosApp") from settings.gradle.kts')
            else:
                settings_file.write_text(cleaned, encoding="utf-8")
                removed.append('settings.gradle.kts:include(":iosApp")')

    print(f"Pruned {len(removed)} iOS item(s)." if not args.dry_run else "Dry run complete.")
    return 0


def extract_upstream_version(ref: str) -> tuple[str | None, int | None]:
    """Read upstream versionName and versionCode from app/build.gradle.kts at ref."""
    res = git("show", f"{ref}:app/build.gradle.kts", check=False)
    if res.returncode != 0:
        return None, None
    m_name = re.search(r'versionName\s*=\s*"([^"]+)"', res.stdout)
    m_code = re.search(r'versionCode\s*=\s*(\d+)', res.stdout)
    return (m_name.group(1) if m_name else None), (int(m_code.group(1)) if m_code else None)


def cmd_advance_base(args: argparse.Namespace) -> int:
    state = load_state()
    full_sha = git("rev-parse", args.commit).stdout.strip()
    short_sha = full_sha[:9]
    is_anc = git("merge-base", "--is-ancestor", full_sha, state["upstream_branch"], check=False)
    if is_anc.returncode != 0:
        print(f"ERROR: {full_sha} is not an ancestor of {state['upstream_branch']}.", file=sys.stderr)
        return 1
    up_ver, up_code = extract_upstream_version(full_sha)
    state["base_commit"] = full_sha
    if up_ver:
        state["upstream_version"] = up_ver
    if up_code is not None:
        state["upstream_version_code"] = up_code
    state["last_updated"] = datetime.now().astimezone().isoformat(timespec="seconds")
    save_state(state)
    print(f"Updated base_commit to {full_sha} (upstream v{up_ver or 'unknown'} / code {up_code}) in {STATE_FILE.relative_to(ROOT)}")

    # Sync the <!-- UPSTREAM_BASE --> marker in README.md so README and AboutScreen stay aligned.
    readme_path = ROOT / "README.md"
    if readme_path.exists() and up_ver:
        readme_text = readme_path.read_text(encoding="utf-8")
        new_marker = f"<!-- UPSTREAM_BASE -->PennyWise AI v{up_ver} (`{short_sha}`)<!-- /UPSTREAM_BASE -->"
        updated, count = re.subn(
            r"<!-- UPSTREAM_BASE -->.*?<!-- /UPSTREAM_BASE -->",
            new_marker,
            readme_text,
            flags=re.S,
        )
        if count:
            readme_path.write_text(updated, encoding="utf-8")
            print(f"Updated <!-- UPSTREAM_BASE --> marker in README.md to v{up_ver} ({short_sha}).")
        else:
            print("NOTE: No <!-- UPSTREAM_BASE --> marker found in README.md — please update the upstream base version there manually.")
    return 0


def cmd_check_rebrand(_args: argparse.Namespace) -> int:
    """Audit user-facing files for accidental PennyWise, Discord, or /pro regressions."""
    violations: list[str] = []

    # 1. Android string XMLs: forbid "PennyWise" except backup-import strings, origin-story credits, and resource name attributes.
    xml_allow_keys = (
        'name="settings_import_data_subtitle"',
        'name="faq_backup_answer"',
        'name="app_journey_',
    )
    for p in sorted((ROOT / "app/src/main/res").glob("values*/strings*.xml")):
        for lineno, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
            s = line.strip()
            if s.startswith("<!--") or any(k in line for k in xml_allow_keys):
                continue
            body = re.sub(r'^[^>]*>', "", line)
            if re.search(r"pennywise", body, re.I):
                violations.append(f"{p.relative_to(ROOT)}:{lineno}: {s}")

    # 2. Android user-facing Kotlin UI / AI string literals.
    kt_dirs = [
        ROOT / "app/src/main/java/com/pennywiseai/tracker/presentation",
        ROOT / "app/src/main/java/com/pennywiseai/tracker/aiaccess",
        ROOT / "app/src/main/java/com/pennywiseai/tracker/ui",
    ]
    kt_allow = (
        "com.pennywiseai.tracker",
        "X-PennyWise-Reviewed-Writes",
        "PennyWiseCardV2",
        "PennyWisePassphrase",
        "pennywise_ai_access_device",
        "pennywise_permission_flags",
        "pennywise.zynth.dev",
        "github.com/paresh996/pennywiseai-tracker",
    )
    for d in kt_dirs:
        if not d.exists():
            continue
        for p in sorted(d.rglob("*.kt")):
            if p.name == "AppJourneyScreen.kt":
                # Origin story screen explicitly credits PennyWise.
                continue
            for lineno, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
                s = line.strip()
                if s.startswith(("package ", "import ", "//", "*", "/*")):
                    continue
                for lit in re.findall(r'"([^"]*pennywise[^"]*)"', line, re.I):
                    # Allow explicit legacy PennyWise backup detection in SettingsViewModel.
                    if p.name == "SettingsViewModel.kt" and "DetectedBackupType" in "".join(
                        p.read_text(encoding="utf-8").splitlines()[max(0, lineno - 1):lineno + 4]
                    ):
                        continue
                    # Allow upstream base version display in AboutScreen.
                    if p.name == "AboutScreen.kt" and lit.startswith("PennyWise v"):
                        continue
                    # Allow legacy migration/attribution search keywords in SettingsSearchIndex.
                    if p.name == "SettingsSearchIndex.kt" and ("pennywisebackup" in lit or "upstream pennywise" in lit or "creator pennywise" in lit):
                        continue
                    if not any(allow in lit for allow in kt_allow):
                        violations.append(f"{p.relative_to(ROOT)}:{lineno}: \"{lit}\"")

    # 3. pennywise-web views & routing (excluding unrouted ProViews.kt and BrandConfig.kt).
    web_ui = ROOT / "pennywise-web/server/src/main/kotlin"
    for p in sorted(web_ui.rglob("*.kt")):
        if p.name in ("ProViews.kt", "BrandConfig.kt"):
            continue
        for lineno, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
            s = line.strip()
            if s.startswith(("package ", "import ", "//", "*", "/*")):
                continue
            if "discord.gg" in s.lower() or 'get("/pro")' in s:
                violations.append(f"{p.relative_to(ROOT)}:{lineno}: {s}")
            for lit in re.findall(r'"([^"]*pennywise[^"]*)"', line, re.I):
                if (
                    "pennywise.zynth.dev" not in lit
                    and ".pennywisebackup" not in lit
                    and "pennywisebackup" not in lit
                    and "pennywise-duplicate-transaction" not in lit
                    and "pennywise migrate" not in lit
                    and lit != "pennywiseai-feedback-v1"
                ):
                    violations.append(f"{p.relative_to(ROOT)}:{lineno}: \"{lit}\"")

    # 4. relay user-facing source (excluding brand.ts and protocol-compat headers).
    relay_allow = (
        "X-PennyWise-Reviewed-Writes",
        "x-pennywise-submit",
        "X-PennyWise-Submit",
        "pennywise.zynth.dev",
    )
    for rel_dir in (ROOT / "relay/src", ROOT / "relay/dashboard/src"):
        if not rel_dir.exists():
            continue
        for p in sorted(rel_dir.rglob("*.ts*")):
            if p.name == "brand.ts":
                continue
            for lineno, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
                s = line.strip()
                if s.startswith(("//", "*", "/*")):
                    continue
                for lit in re.findall(r'["\'`]([^"\'`]*pennywise[^"\'`]*)["\'`]', line, re.I):
                    if not any(allow in lit for allow in relay_allow):
                        violations.append(f"{p.relative_to(ROOT)}:{lineno}: {lit}")

    if violations:
        print(f"Found {len(violations)} rebrand violation(s):")
        for v in violations:
            print(f"  ! {v}")
        return 1
    print("Rebrand check passed (0 unexpected PennyWise, Discord, or /pro references).")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="PennyWise fork deterministic upstream sync helper (Windows).")
    sub = parser.add_subparsers(dest="command", required=True)

    p_snap = sub.add_parser("snapshot", help="Create timestamped backup branch/tag + sync working branch.")
    p_snap.add_argument("--dry-run", action="store_true")
    p_snap.set_defaults(func=cmd_snapshot)

    p_stat = sub.add_parser("status", help="Summarize upstream commits since recorded base (read-only).")
    p_stat.add_argument("--fetch", action="store_true", help="Fetch origin/main first.")
    p_stat.set_defaults(func=cmd_status)

    p_insp = sub.add_parser("inspect", help="Inspect an upstream commit with local path & flag mapping.")
    p_insp.add_argument("commit", help="Commit hash or ref to inspect.")
    p_insp.set_defaults(func=cmd_inspect)

    p_reorg = sub.add_parser("reorg", help="Mechanically fold ui/screens & 4 ViewModels into presentation/.")
    p_reorg.add_argument("--dry-run", action="store_true")
    p_reorg.set_defaults(func=cmd_reorg)

    p_pc = sub.add_parser("sync-parser-core", help="3-way sync parser-core from recorded base to origin/main.")
    p_pc.add_argument("--dry-run", action="store_true")
    p_pc.add_argument("--update-banks-docs", action="store_true")
    p_pc.set_defaults(func=cmd_sync_parser_core)

    p_ver = sub.add_parser("verify", help="Run Windows Gradle verification gate with JDK 21.")
    p_ver.add_argument("target", nargs="?", default="all", choices=["parser", "app", "all"])
    p_ver.set_defaults(func=cmd_verify)

    p_ub = sub.add_parser("update-banks-docs", help="Windows equivalent of scripts/update-supported-banks.sh.")
    p_ub.set_defaults(func=lambda _: run_update_supported_banks())

    p_adv = sub.add_parser("advance-base", help="Advance recorded upstream base commit after a completed sync.")
    p_adv.add_argument("commit", help="Upstream commit hash to record.")
    p_adv.set_defaults(func=cmd_advance_base)

    p_prune = sub.add_parser("prune-ios", help="Remove any iosApp/ or KMP iOS files/includes (e.g. after git merge --no-commit).")
    p_prune.add_argument("--dry-run", action="store_true")
    p_prune.set_defaults(func=cmd_prune_ios)

    p_reb = sub.add_parser("check-rebrand", help="Verify Autocent rebrand invariants across app, web, and relay.")
    p_reb.set_defaults(func=cmd_check_rebrand)

    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
