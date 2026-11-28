#!/usr/bin/env python3
"""Sweep many InnerTube client identities on the `player` endpoint and report, for each, what kind
of audio it hands out: direct URLs, signatureCipher (needs the player JavaScript), nothing, or only
an HLS / DASH / SABR manifest.

Usage:
  python3 tools/probe/clients.py [--only NAME[,NAME..]] [--host www|music|googleapis]
                                 [--fetch] [--json OUT] <videoId>

  --only    comma-separated identity labels from IDENTITIES below (default: all)
  --host    which host to send the player request to; identities may also pin their own host
  --fetch   for the best direct audio URL (or itag 18 when there is no adaptive audio), request the
            first 64 KiB and the last 64 KiB with Range headers. 206 on both means the server hands
            out the end of the file; ANDROID_VR fails exactly that (it stops after about a minute).
  --json    write the raw summaries to a file (use tools/probe/out/, which git ignores)

One player request per identity, 1.5 s apart. Client constants come from public client tables
(yt-dlp `_base.py`, MetrolistGroup/innertubex `YouTubeClient.kt`, November 2026); historical ones
may be refused, which is itself a result.
"""
import argparse
import json
import re
import sys
import time
import urllib.parse

import probe

UA_WEB = probe.UA_WEB
UA_SAFARI = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 "
             "(KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)")
UA_TV = probe.UA_TV
EMBED = {"thirdParty": {"embedUrl": "https://www.reddit.com/"}}


def ios_ua(pkg, ver, ios="18_3_2"):
    return f"com.google.ios.{pkg}/{ver} (iPhone16,2; U; CPU iOS {ios} like Mac OS X;)"


IOS_DEV = dict(osName="iPhone", osVersion="18.3.2.22D82", deviceMake="Apple", deviceModel="iPhone16,2")
AND11 = dict(osName="Android", osVersion="11", androidSdkVersion="30")
VR = dict(osName="Android", osVersion="12L", deviceMake="Oculus", deviceModel="Quest 3", androidSdkVersion="32")

