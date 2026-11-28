#!/usr/bin/env python3
"""Print the anonymous "radio" queue YouTube Music builds for a song.

Usage: python3 tools/probe/next.py <videoId> [--pages N] [--video-only] [--hl en --gl US]
                                   [--save DIR] [--fixture PATH]

Calls music.youtube.com/youtubei/v1/next with the WEB_REMIX client and playlistId
RDAMVM<videoId>, prints one line per queue item, then follows up to N continuation
pages (default 0). --video-only sends no playlist id, which returns just the seed plus
an automix pointer. --save writes each raw response to DIR/next_<videoId>_pN.json (use
tools/probe/out/, which git ignores). --fixture PATH writes each response trimmed for the offline
tests, named as browse.py names them (page 0 to PATH, later pages with "_continuation" or
"_continuationN" before ".json").
No cookies; the only identifier sent is a fresh anonymous visitor id.
"""
import argparse
import json
import os
import re
import urllib.error
import urllib.request

from browse import fixture_path, trim

UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
CLIENT_NAME = "WEB_REMIX"
CLIENT_VERSION = "1.20260707.12.00"
CLIENT_ID = "67"
HOST = "music.youtube.com"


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


def call_next(body, visitor, hl, gl):
    ctx = dict(clientName=CLIENT_NAME, clientVersion=CLIENT_VERSION, hl=hl, gl=gl)
    headers = {
        "User-Agent": UA_WEB,
        "Content-Type": "application/json",
        "X-YouTube-Client-Name": CLIENT_ID,
        "X-YouTube-Client-Version": CLIENT_VERSION,
        "Origin": f"https://{HOST}",
    }
    if visitor:
        ctx["visitorData"] = visitor
        headers["X-Goog-Visitor-Id"] = visitor
    payload = dict(context=dict(client=ctx), **body)
    status, raw = http(f"https://{HOST}/youtubei/v1/next?prettyPrint=false",
                       data=json.dumps(payload).encode(), headers=headers)
    try:
        return status, raw, json.loads(raw)
    except Exception:
        return status, raw, {"_raw": raw[:300].decode("utf-8", "replace")}


def text(obj):
    return "".join(r.get("text", "") for r in (obj or {}).get("runs", []))


def page_type(run):
    return (run.get("navigationEndpoint", {}).get("browseEndpoint", {})
            .get("browseEndpointContextSupportedConfigs", {})
            .get("browseEndpointContextMusicConfig", {}).get("pageType"))


def split_byline(runs):
    """longBylineText runs -> list of segments separated by ' • ' runs."""
    segs, cur = [], []
    for r in runs:
        if r.get("text") == " • ":
            segs.append(cur)
            cur = []
        else:
            cur.append(r)
    segs.append(cur)
    return segs


def watch_next_tabs(resp):
    return (resp.get("contents", {}).get("singleColumnMusicWatchNextResultsRenderer", {})
            .get("tabbedRenderer", {}).get("watchNextTabbedResultsRenderer", {}).get("tabs", []))


def queue_panel(resp):
    """First page: tabs[0]...playlistPanelRenderer. Continuation: continuationContents."""
    if "continuationContents" in resp:
        return resp["continuationContents"].get("playlistPanelContinuation")
    tabs = watch_next_tabs(resp)
    if not tabs:
        return None
    mq = tabs[0].get("tabRenderer", {}).get("content", {}).get("musicQueueRenderer", {})
    return mq.get("content", {}).get("playlistPanelRenderer")


