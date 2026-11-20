#!/usr/bin/env python3
"""End-to-end check: search YouTube Music, resolve the top song with a direct-URL
client, and download the whole audio file in ranged chunks.

Usage: python3 tools/probe/fulltest.py "search query" [CLIENT_NAME]
"""
import json
import sys
import time

import probe

QUERY = sys.argv[1] if len(sys.argv) > 1 else "daft punk get lucky"
CLIENT = sys.argv[2] if len(sys.argv) > 2 else "ANDROID_VR"
SONGS_FILTER = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"  # "Songs" tab of YT Music search


def find_all(node, key, out):
    if isinstance(node, dict):
        for k, v in node.items():
            if k == key:
                out.append(v)
            find_all(v, key, out)
    elif isinstance(node, list):
        for v in node:
            find_all(v, key, out)
    return out


def search(visitor):
    body = dict(context=dict(client=dict(clientName="WEB_REMIX",
                                         clientVersion="1.20260707.12.00",
                                         hl="en", gl="US", visitorData=visitor)),
                query=QUERY, params=SONGS_FILTER)
    headers = {"User-Agent": probe.UA_WEB, "Content-Type": "application/json",
               "X-YouTube-Client-Name": "67",
               "X-YouTube-Client-Version": "1.20260707.12.00",
               "Origin": "https://music.youtube.com", "X-Goog-Visitor-Id": visitor}
    status, _, raw = probe.http(
        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
        data=json.dumps(body).encode(), headers=headers)
    resp = json.loads(raw)
    results = []
    for item in find_all(resp, "musicResponsiveListItemRenderer", []):
        vid = (item.get("playlistItemData") or {}).get("videoId")
        runs = find_all(item.get("flexColumns", []), "text", [])
        texts = [r for r in runs if isinstance(r, str)]
        mvtype = find_all(item, "musicVideoType", [])
        if vid:
            results.append((vid, " | ".join(texts[:4]), mvtype[0] if mvtype else "?"))
    return status, len(raw), results


def main():
    visitor = probe.visitor_data()
    status, size, results = search(visitor)
    print(f"search http={status} bytes={size} songs={len(results)}")
    for vid, text, mvtype in results[:5]:
        print(f"   {vid}  {mvtype}  {text}")
    if not results:
        return
    vid = results[0][0]
    probe.VIDEO_ID = vid
    client = next(c for c in probe.CLIENTS if c["name"] == CLIENT)
    status, resp = probe.player(client, visitor)
    ps = resp.get("playabilityStatus", {})
    audio = [f for f in resp.get("streamingData", {}).get("adaptiveFormats", [])
             if f.get("mimeType", "").startswith("audio/") and "url" in f]
    print(f"player[{CLIENT}] http={status} playability={ps.get('status')} "
          f"reason={ps.get('reason')!r} directAudio={len(audio)}")
    if not audio:
        return
    best = max(audio, key=lambda f: f.get("bitrate", 0))
    total = int(best["contentLength"])
    print(f"   best itag={best['itag']} {best['mimeType']} bitrate={best['bitrate']} "
          f"size={total} durationMs={best.get('approxDurationMs')}")
    chunk, got, start = 1024 * 1024, 0, time.time()
    while got < total:
        end = min(got + chunk, total) - 1
        s, _, b = probe.http(best["url"], headers={"User-Agent": client["ua"],
                                                   "Range": f"bytes={got}-{end}"})
        if s != 206 or not b:
            print(f"   FAILED at offset {got}: http={s} body={b[:120]!r}")
            return
        got += len(b)
    secs = time.time() - start
    print(f"   downloaded {got}/{total} bytes in {secs:.1f}s "
          f"({got / secs / 1024:.0f} KiB/s) -> whole file OK")


if __name__ == "__main__":
    main()