# label, clientName, clientVersion, numeric id (None = omit header), User-Agent, extra context fields
IDENTITIES = [
    ("VISIONOS_1.02", "VISIONOS", "1.02", "101",
     "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) "
     "Version/26.0 Safari/605.1.15",
     dict(osName="visionOS", osVersion="26.5.23O471", deviceMake="Apple", deviceModel="RealityDevice17,1")),
    ("VISIONOS_0.1", "VISIONOS", "0.1", "101",
     "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) "
     "Version/17.5 Safari/605.1.15",
     dict(osName="VISION_OS", osVersion="1.3", deviceMake="Apple", deviceModel="RealityDevice14,1",
          platform="MOBILE")),
    ("ANDROID_VR_1.65.10", "ANDROID_VR", "1.65.10", "28",
     "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; "
     "eureka-user Build/SQ3A.220605.009.A1) gzip", VR),
    ("ANDROID_VR_1.61.48", "ANDROID_VR", "1.61.48", "28",
     "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Quest 3; "
     "Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3)",
     dict(VR, osVersion="12")),
    ("ANDROID_VR_1.43.32", "ANDROID_VR", "1.43.32", "28",
     "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; "
     "Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)",
     dict(VR, osVersion="12")),
    ("ANDROID_VR_1.71.26", "ANDROID_VR", "1.71.26", "28",
     "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 14; eureka-user "
     "Build/UP1A.231005.007.A1) gzip", dict(VR, osVersion="14", androidSdkVersion="34")),
    ("ANDROID", "ANDROID", "21.26.364", "3",
     "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip", AND11),
    ("ANDROID_TESTSUITE", "ANDROID_TESTSUITE", "1.9", "30",
     "com.google.android.youtube/1.9 (Linux; U; Android 11) gzip", AND11),
    ("ANDROID_CREATOR", "ANDROID_CREATOR", "25.03.101", "14",
     "com.google.android.apps.youtube.creator/25.03.101 (Linux; U; Android 15; en_US; Pixel 9 Pro "
     "Fold; Build/AP3A.241005.015.A2; Cronet/132.0.6779.0)",
     dict(osName="Android", osVersion="15", deviceMake="Google", deviceModel="Pixel 9 Pro Fold",
          androidSdkVersion="35")),
    ("ANDROID_UNPLUGGED", "ANDROID_UNPLUGGED", "8.49.0", "29",
     "com.google.android.apps.youtube.unplugged/8.49.0 (Linux; U; Android 11) gzip", AND11),
    ("ANDROID_MUSIC_5.34", "ANDROID_MUSIC", "5.34.51", "21",
     "com.google.android.apps.youtube.music/5.34.51 (Linux; U; Android 11) gzip", AND11),
    ("ANDROID_MUSIC_8.47", "ANDROID_MUSIC", "8.47.54", "21",
     "com.google.android.apps.youtube.music/8.47.54 (Linux; U; Android 14) gzip",
     dict(osName="Android", osVersion="14", androidSdkVersion="34")),
    ("ANDROID_KIDS", "ANDROID_KIDS", "7.36.1", "18",
     "com.google.android.apps.youtube.kids/7.36.1 (Linux; U; Android 11) gzip", AND11),
    ("ANDROID_PRODUCER", "ANDROID_PRODUCER", "0.111.1", "91",
     "com.google.android.apps.youtube.producer/0.111.1 (Linux; U; Android 11) gzip", AND11),
    ("IOS", "IOS", "21.26.4", "5", ios_ua("youtube", "21.26.4"), IOS_DEV),
    ("IOS_MUSIC", "IOS_MUSIC", "7.27.0", "26", ios_ua("youtubemusic", "7.27.0", "18_1_0"),
     dict(IOS_DEV, osVersion="18.1.0.22B83")),
    ("IOS_CREATOR", "IOS_CREATOR", "22.33.101", "15", ios_ua("ytcreator", "22.33.101"), IOS_DEV),
    ("IOS_PRODUCER_0.147", "IOS_PRODUCER", "0.147.945", "92", ios_ua("youtubeproducer", "0.147.945"),
     IOS_DEV),
    ("IOS_PRODUCER_0.10", "IOS_PRODUCER", "0.10", "92", ios_ua("youtubeproducer", "0.10", "18_6_2"),
     dict(IOS_DEV, osVersion="18.6.2.22G100")),
    ("TVHTML5", "TVHTML5", "7.20260707.07.00", "7", UA_TV, {}),
    ("TV_DOWNGRADED", "TVHTML5", "5.20260707", "7", "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version", {}),
    ("TV_SAMSUNG", "TVHTML5", "5.20260707", "7",
     "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 "
     "TV Safari/538.1",
     dict(osName="Tizen", osVersion="2.4.0", deviceMake="Samsung", deviceModel="UKS9800")),
    ("TVHTML5_SIMPLY", "TVHTML5_SIMPLY", "1.0", "75", UA_TV, {}),
    ("TV_SIMPLY_EMBEDDED", "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85", UA_TV, {"_embed": True}),
    ("TVAPPLE", "TVAPPLE", "1.0", None,
     "com.google.ios.youtube/1.0 (AppleTV11,1; U; CPU tvOS 18_1 like Mac OS X;)",
     dict(osName="tvOS", osVersion="18.1", deviceMake="Apple", deviceModel="AppleTV11,1")),
    ("WEB", "WEB", "2.20260708.00.00", "1", UA_WEB, {}),
    ("WEB_SAFARI", "WEB", "2.20260708.00.00", "1", UA_SAFARI, {}),
    ("MWEB", "MWEB", "2.20260708.05.00", "2",
     "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) "
     "Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)", {}),
    ("WEB_EMBEDDED", "WEB_EMBEDDED_PLAYER", "2.20260708.00.00", "56", UA_SAFARI, {"_embed": True}),
    ("WEB_REMIX", "WEB_REMIX", "1.20260707.12.00", "67", UA_WEB, {"_host": "music.youtube.com"}),
    ("WEB_CREATOR", "WEB_CREATOR", "1.20260708.06.00", "62", UA_WEB, {}),
    ("WEB_KIDS", "WEB_KIDS", "2.20260205.00.00", "76", UA_WEB, {}),
    ("MEDIA_CONNECT", "MEDIA_CONNECT_FRONTEND", "0.1", "95", "Mozilla/5.0", {}),
]

HOSTS = {"www": "www.youtube.com", "music": "music.youtube.com", "googleapis": "youtubei.googleapis.com"}


def identity(label):
    for row in IDENTITIES:
        if row[0] == label:
            return row
    raise SystemExit(f"unknown identity {label}")


def player(row, video_id, visitor, host=None, body_extra=None, ctx_extra=None):
    """One player request. Returns (http status, parsed json or {'_raw': ...})."""
    label, name, version, cid, ua, extra = row
    extra = dict(extra)
    embed = extra.pop("_embed", False)
    pinned = extra.pop("_host", None)
    host = host or pinned or "www.youtube.com"
    client = dict(clientName=name, clientVersion=version, hl="en", gl="US", **extra)
    if visitor:
        client["visitorData"] = visitor
    if ctx_extra:
        client.update(ctx_extra)
    context = dict(client=client)
    if embed:
        context.update(EMBED)
    body = dict(context=context, videoId=video_id, contentCheckOk=True, racyCheckOk=True)
    if body_extra:
        body.update(body_extra)
    headers = {"User-Agent": ua, "Content-Type": "application/json",
               "X-YouTube-Client-Version": version}
    if cid:
        headers["X-YouTube-Client-Name"] = cid
    if host != "youtubei.googleapis.com":
        headers["Origin"] = f"https://{host}"
    if visitor:
        headers["X-Goog-Visitor-Id"] = visitor
    status, _, raw = probe.http(f"https://{host}/youtubei/v1/player?prettyPrint=false",
                                data=json.dumps(body).encode(), headers=headers)
    try:
        return status, json.loads(raw)
    except Exception:
        return status, {"_raw": raw[:300].decode("utf-8", "replace")}


