#!/usr/bin/env python3
"""Host-side screenstream recorder for ``tests/device.sh``.

The runner needs one long-lived recording: it installs the pinned APK, starts
the MP4 and the UI recorder, and is then marked and driven by the shell suites.
This process is that lifetime.  It is deliberately a tiny line protocol instead
of a second test framework, so bash can use it without a JSON parser and the
device-free tooling test can replace it with a fake.

The lifetime, the marks, the UI scripts and the frames are ``adb-harness``'s
``capture.Session``; this file only translates the FIFO protocol to it.  Keeping
the consumer on that API is what gives the suite one clock for marks and frames
and one place to fix a screenstream change.

The transport is two FIFOs in the run directory.  The main shell opens them as
explicit descriptors and inherits those descriptors into every suite subshell;
the session opens the request FIFO read-only and the reply FIFO write-only.
That is why the shell uses a FIFO pair instead of a coprocess, whose descriptors
bash refuses to use from a subshell.

Requests, one per line on the request FIFO, the first space separating the
verb::

    MARK   <name>       one ui_marker call, kept on the recording's clock
    SEQ    <script>     one ui_sequence call (selectors, waits, taps)
    SNAP   <format>     one UI snapshot in the run directory
    FRAME  <name>       extract a frame when STOP finalises
    STOP   -            finalise, pull the UI files and the MP4, restore

Replies, one line each on the reply FIFO, ``OK`` or ``ERR`` followed by a space
and a one-line detail::

    OK version=0.6.2 out=/path
    OK frame=frames/check.png offset_ms=1234
    ERR screenstream start failed: ...

A gesture failure is ``ERR`` but does not end the session; a broken pipe or EOF
does, and the ``finally`` block stops the recording and restores the phone.  The
exit code is 0 for a normal stop and 3 when the run could not start at all.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path

#: The release this suite records with.  The file's SHA is checked by the
#: helper's pin as well, so a different APK is refused rather than recorded.
PINNED_VERSION = "0.6.2"
PINNED_SHA256 = (
    "7e579d9e6e14ba20e5ab898544121322529c95bf87b9eb1f74a2e9064e10f3f7"
)


def _one_line(value: object) -> str:
    return " ".join(str(value).split())


def _reply(reply, ok: bool, detail: object = "") -> None:
    print(("OK" if ok else "ERR") + " " + _one_line(detail),
          file=reply, flush=True)


def _safe(name: str) -> str:
    # The same mapping screenstream uses for frames/<mark>.png.  Keeping it
    # here lets the shell print the eventual path before the MP4 is final.
    cleaned = re.sub(r"[^A-Za-z0-9_.-]+", "_", name).strip("._")
    return cleaned or "frame"


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="one screenstream run for tests/device.sh")
    parser.add_argument("--out", required=True,
                        help="the run directory (run.json, MP4, UI files)")
    parser.add_argument("--requests", required=True,
                        help="FIFO the shell writes requests to")
    parser.add_argument("--replies", required=True,
                        help="FIFO the shell reads replies from")
    parser.add_argument("--serial", default=None,
                        help="adb serial; default is adb's own choice")
    parser.add_argument("--apk", default=None,
                        help="pinned screenstream APK (default: SCREENSTREAM_APK)")
    parser.add_argument("--version", default=PINNED_VERSION)
    parser.add_argument("--sha256", default=PINNED_SHA256)
    parser.add_argument("--adb", default="adb",
                        help="adb command or path")
    parser.add_argument("--timeout", type=float, default=30.0)
    return parser


def main(argv: list[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    try:
        requests = open(args.requests, "r", encoding="utf-8",
                        errors="replace", buffering=1)
    except OSError as failed:
        print("screenstream session: cannot open %s: %s"
              % (args.requests, _one_line(failed)),
              file=sys.stderr, flush=True)
        return 3
    try:
        replies = open(args.replies, "w", encoding="utf-8", buffering=1)
    except OSError as failed:
        print("screenstream session: cannot open %s: %s"
              % (args.replies, _one_line(failed)),
              file=sys.stderr, flush=True)
        requests.close()
        return 3
    try:
        return _serve(args, requests, replies)
    finally:
        for stream in (replies, requests):
            try:
                stream.close()
            except Exception:  # noqa: BLE001 - the transport is already gone
                pass


def _serve(args, requests, replies) -> int:
    out = Path(args.out)
    try:
        from adb_harness import capture  # type: ignore[import-not-found]
    except Exception as failed:  # noqa: BLE001 - the reason is the answer
        _reply(replies, False, "adb-harness is not installed: %s" % failed)
        return 3

    apk = args.apk or os.environ.get("SCREENSTREAM_APK") or ""
    # adb-harness reads ADB from the environment; the shell passes the adb it
    # already resolved, which may be a path rather than the one on PATH.
    os.environ["ADB"] = args.adb
    session = capture.Session(
        dir=out,
        serial=args.serial or "",
        source="stream",
        apk=apk,
        apk_version=args.version,
        apk_sha256=args.sha256,
        ui=True,
        timeout=args.timeout,
        on_note=lambda line: print("screenstream session: %s" % line,
                                   file=sys.stderr, flush=True),
    )
    started = False
    pending_frames: list[str] = []
    try:
        try:
            session.start()
        except BaseException as failed:  # noqa: BLE001 - report, then restore
            _reply(replies, False, "screenstream start failed: %s" % failed)
            return 3
        started = True
        version = (session.state.get("screenstream") or {}).get("version")
        _reply(replies, True, "version=%s out=%s" % (version or args.version, out))

        for raw in requests:
            line = raw.rstrip("\n")
            if not line:
                continue
            command, _, payload = line.partition(" ")
            command = command.upper()
            try:
                if command == "MARK":
                    mark = session.mark(payload)
                    relative = "frames/" + _safe(payload) + ".png"
                    offset = "" if mark.offset_ns is None else (
                        " offset_ms=%d" % (mark.offset_ns // 1_000_000))
                    _reply(replies, True, "frame=%s%s" % (relative, offset))
                elif command == "SEQ":
                    action = session.sequence(payload)
                    _reply(replies, True, "result=%s" % (
                        "ok" if action.result in (None, 0) else action.result))
                elif command == "SNAP":
                    path = session.snapshot(payload or "json")
                    _reply(replies, True, "path=%s" % Path(path).name)
                elif command == "FRAME":
                    pending_frames.append(payload)
                    _reply(replies, True,
                           "path=frames/%s.png" % _safe(payload))
                elif command == "STOP":
                    break
                else:
                    _reply(replies, False, "unknown command: %s" % command)
            except Exception as failed:  # noqa: BLE001 - keep the session alive
                _reply(replies, False, "%s: %s" % (
                    failed.__class__.__name__, failed))
    finally:
        if not started:
            return 3
        try:
            recording = session.stop()
        except Exception as failed:  # noqa: BLE001 - still try the frames
            _reply(replies, False, "screenstream stop failed: %s" % failed)
            return 0
        _extract_frames(recording, out, pending_frames)
        details = ["out=%s" % out]
        try:
            document = json.loads((out / "run.json").read_text(encoding="utf-8"))
        except (OSError, ValueError):
            document = {}
        artifacts = document.get("artifacts") or {}
        for key in ("mp4", "timeline", "index", "events", "actions"):
            if key in ("mp4", "timeline"):
                value = artifacts.get(key)
            else:
                value = (artifacts.get("ui") or {}).get(key)
            if value:
                details.append("%s=%s" % (key, value))
        details.append("marks=%d" % len(document.get("marks") or []))
        details.append("gestures=%d" % len(document.get("gestures") or []))
        if document.get("state"):
            details.append("state=%s" % document["state"])
        restored = (document.get("restore") or {}).get("restored")
        details.append("restored=%s" % ("true" if restored else "false"))
        _reply(replies, True, " ".join(details))
    return 0


def _extract_frames(recording, out: Path, pending) -> None:
    """Extract the frame named by every failed check and queued FRAME.

    The recording has already mapped each mark to a video time, so this is the
    one extractor; a missing ffmpeg is evidence, not a verdict.
    """
    # artifact_failure writes into DEVICE_ARTIFACTS, which is the parent of the
    # screenstream directory; a caller may also point the session straight at
    # the artifacts directory, so accept both layouts.
    names = out / "failure-marks"
    if not names.is_file():
        names = out.parent / "failure-marks"
    failed: list[str] = []
    if names.is_file():
        failed = names.read_text(encoding="utf-8", errors="replace").splitlines()
    wanted = failed + list(pending)
    seen: set[str] = set()
    for name in wanted:
        name = name.strip()
        if not name or name in seen:
            continue
        seen.add(name)
        target = out / "frames" / (_safe(name) + ".png")
        try:
            recording.frame(name, target)
        except Exception as failure:  # noqa: BLE001 - evidence, not a verdict
            print("frame: %s: %s" % (name, _one_line(failure)), file=sys.stderr,
                  flush=True)


if __name__ == "__main__":
    sys.exit(main())