def describe_item(entry):
    if "playlistPanelVideoWrapperRenderer" in entry:
        entry = entry["playlistPanelVideoWrapperRenderer"]["primaryRenderer"]
    if "automixPreviewVideoRenderer" in entry:
        ep = (entry["automixPreviewVideoRenderer"].get("content", {})
              .get("automixPlaylistVideoRenderer", {}).get("navigationEndpoint", {})
              .get("watchPlaylistEndpoint", {}))
        return f"  [automix] playlistId={ep.get('playlistId')} params={ep.get('params')}"
    if "playlistPanelVideoRenderer" not in entry:
        return f"  [unknown renderer: {', '.join(entry.keys())}]"
    it = entry["playlistPanelVideoRenderer"]
    we = it.get("navigationEndpoint", {}).get("watchEndpoint", {})
    mvt = (we.get("watchEndpointMusicSupportedConfigs", {}).get("watchEndpointMusicConfig", {})
           .get("musicVideoType", "?").replace("MUSIC_VIDEO_TYPE_", ""))
    segs = split_byline(it.get("longBylineText", {}).get("runs", []))
    artists = "".join(r["text"] for r in segs[0]).strip()
    album = next((r["text"] for s in segs[1:] for r in s
                  if page_type(r) == "MUSIC_PAGE_TYPE_ALBUM"), "")
    thumbs = it.get("thumbnail", {}).get("thumbnails", [])
    biggest = max(thumbs, key=lambda t: t.get("width", 0)) if thumbs else {}
    flags = []
    if it.get("selected"):
        flags.append("seed")
    if "unplayableText" in it:
        flags.append("UNPLAYABLE")
    return (f"  {we.get('index', '?'):>4} {it.get('videoId')} {mvt:<15} "
            f"{text(it.get('lengthText')):>6}  {text(it.get('title'))} | {artists}"
            f"{' | ' + album if album else ''}"
            f"  [thumb {biggest.get('width')}x{biggest.get('height')}]"
            f"{' ' + ','.join(flags) if flags else ''}")


def continuation_token(panel):
    for c in panel.get("continuations", []) or []:
        for v in c.values():
            if "continuation" in v:
                return list(c.keys())[0], v["continuation"]
    return None, None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video_id")
    ap.add_argument("--pages", type=int, default=0, help="continuation pages to follow")
    ap.add_argument("--video-only", action="store_true", help="send no playlistId")
    ap.add_argument("--hl", default="en")
    ap.add_argument("--gl", default="US")
    ap.add_argument("--save", metavar="DIR", help="write raw responses here")
    ap.add_argument("--fixture", metavar="PATH", help="write trimmed responses for tests")
    args = ap.parse_args()

    visitor = visitor_data()
    body = dict(videoId=args.video_id)
    if not args.video_only:
        body["playlistId"] = "RDAMVM" + args.video_id
    print(f"video={args.video_id} visitorData={'yes' if visitor else 'NO'} body={sorted(body)}")

    seen = set()
    page = 0
    while True:
        status, raw, resp = call_next(body, visitor, args.hl, args.gl)
        if args.save:
            os.makedirs(args.save, exist_ok=True)
            with open(os.path.join(args.save, f"next_{args.video_id}_p{page}.json"), "wb") as f:
                f.write(raw)
        if args.fixture and status == 200:
            path = fixture_path(args.fixture, page)
            os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                json.dump(trim(resp), f, ensure_ascii=False, separators=(",", ":"))
            print(f"(fixture written: {path}, {os.path.getsize(path)} bytes; raw {len(raw)} bytes)")
        if status != 200:
            print(f"page {page}: http={status} {json.dumps(resp)[:300]}")
            return
        if page == 0:
            for tab in watch_next_tabs(resp):
                tr = tab.get("tabRenderer", {})
                bid = tr.get("endpoint", {}).get("browseEndpoint", {}).get("browseId")
                if bid:
                    note = " (unselectable)" if tr.get("unselectable") else ""
                    print(f"tab {tr.get('title')!r}: browseId={bid}{note}")
        panel = queue_panel(resp)
        if panel is None:
            print(f"page {page}: no queue panel; top-level keys={list(resp)}")
            return
        entries = panel.get("contents", [])
        ids = [e.get("playlistPanelVideoRenderer", {}).get("videoId") for e in entries]
        repeats = sum(1 for i in ids if i and i in seen)
        seen.update(i for i in ids if i)
        kind, token = continuation_token(panel)
        print(f"\n== page {page}: http={status} items={len(entries)} repeats={repeats} "
              f"playlistId={panel.get('playlistId')} isInfinite={panel.get('isInfinite')} "
              f"continuation={kind or 'none'}")
        for e in entries:
            print(describe_item(e))
        if not token or page >= args.pages:
            break
        page += 1
        body = dict(continuation=token)
    print(f"\ntotal unique items: {len(seen)}")


if __name__ == "__main__":
    main()
