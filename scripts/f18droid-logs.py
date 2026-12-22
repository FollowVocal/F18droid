#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Read F18droid logs ZIPs in both the current and the legacy layout.

Current archives (F18droid-logs-YYYYMMDD-HHMMSS.zip, R116.10+) keep every file under
F18droid-logs/.  Legacy archives (idroid-logs-YYYYMMDD-HHMMSS.zip, versions through
R116.9) store the same files flat at the archive root.  This module exposes one
normalized view over both so analysis tools do not need to migrate old reports.
"""

import argparse
import re
import sys
import zipfile
from pathlib import Path, PurePosixPath

ARCHIVE_NAME = re.compile(r"^(?:F18droid|idroid)-logs-\d{8}-\d{6}\.zip$")
ROOT = "F18droid-logs/"
ROOTED_KIND = "f18droid-rooted"
LEGACY_KIND = "legacy-flat"


class LogArchiveError(ValueError):
    pass


def archive_kind(name):
    """Return the archive layout expected from its file name, or None if unrecognized."""
    base = Path(name).name
    if not ARCHIVE_NAME.match(base):
        return None
    return ROOTED_KIND if base.startswith("F18droid-logs-") else LEGACY_KIND


class LogArchive:
    """Read-only normalized view of one F18droid/idroid logs archive."""

    def __init__(self, path):
        self.path = Path(path)
        if not self.path.is_file():
            raise LogArchiveError("missing archive: %s" % self.path)
        with zipfile.ZipFile(self.path) as archive:
            infos = [info for info in archive.infolist() if not info.is_dir()]
            if not infos:
                raise LogArchiveError("archive has no files: %s" % self.path)
            names = [info.filename for info in infos]
            prefixed = [name for name in names if name.startswith(ROOT)]
            if prefixed and len(prefixed) != len(names):
                raise LogArchiveError("archive mixes rooted and flat entries: %s" % self.path)
            self.kind = ROOTED_KIND if prefixed else LEGACY_KIND
            self._members = {}
            for info in infos:
                relative = info.filename[len(ROOT):] if self.kind == ROOTED_KIND else info.filename
                pure = PurePosixPath(relative)
                if (not relative or pure.is_absolute() or ".." in pure.parts
                        or relative in self._members):
                    raise LogArchiveError("unsafe or duplicate entry %r in %s" % (relative, self.path))
                self._members[relative] = info

    @property
    def names(self):
        return sorted(self._members)

    def has(self, name):
        return name in self._members

    def read(self, name):
        key = str(PurePosixPath(name))
        if key not in self._members:
            raise KeyError(name)
        with zipfile.ZipFile(self.path) as archive:
            return archive.read(self._members[key])

    def open(self, name):
        key = str(PurePosixPath(name))
        if key not in self._members:
            raise KeyError(name)
        archive = zipfile.ZipFile(self.path)
        stream = archive.open(self._members[key])
        # Keep the ZipFile alive until the member stream is closed.
        return _OwnedStream(archive, stream)

    def extract(self, destination):
        out = Path(destination)
        out.mkdir(parents=True, exist_ok=True)
        for name in self.names:
            target = out / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(self.read(name))
        return out


class _OwnedStream:
    def __init__(self, archive, stream):
        self._archive = archive
        self._stream = stream

    def __enter__(self):
        return self._stream

    def __exit__(self, exc_type, exc, tb):
        self._stream.close()
        self._archive.close()
        return False


def open_logs(path):
    """Open an old flat idroid-logs ZIP or a new rooted F18droid-logs ZIP."""
    return LogArchive(path)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    list_cmd = sub.add_parser("list", help="print normalized member names")
    list_cmd.add_argument("archive")
    cat_cmd = sub.add_parser("cat", help="write one normalized member to stdout")
    cat_cmd.add_argument("archive")
    cat_cmd.add_argument("name")
    extract_cmd = sub.add_parser("extract", help="extract normalized members into a directory")
    extract_cmd.add_argument("archive")
    extract_cmd.add_argument("destination")
    args = parser.parse_args(argv)

    archive = open_logs(args.archive)
    if args.command == "list":
        for name in archive.names:
            print(name)
    elif args.command == "cat":
        sys.stdout.buffer.write(archive.read(args.name))
    else:
        out = archive.extract(args.destination)
        print("extracted %d files (%s) to %s" % (len(archive.names), archive.kind, out))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())