#!/usr/bin/env python3
"""Does one client identity's direct URL serve the WHOLE file, the way a player reads it?

Usage:
  python3 tools/probe/wholefile.py --client LABEL [--itag N] [--chunk KIB] [--open-ended]
                                   [--other-ua] [--wait SEC] <videoId>...

LABEL is an identity label from clients.py (e.g. IOS_PRODUCER_0.147, ANDROID_KIDS,
ANDROID_VR_1.61.48). For each video: one player request, then the chosen audio format (default:
the best direct audio, else muxed itag 18) is downloaded from start to end in sequential Range
requests of --chunk KiB (default 1024). The first failure is printed with its offset and the
matching position in seconds, so a time-based cut (like ANDROID_VR 1.65.10 at ~1 min) shows up.

  --open-ended  also try one `Range: bytes=0-` request for the whole file
  --other-ua    send a different User-Agent to the media server than to the player endpoint
  --wait SEC    sleep this long between the player request and the download (URL age check)

Writes nothing to disk; prints sizes, speeds and the Content-Type.
"""
import argparse
import re
import time

import clients
import probe


def ranged(url, ua, start, end):
    s, h, b = probe.http(url, headers={"User-Agent": ua, "Range": f"bytes={start}-{end}"}, timeout=60)
    cr = h.get("Content-Range") or h.get("content-range") or ""
    m = re.search(r"/(\d+)$", cr)
    return s, b, (int(m.group(1)) if m else None), h


def pick(resp, itag):
    sd = resp.get("streamingData", {})
    fmts = [f for f in sd.get("adaptiveFormats", []) + sd.get("formats", []) if "url" in f]
    if itag:
        return next((f for f in fmts if f.get("itag") == itag), None)
    audio = [f for f in fmts if f.get("mimeType", "").startswith("audio/")]
    if audio:
        return max(audio, key=lambda f: f.get("bitrate", 0))
    return next((f for f in fmts if f.get("itag") == 18), None)


def whole(url, ua, total, chunk, dur_ms):
    got, t = 0, time.time()
    while total is None or got < total:
        end = got + chunk - 1 if total is None else min(got + chunk, total) - 1
        s, b, tot, _ = ranged(url, ua, got, end)
        if total is None:
            total = tot
        if s != 206 or not b:
            pos = f" (~{got / total * dur_ms / 1000:.0f}s of {dur_ms / 1000:.0f}s)" if total and dur_ms else ""
            return False, f"FAILED at byte {got}/{total}{pos}: http={s} body={b[:80]!r}"
        got += len(b)
    dt = time.time() - t
    return True, f"whole file OK: {got}/{total} bytes in {dt:.1f}s ({got / dt / 1024:.0f} KiB/s)"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("videos", nargs="+")
    ap.add_argument("--client", required=True)
    ap.add_argument("--itag", type=int)
    ap.add_argument("--chunk", type=int, default=1024)
    ap.add_argument("--open-ended", action="store_true")
    ap.add_argument("--other-ua", action="store_true")
    ap.add_argument("--wait", type=float, default=0)
    a = ap.parse_args()
    row = clients.identity(a.client)
    visitor = probe.visitor_data()
    for vid in a.videos:
        status, resp = clients.player(row, vid, visitor)
        ps = resp.get("playabilityStatus", {})
        f = pick(resp, a.itag)
        print(f"\n== {a.client} {vid}: http={status} playability={ps.get('status')} "
              f"reason={ps.get('reason')!r}")
        if not f:
            print("   no usable direct format")
            time.sleep(1.5)
            continue
        dur_ms = int(f.get("approxDurationMs") or 0)
        total = int(f["contentLength"]) if f.get("contentLength") else None
        print(f"   itag={f['itag']} {f.get('mimeType')} bitrate={f.get('bitrate')} size={total} "
              f"durationMs={dur_ms} loudnessDb={f.get('loudnessDb')}")
        ua = "okhttp/4.12.0" if a.other_ua else row[4]
        if a.wait:
            time.sleep(a.wait)
        ok, msg = whole(f["url"], ua, total, a.chunk * 1024, dur_ms)
        print(f"   chunk={a.chunk}KiB ua={'other' if a.other_ua else 'same'}: {msg}")
        if a.open_ended:
            time.sleep(1)
            t = time.time()
            s, h, b = probe.http(f["url"], headers={"User-Agent": ua, "Range": "bytes=0-"}, timeout=120)
            dt = time.time() - t
            print(f"   open-ended bytes=0-: http={s} bytes={len(b)} in {dt:.1f}s "
                  f"type={h.get('Content-Type')}")
        time.sleep(1.5)


if __name__ == "__main__":
    main()
