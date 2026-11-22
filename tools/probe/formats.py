#!/usr/bin/env python3
"""List every audio format one client identity offers for some videos, and check that each
direct URL serves the whole file.

Usage: python3 tools/probe/formats.py [--client VISIONOS] [--full ITAG] <videoId>...

For each video: playability, then one line per audio format (itag, codec, bitrate,
averageBitrate, contentLength, audioQuality, loudnessDb, whether the URL is direct). Each direct
URL is then fetched twice with a Range header: the first 64 KiB and the last 64 KiB. Status
206 with a Content-Range total equal to contentLength on both means the server hands out the
end of the file too (ANDROID_VR failed exactly that: it stops after about a minute).
--full ITAG also downloads that format completely in 1 MiB ranges, as fulltest.py does.
"""
import argparse
import re
import time

import probe

CHUNK = 64 * 1024


def ranged(url, ua, start, end):
    s, h, b = probe.http(url, headers={"User-Agent": ua, "Range": f"bytes={start}-{end}"}, timeout=60)
    cr = h.get("Content-Range") or h.get("content-range") or ""
    m = re.search(r"/(\d+)$", cr)
    return s, len(b), int(m.group(1)) if m else None


def full_download(url, ua, total):
    got, t = 0, time.time()
    while got < total:
        end = min(got + 1024 * 1024, total) - 1
        s, n, _ = ranged(url, ua, got, end)
        if s != 206 or n == 0:
            return f"FAILED at {got}/{total}: http={s}"
        got += n
    dt = time.time() - t
    return f"whole file OK: {got}/{total} bytes in {dt:.1f}s ({got / dt / 1024:.0f} KiB/s)"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("videos", nargs="+")
    ap.add_argument("--client", default="VISIONOS")
    ap.add_argument("--full", type=int, action="append", default=[], help="itag to download completely")
    args = ap.parse_args()
    client = next(c for c in probe.CLIENTS if c["name"] == args.client)
    visitor = probe.visitor_data()
    print(f"client={client['name']} {client['version']} visitorData={'yes' if visitor else 'NO'}")
    for vid in args.videos:
        probe.VIDEO_ID = vid
        status, resp = probe.player(client, visitor)
        ps = resp.get("playabilityStatus", {})
        sd = resp.get("streamingData", {})
        title = resp.get("videoDetails", {}).get("title")
        secs = resp.get("videoDetails", {}).get("lengthSeconds")
        audio = [f for f in sd.get("adaptiveFormats", []) if f.get("mimeType", "").startswith("audio/")]
        print(f"\n== {vid} {title!r} {secs}s http={status} playability={ps.get('status')} "
              f"audio={len(audio)} expires={sd.get('expiresInSeconds')}")
        for f in sorted(audio, key=lambda f: -f.get("bitrate", 0)):
            kind = "direct" if "url" in f else ("cipher" if "signatureCipher" in f else "none")
            extras = [k for k in ("audioTrack", "isDrc", "xtags", "drmFamilies") if k in f]
            print(f"   itag={f.get('itag')} {f.get('mimeType')} bitrate={f.get('bitrate')} "
                  f"avg={f.get('averageBitrate')} size={f.get('contentLength')} "
                  f"quality={f.get('audioQuality')} rate={f.get('audioSampleRate')} ch={f.get('audioChannels')} "
                  f"loudnessDb={f.get('loudnessDb')} url={kind}{' extra=' + ','.join(extras) if extras else ''}")
        for f in audio:
            if "url" not in f or not f.get("contentLength"):
                continue
            total = int(f["contentLength"])
            head = ranged(f["url"], client["ua"], 0, CHUNK - 1)
            tail = ranged(f["url"], client["ua"], max(0, total - CHUNK), total - 1)
            ok = all(r[0] == 206 and r[2] == total for r in (head, tail))
            print(f"   fetch itag={f['itag']}: first64K http={head[0]} bytes={head[1]} total={head[2]} | "
                  f"last64K http={tail[0]} bytes={tail[1]} total={tail[2]} -> {'OK' if ok else 'FAIL'}")
            if f.get("itag") in args.full:
                print(f"   full itag={f['itag']}: {full_download(f['url'], client['ua'], total)}")


if __name__ == "__main__":
    main()
