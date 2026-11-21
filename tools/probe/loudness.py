#!/usr/bin/env python3
"""Show the loudness information the VISIONOS `player` response carries for some videos.

Usage: python3 tools/probe/loudness.py <videoId> [videoId ...]
Prints, per video, `playerConfig.audioConfig` and the `loudnessDb` of every audio format in
`streamingData.adaptiveFormats`. Anonymous: only a visitor id fetched on the spot is sent.
"""
import json
import re
import sys
import urllib.error
import urllib.request

UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
CLIENT = dict(name="VISIONOS", version="1.02", id="101",
              ua="Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 "
                 "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
              extra=dict(osName="visionOS", osVersion="26.5.23O471", deviceMake="Apple",
                         deviceModel="RealityDevice17,1"))


def http(url, data=None, headers=None, timeout=20):
    req = urllib.request.Request(url, data=data, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except Exception as e:  # network errors
        return 0, repr(e).encode()


def visitor_data():
    _, body = http("https://www.youtube.com/sw.js_data",
                   headers={"User-Agent": UA_WEB, "Accept-Language": "en-US"})
    m = re.search(r'"(Cg[A-Za-z0-9_%-]{20,})"', body.decode("utf-8", "replace"))
    return m.group(1) if m else None


def player(video_id, visitor):
    c = CLIENT
    ctx = dict(clientName=c["name"], clientVersion=c["version"], hl="en", gl="US", **c["extra"])
    if visitor:
        ctx["visitorData"] = visitor
    body = dict(context=dict(client=ctx), videoId=video_id, contentCheckOk=True, racyCheckOk=True)
    headers = {
        "User-Agent": c["ua"],
        "Content-Type": "application/json",
        "X-YouTube-Client-Name": c["id"],
        "X-YouTube-Client-Version": c["version"],
        "Origin": "https://www.youtube.com",
    }
    if visitor:
        headers["X-Goog-Visitor-Id"] = visitor
    status, raw = http("https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                       data=json.dumps(body).encode(), headers=headers)
    try:
        return status, json.loads(raw)
    except Exception:
        return status, {}


def find_keys(node, needle, path=""):
    """Every path in the JSON tree whose key mentions `needle` (case-insensitive)."""
    hits = []
    if isinstance(node, dict):
        for k, v in node.items():
            p = f"{path}.{k}" if path else k
            if needle in k.lower():
                hits.append((p, v))
            hits += find_keys(v, needle, p)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            hits += find_keys(v, needle, f"{path}[{i}]")
    return hits


def main():
    ids = sys.argv[1:]
    if not ids:
        sys.exit(__doc__)
    visitor = visitor_data()
    print(f"client={CLIENT['name']} {CLIENT['version']} visitorData={'yes' if visitor else 'NO'}")
    for vid in ids:
        status, resp = player(vid, visitor)
        ps = resp.get("playabilityStatus", {})
        title = resp.get("videoDetails", {}).get("title")
        audio_cfg = resp.get("playerConfig", {}).get("audioConfig")
        print(f"\n== {vid} http={status} playability={ps.get('status')} title={title!r}")
        print(f"   playerConfig.audioConfig={json.dumps(audio_cfg)}")
        fmts = resp.get("streamingData", {}).get("adaptiveFormats", [])
        for f in fmts:
            if not f.get("mimeType", "").startswith("audio/"):
                continue
            print(f"     itag={f.get('itag')} {f.get('mimeType')} bitrate={f.get('bitrate')} "
                  f"loudnessDb={f.get('loudnessDb')} trackAbsoluteLoudnessLkfs="
                  f"{f.get('trackAbsoluteLoudnessLkfs')}")
        other = [(p, v) for p, v in find_keys(resp, "loudness")
                 if not p.startswith("playerConfig.audioConfig")
                 and not re.match(r"streamingData\.adaptiveFormats\[\d+\]\.(loudnessDb|trackAbsoluteLoudnessLkfs)$", p)]
        for p, v in other:
            print(f"   other: {p}={json.dumps(v)[:120]}")


if __name__ == "__main__":
    main()
