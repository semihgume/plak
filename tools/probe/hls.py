#!/usr/bin/env python3
"""Inspect the HLS manifest an identity returns and, optionally, assemble one audio rendition.

Usage:
  python3 tools/probe/hls.py --client LABEL [--show] [--download ITAG] [--out FILE] [--other-ua]
                             <videoId>

LABEL is an identity label from clients.py (e.g. VISIONOS_1.02, IOS_PRODUCER_0.147, IOS).
Prints the master playlist's audio renditions (EXT-X-MEDIA TYPE=AUDIO) and variant streams,
including their itags, codecs and bandwidths, and what the URLs carry (n, pot, expire, ip).
--show       print the first lines of the master playlist and of one audio media playlist
--download   fetch the media playlist whose URL contains /itag/ITAG/, download every segment in
             order (0.2 s apart), report failures, and write the joined file to --out
             (default: the scratch file hls_<videoId>_<itag>.bin in the current directory)
--other-ua   send a different User-Agent for the media playlist and segments
Check the result with: ffprobe -hide_banner <file>
"""
import argparse
import re
import time
import urllib.parse

import clients
import probe


def attrs(line):
    return dict(re.findall(r'([A-Z0-9-]+)=("[^"]*"|[^,]*)', line.split(":", 1)[1]))


def url_info(url):
    path = urllib.parse.urlparse(url).path
    parts = path.split("/")
    kv = {parts[i]: parts[i + 1] for i in range(len(parts) - 1) if parts[i] in
          ("itag", "expire", "n", "pot", "ip", "c", "playlist_type", "source", "sgoap", "sgovp")}
    q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
    kv.update({k: v[0][:16] for k, v in q.items()
               if k in ("itag", "expire", "n", "pot", "ip", "c", "playlist_type")})
    if "ip" in kv:
        kv["ip"] = "<bound>"  # never print the caller's address
    return kv


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("--client", required=True)
    ap.add_argument("--show", action="store_true")
    ap.add_argument("--download", type=int)
    ap.add_argument("--out")
    ap.add_argument("--other-ua", action="store_true")
    a = ap.parse_args()
    row = clients.identity(a.client)
    ua = row[4]
    visitor = probe.visitor_data()
    status, resp = clients.player(row, a.video, visitor)
    sd = resp.get("streamingData", {})
    ps = resp.get("playabilityStatus", {})
    print(f"== {a.client} {a.video}: http={status} playability={ps.get('status')} "
          f"hls={'yes' if sd.get('hlsManifestUrl') else 'no'} "
          f"loudnessDb={resp.get('playerConfig', {}).get('audioConfig', {}).get('loudnessDb')}")
    master_url = sd.get("hlsManifestUrl")
    if not master_url:
        return
    print(f"   master url info: {url_info(master_url)}")
    time.sleep(1)
    s, h, body = probe.http(master_url, headers={"User-Agent": ua})
    text = body.decode("utf-8", "replace")
    print(f"   master http={s} bytes={len(body)} type={h.get('Content-Type')}")
    lines = text.splitlines()
    if a.show:
        print("\n".join("     " + l[:200] for l in lines[:25]))
    audio, variants = [], []
    for i, l in enumerate(lines):
        if l.startswith("#EXT-X-MEDIA:") and "TYPE=AUDIO" in l:
            at = attrs(l)
            uri = at.get("URI", "").strip('"')
            audio.append((at, uri))
        elif l.startswith("#EXT-X-STREAM-INF:"):
            variants.append((attrs(l), lines[i + 1] if i + 1 < len(lines) else ""))
    print(f"   audio renditions: {len(audio)}  variant streams: {len(variants)}")
    for at, uri in audio:
        print(f"     AUDIO group={at.get('GROUP-ID')} name={at.get('NAME')} default={at.get('DEFAULT')} "
              f"-> {url_info(uri)}")
    for at, uri in variants[:40]:
        print(f"     VARIANT bw={at.get('BANDWIDTH')} codecs={at.get('CODECS')} res={at.get('RESOLUTION')} "
              f"audio={at.get('AUDIO')} itag={url_info(uri).get('itag')}")
    if not a.download:
        return
    target = next((uri for _, uri in audio if f"/itag/{a.download}/" in uri), None) or \
        next((uri for _, uri in variants if f"/itag/{a.download}/" in uri), None)
    if not target:
        print(f"   no playlist with itag {a.download}")
        return
    seg_ua = "okhttp/4.12.0" if a.other_ua else ua
    time.sleep(1)
    s, h, body = probe.http(target, headers={"User-Agent": seg_ua})
    mtext = body.decode("utf-8", "replace")
    mlines = mtext.splitlines()
    if a.show:
        print("\n".join("     " + l[:200] for l in mlines[:15]))
    segs = [l for l in mlines if l and not l.startswith("#")]
    durs = [float(x) for x in re.findall(r"#EXTINF:([\d.]+)", mtext)]
    init = re.search(r'#EXT-X-MAP:URI="([^"]+)"', mtext)
    print(f"   media playlist http={s} segments={len(segs)} total={sum(durs):.1f}s "
          f"endlist={'#EXT-X-ENDLIST' in mtext} init={'yes' if init else 'no'} "
          f"first seg info={url_info(segs[0]) if segs else None}")
    base = target
    out = bytearray()
    urls = ([init.group(1)] if init else []) + segs
    t = time.time()
    for i, u in enumerate(urls):
        u = urllib.parse.urljoin(base, u)
        s, h, b = probe.http(u, headers={"User-Agent": seg_ua}, timeout=60)
        if s != 200 or not b:
            print(f"   segment {i}/{len(urls)} FAILED: http={s} body={b[:80]!r}")
            break
        out += b
        time.sleep(0.2)
    else:
        print(f"   all {len(urls)} pieces OK: {len(out)} bytes in {time.time() - t:.1f}s")
    path = a.out or f"hls_{a.video}_{a.download}.bin"
    with open(path, "wb") as fh:
        fh.write(out)
    print(f"   wrote {path}")


if __name__ == "__main__":
    main()
