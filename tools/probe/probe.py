#!/usr/bin/env python3
"""Probe which InnerTube client identities currently return playable audio for a video.

Usage: python3 tools/probe/probe.py [videoId]
Prints one block per client: playability, audio formats, and whether the first
bytes of the best audio URL can actually be fetched.
"""
import json
import re
import sys
import urllib.error
import urllib.request

VIDEO_ID = sys.argv[1] if len(sys.argv) > 1 else "dQw4w9WgXcQ"
UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
UA_TV = ("Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold "
         "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)")

CLIENTS = [
    dict(name="ANDROID_VR", version="1.65.10", id="28",
         ua="com.google.android.apps.youtube.vr.oculus/1.65.10 "
            "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
         extra=dict(osName="Android", osVersion="12L", deviceMake="Oculus",
                    deviceModel="Quest 3", androidSdkVersion="32")),
    dict(name="VISIONOS", version="1.02", id="101",
         ua="Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 "
            "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
         extra=dict(osName="visionOS", osVersion="26.5.23O471", deviceMake="Apple",
                    deviceModel="RealityDevice17,1")),
    dict(name="IOS", version="21.26.4", id="5",
         ua="com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
         extra=dict(osName="iPhone", osVersion="18.3.2.22D82", deviceMake="Apple",
                    deviceModel="iPhone16,2")),
    dict(name="ANDROID_MUSIC", version="5.34.51", id="21",
         ua="com.google.android.apps.youtube.music/5.34.51 (Linux; U; Android 11) gzip",
         extra=dict(osName="Android", osVersion="11", androidSdkVersion="30")),
    dict(name="TVHTML5", version="7.20260707.07.00", id="7", ua=UA_TV, extra={}),
    dict(name="TVHTML5_SIMPLY", version="1.0", id="75", ua=UA_TV, extra={}),
    dict(name="WEB_REMIX", version="1.20260707.12.00", id="67", ua=UA_WEB, extra={},
         host="music.youtube.com"),
    dict(name="WEB", version="2.20260708.00.00", id="1", ua=UA_WEB, extra={}),
    dict(name="MWEB", version="2.20260708.05.00", id="2",
         ua="Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 "
            "(KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1", extra={}),
]


def http(url, data=None, headers=None, timeout=20):
    req = urllib.request.Request(url, data=data, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()
    except Exception as e:  # network errors
        return 0, {}, repr(e).encode()


def visitor_data():
    status, _, body = http("https://www.youtube.com/sw.js_data",
                           headers={"User-Agent": UA_WEB, "Accept-Language": "en-US"})
    text = body.decode("utf-8", "replace")
    m = re.search(r'"(Cg[A-Za-z0-9_%-]{20,})"', text)
    return m.group(1) if m else None


def player(client, visitor):
    host = client.get("host", "www.youtube.com")
    ctx = dict(clientName=client["name"], clientVersion=client["version"],
               hl="en", gl="US", **client["extra"])
    if visitor:
        ctx["visitorData"] = visitor
    body = dict(context=dict(client=ctx), videoId=VIDEO_ID,
                contentCheckOk=True, racyCheckOk=True)
    headers = {
        "User-Agent": client["ua"],
        "Content-Type": "application/json",
        "X-YouTube-Client-Name": client["id"],
        "X-YouTube-Client-Version": client["version"],
        "Origin": f"https://{host}",
    }
    if visitor:
        headers["X-Goog-Visitor-Id"] = visitor
    status, _, raw = http(f"https://{host}/youtubei/v1/player?prettyPrint=false",
                          data=json.dumps(body).encode(), headers=headers)
    try:
        return status, json.loads(raw)
    except Exception:
        return status, {"_raw": raw[:200].decode("utf-8", "replace")}


def main():
    visitor = visitor_data()
    print(f"video={VIDEO_ID} visitorData={'yes' if visitor else 'NO'}")
    for c in CLIENTS:
        status, resp = player(c, visitor)
        ps = resp.get("playabilityStatus", {})
        sd = resp.get("streamingData", {})
        fmts = sd.get("adaptiveFormats", [])
        audio = [f for f in fmts if f.get("mimeType", "").startswith("audio/")]
        print(f"\n== {c['name']} {c['version']}  http={status}")
        print(f"   playability={ps.get('status')} reason={ps.get('reason')!r}")
        print(f"   formats: muxed={len(sd.get('formats', []))} adaptive={len(fmts)} "
              f"audio={len(audio)} sabrUrl={'yes' if sd.get('serverAbrStreamingUrl') else 'no'} "
              f"hls={'yes' if sd.get('hlsManifestUrl') else 'no'} "
              f"expires={sd.get('expiresInSeconds')}")
        for f in sorted(audio, key=lambda f: -f.get("bitrate", 0)):
            kind = "url" if "url" in f else ("cipher" if "signatureCipher" in f else "none")
            print(f"     itag={f.get('itag')} {f.get('mimeType')} "
                  f"bitrate={f.get('bitrate')} quality={f.get('audioQuality')} "
                  f"size={f.get('contentLength')} drm={'yes' if f.get('drmFamilies') else 'no'} "
                  f"-> {kind}")
        direct = [f for f in audio if "url" in f]
        if direct:
            best = max(direct, key=lambda f: f.get("bitrate", 0))
            url = best["url"]
            flags = ",".join(k for k in ("pot=", "&n=", "sabr=1") if k in url) or "-"
            s, h, b = http(url, headers={"User-Agent": c["ua"], "Range": "bytes=0-65535"})
            print(f"   fetch itag={best.get('itag')}: http={s} bytes={len(b)} "
                  f"type={h.get('Content-Type')} urlflags={flags}")


if __name__ == "__main__":
    main()
