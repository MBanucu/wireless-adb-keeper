#!/usr/bin/env python3
"""Host-side screenstream recorder for ``tests/device.sh``.

The runner needs one long-lived ``ScreenStreamClient.run.Run``: it installs the
pinned APK, starts the MP4 and the UI recorder, and is then marked and driven by
the shell suites.  This process is that lifetime.  It is deliberately a tiny
line protocol instead of a second test framework, so bash can use it without a
JSON parser and the device-free tooling test can replace it with a fake.

The transport is two FIFOs in the run directory.  The main shell opens them as
explicit descriptors and inherits those descriptors into every suite subshell;
the session opens the request FIFO read-only and the reply FIFO write-only.
That is why the shell uses a FIFO pair instead of a coprocess, whose descriptors
bash refuses to use from a subshell.

Requests, one per line on the request FIFO, the first space separating the
verb::

    MARK   <name>       ui_marker + the frame the mark would extract
    SEQ    <script>     one ui_sequence call (selectors, waits, taps)
    SNAP   <format>     one UI snapshot in the run directory
    FRAME  <name>       extract a frame now (normally STOP does the failures)
    STOP   -            finalise, pull the UI files and the MP4, restore

Replies, one line each on the reply FIFO, ``OK`` or ``ERR`` followed by a space
and a one-line detail::

    OK version=0.5.1 out=/path
    OK frame=frames/check.png offset_ms=1234
    ERR screenstream start failed: ...

A gesture failure is ``ERR`` but does not end the session; a broken pipe or EOF
does, and the ``finally`` block stops the recording and restores the phone.  The
exit code is 0 for a normal stop and 3 when the run could not start at all.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

#: The release this suite records with.  The file's SHA is checked by Run.
PINNED_VERSION = "0.5.1"
PINNED_SHA256 = (
    "93839572e162f6081d6440333793b26576bb2f513bf45bc338583fd4c3efddba"
)


def _one_line(value: object) -> str:
    return " ".join(str(value).split())


def _reply(reply, ok: bool, detail: object = "") -> None:
    print(("OK" if ok else "ERR") + " " + _one_line(detail),
          file=reply, flush=True)


def _safe(name: str) -> str:
    # The same mapping Run.mark_frame uses for frames/<mark>.png.  Keeping it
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
        from screenstream_client.run import (  # type: ignore[import-not-found]
            FrameError,
            GestureError,
            Run,
        )
    except Exception as failed:  # noqa: BLE001 - the reason is the answer
        _reply(replies, False, "screenstream-client is not installed: %s" % failed)
        return 3

    apk = args.apk or os.environ.get("SCREENSTREAM_APK") or None
    run = Run(
        out=out,
        serial=args.serial or None,
        apk=apk,
        version=args.version,
        sha256=args.sha256,
        record=True,
        ui_record=True,
        adb=args.adb,
        timeout=args.timeout,
    )
    started = False
    try:
        try:
            run.start()
        except BaseException as failed:  # noqa: BLE001 - report, then restore
            _reply(replies, False, "screenstream start failed: %s" % failed)
            return 3
        started = True
        _reply(replies, True, "version=%s out=%s" % (run.version, out))

        for raw in requests:
            line = raw.rstrip("\n")
            if not line:
                continue
            command, _, payload = line.partition(" ")
            command = command.upper()
            try:
                if command == "MARK":
                    mark = run.mark(payload)
                    relative = "frames/" + _safe(payload) + ".png"
                    offset = "" if mark.offset_ns is None else (
                        " offset_ms=%d" % (mark.offset_ns // 1_000_000))
                    _reply(replies, True, "frame=%s%s" % (relative, offset))
                elif command == "SEQ":
                    action = run.sequence(payload)
                    _reply(replies, True, "result=%s" % (
                        "ok" if action.result in (None, 0) else action.result))
                elif command == "SNAP":
                    path = run.snapshot(payload or "json")
                    _reply(replies, True, "path=%s" % path.name)
                elif command == "FRAME":
                    path = run.mark_frame(payload)
                    _reply(replies, True, "path=%s" % path.name)
                elif command == "STOP":
                    break
                else:
                    _reply(replies, False, "unknown command: %s" % command)
            except GestureError as failed:
                _reply(replies, False, "%s failed: %s" % (
                    getattr(failed.action, "instruction", command),
                    failed))
            except FrameError as failed:
                ref = failed.ref
                hint = "" if ref is None else " at %.3f s" % ref.file_seconds
                _reply(replies, False, "%s%s" % (failed, hint))
            except Exception as failed:  # noqa: BLE001 - keep the session alive
                _reply(replies, False, "%s: %s" % (
                    failed.__class__.__name__, failed))
    finally:
        try:
            run.stop(raise_errors=False)
        except Exception as failed:  # noqa: BLE001 - still try the frames
            if started:
                _reply(replies, False, "screenstream stop failed: %s" % failed)
        if not started:
            return 3
        _extract_failures(run, out)
        details = ["out=%s" % out]
        for key in ("mp4", "timeline", "index", "events", "actions"):
            value = run.run.get("artifacts", {})
            if key == "mp4":
                value = value.get("mp4")
            elif key == "timeline":
                value = value.get("timeline")
            else:
                value = (value.get("ui") or {}).get(key)
            if value:
                details.append("%s=%s" % (key, value))
        details.append("marks=%d" % len(run.marks))
        details.append("gestures=%d" % len(run.run.get("gestures", [])))
        if run.run.get("state"):
            details.append("state=%s" % run.run["state"])
        restored = (run.run.get("restore") or {}).get("restored")
        details.append("restored=%s" % ("true" if restored else "false"))
        _reply(replies, True, " ".join(details))
    return 0


def _extract_failures(run, out: Path) -> None:
    """Extract the frame named by every failed check, after the MP4 is pulled.

    ``Run.stop`` writes ``run.json`` before it returns, so a frame recorded here
    updates the same index.  A missing ffmpeg is not fatal: the offset is still
    in ``run.json`` and the shell already printed the candidate path.
    """
    # artifact_failure writes into DEVICE_ARTIFACTS, which is the parent of the
    # screenstream directory; a caller may also point the session straight at
    # the artifacts directory, so accept both layouts.
    names = out / "failure-marks"
    if not names.is_file():
        names = out.parent / "failure-marks"
    if not names.is_file():
        return
    seen: set[str] = set()
    for line in names.read_text(encoding="utf-8", errors="replace").splitlines():
        name = line.strip()
        if not name or name in seen:
            continue
        seen.add(name)
        try:
            run.mark_frame(name)
        except Exception as failed:  # noqa: BLE001 - evidence, not a verdict
            print("frame: %s: %s" % (name, _one_line(failed)), file=sys.stderr,
                  flush=True)


if __name__ == "__main__":
    sys.exit(main())