def url_flags(url):
    q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
    flags = []
    for k in ("n", "pot", "sabr", "c", "source", "ratebypass"):
        if k in q:
            flags.append(f"{k}={q[k][0][:12]}" if k in ("c", "source", "ratebypass") else k)
    return flags


def summarise(status, resp):
    ps = resp.get("playabilityStatus", {})
    sd = resp.get("streamingData", {})
    adaptive = sd.get("adaptiveFormats", [])
    muxed = sd.get("formats", [])
    audio = [f for f in adaptive if f.get("mimeType", "").startswith("audio/")]

    def kind(f):
        return "url" if "url" in f else ("cipher" if ("signatureCipher" in f or "cipher" in f) else "none")

    s = dict(http=status, playability=ps.get("status"), reason=ps.get("reason"),
             error=(resp.get("error") or {}).get("message") or resp.get("_raw"),
             audio=[dict(itag=f.get("itag"), mime=f.get("mimeType", "").split(";")[0],
                         codec=(re.findall(r'codecs="([^"]+)"', f.get("mimeType", "")) or [""])[0],
                         bitrate=f.get("bitrate"), size=f.get("contentLength"), kind=kind(f),
                         loudnessDb=f.get("loudnessDb"),
                         flags=url_flags(f["url"]) if "url" in f else []) for f in audio],
             muxed=[dict(itag=f.get("itag"), kind=kind(f), size=f.get("contentLength"),
                         flags=url_flags(f["url"]) if "url" in f else []) for f in muxed],
             video_adaptive=len(adaptive) - len(audio),
             hls=bool(sd.get("hlsManifestUrl")), dash=bool(sd.get("dashManifestUrl")),
             sabr=bool(sd.get("serverAbrStreamingUrl")), expires=sd.get("expiresInSeconds"),
             loudness=(resp.get("playerConfig", {}).get("audioConfig", {}) or {}).get("loudnessDb"))
    return s


def headtail(url, ua, size):
    """Return (status of first 64 KiB, status of last 64 KiB)."""
    a = probe.http(url, headers={"User-Agent": ua, "Range": "bytes=0-65535"}, timeout=30)[0]
    time.sleep(0.5)
    if not size:
        return a, None
    size = int(size)
    b = probe.http(url, headers={"User-Agent": ua, "Range": f"bytes={size - 65536}-{size - 1}"},
                   timeout=30)[0]
    return a, b


def best_direct(resp):
    sd = resp.get("streamingData", {})
    audio = [f for f in sd.get("adaptiveFormats", [])
             if f.get("mimeType", "").startswith("audio/") and "url" in f]
    if audio:
        return max(audio, key=lambda f: f.get("bitrate", 0))
    muxed = [f for f in sd.get("formats", []) if "url" in f]
    return muxed[0] if muxed else None


def print_summary(label, s, fetch=None):
    print(f"\n== {label}  http={s['http']} playability={s['playability']} reason={s['reason']!r}")
    if s["error"]:
        print(f"   error: {str(s['error'])[:160]}")
    kinds = {}
    for f in s["audio"]:
        kinds[f["kind"]] = kinds.get(f["kind"], 0) + 1
    print(f"   audio={len(s['audio'])} {kinds or ''} video={s['video_adaptive']} "
          f"muxed={[(m['itag'], m['kind']) for m in s['muxed']]} hls={s['hls']} dash={s['dash']} "
          f"sabr={s['sabr']} expires={s['expires']} loudnessDb={s['loudness']}")
    for f in s["audio"]:
        print(f"     itag={f['itag']} {f['mime']} {f['codec']} br={f['bitrate']} size={f['size']} "
              f"-> {f['kind']} {','.join(f['flags'])}")
    for m in s["muxed"]:
        if m["kind"] == "url":
            print(f"     muxed itag={m['itag']} size={m['size']} -> url {','.join(m['flags'])}")
    if fetch:
        print(f"   fetch itag={fetch[0]}: head={fetch[1]} tail={fetch[2]}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("--only")
    ap.add_argument("--host", choices=HOSTS, default=None)
    ap.add_argument("--fetch", action="store_true")
    ap.add_argument("--json")
    a = ap.parse_args()
    rows = [identity(x) for x in a.only.split(",")] if a.only else IDENTITIES
    visitor = probe.visitor_data()
    host = HOSTS[a.host] if a.host else None
    print(f"video={a.video} visitorData={'yes' if visitor else 'NO'} host={host or 'default'}")
    out = {}
    for row in rows:
        status, resp = player(row, a.video, visitor, host=host)
        s = summarise(status, resp)
        fetch = None
        if a.fetch:
            f = best_direct(resp)
            if f:
                time.sleep(0.5)
                h, t = headtail(f["url"], row[4], f.get("contentLength"))
                fetch = (f.get("itag"), h, t)
                s["fetch"] = fetch
        print_summary(row[0], s, fetch)
        out[row[0]] = s
        time.sleep(1.5)
    if a.json:
        with open(a.json, "w") as fh:
            json.dump(out, fh, indent=1)


if __name__ == "__main__":
    sys.exit(main())
