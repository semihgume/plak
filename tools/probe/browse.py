#!/usr/bin/env python3
"""Probe the YouTube Music discovery endpoints anonymously and summarise what comes back.

Usage:
  python3 tools/probe/browse.py search <query> [--filter F] [--pages N]
  python3 tools/probe/browse.py suggest <text>
  python3 tools/probe/browse.py album <MPREb_…>
  python3 tools/probe/browse.py artist <UC…>
  python3 tools/probe/browse.py playlist <VL…|PL…|RDCLAK…|OLAK…> [--pages N]
  python3 tools/probe/browse.py home [--pages N]
  python3 tools/probe/browse.py charts [--country CC]
  python3 tools/probe/browse.py browse <browseId> [--params P] [--pages N]

Discovery pages go through `browse`: FEmusic_moods_and_genres (index of category buttons),
FEmusic_moods_and_genres_category --params P (one category), FEmusic_new_releases,
FEmusic_new_releases_albums, FEmusic_new_releases_videos. `charts` is FEmusic_charts; with
--country it sends {"formData": {"selectedValues": [CC]}} (ISO code, ZZ = global), which is what
the page's own country menu submits. Without it the service picks the country itself.

Filters (search): songs, videos, albums, artists, community, featured, all (no params).

Common options (after the sub-command):
  --hl en --gl US     interface language and region sent in the client context
  --no-visitor        send no visitor id at all
  --save DIR          write each raw response to DIR/<kind>_<id>_pN.json (use tools/probe/out/,
                      which git ignores)
  --fixture PATH      write each response trimmed for the offline tests: page 0 to PATH,
                      page 1 to PATH with "_continuation" before ".json", page N>1 with
                      "_continuationN". Trimming drops responseContext, trackingParams,
                      clickTrackingParams, accessibility labels, menus, frameworkUpdates and
                      play-button styling (see TRIM_KEYS). `charts` keeps frameworkUpdates
                      (without its timestamp): the country codes are only there.

All requests go to music.youtube.com/youtubei/v1/{search,music/get_search_suggestions,browse}
with the WEB_REMIX client. No cookies; the only identifier sent is a fresh anonymous visitor
id from sw.js_data (none with --no-visitor). Continuations are sent as {"continuation": token}
in the body.
"""
import argparse
import json
import os
import re
import urllib.error
import urllib.request

UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
CLIENT_NAME = "WEB_REMIX"
CLIENT_VERSION = "1.20260707.12.00"
CLIENT_ID = "67"
HOST = "music.youtube.com"

# `params` of the search filter chips, as the chips themselves carried them on 2026-11-21.
SEARCH_FILTERS = {
    "songs": "EgWKAQIIAWoMEA4QChADEAQQCRAF",
    "videos": "EgWKAQIQAWoMEA4QChADEAQQCRAF",
    "albums": "EgWKAQIYAWoMEA4QChADEAQQCRAF",
    "artists": "EgWKAQIgAWoMEA4QChADEAQQCRAF",
    "community": "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU%3D",
    "featured": "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU%3D",
    "all": None,
}

# Keys removed from fixtures: per-request tracking values, UI-only noise and anything that
# could tie the file to the request that produced it.
TRIM_KEYS = {"responseContext", "trackingParams", "clickTrackingParams", "accessibility",
             "accessibilityData", "menu", "frameworkUpdates", "loggingContext",
             "loggingDirectives", "multiSelectCheckbox",
             # Styling of the play button overlay; its playNavigationEndpoint is kept.
             "iconColor", "backgroundColor", "activeBackgroundColor", "loadingIndicatorColor",
             "iconLoadingColor", "activeScaleFactor", "rippleTarget", "accessibilityPlayData",
             "accessibilityPauseData", "playIcon", "pauseIcon", "playingIcon", "buttonSize",
             "verticalGradient"}


# --------------------------------------------------------------------------- transport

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


def call(endpoint, body, visitor, hl, gl):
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
    status, raw = http(f"https://{HOST}/youtubei/v1/{endpoint}?prettyPrint=false",
                       data=json.dumps(payload).encode(), headers=headers)
    try:
        return status, raw, json.loads(raw)
    except Exception:
        return status, raw, {"_raw": raw[:300].decode("utf-8", "replace")}


def trim(node, keep=frozenset()):
    """Drops TRIM_KEYS except those in [keep]; a kept frameworkUpdates loses its timestamp."""
    if isinstance(node, dict):
        out = {}
        for k, v in node.items():
            if k in TRIM_KEYS and k not in keep:
                continue
            if k == "frameworkUpdates" and isinstance(v, dict):
                v = {**v, "entityBatchUpdate": {a: b for a, b in v.get("entityBatchUpdate", {}).items()
                                                if a != "timestamp"}}
            out[k] = trim(v, keep)
        return out
    if isinstance(node, list):
        return [trim(x, keep) for x in node]
    return node


def fixture_path(base, page):
    if page == 0:
        return base
    stem, ext = os.path.splitext(base)
    return f"{stem}_continuation{'' if page == 1 else page}{ext}"


# --------------------------------------------------------------------------- JSON helpers

def get(node, *path):
    for p in path:
        if isinstance(node, dict):
            node = node.get(p)
        elif isinstance(node, list) and isinstance(p, int) and -len(node) <= p < len(node):
            node = node[p]
        else:
            return None
    return node


def text(obj):
    return "".join(r.get("text", "") for r in (obj or {}).get("runs", []))


def first_key(d):
    """First key of a one-renderer wrapper, ignoring the tracking value some wrappers carry."""
    if not isinstance(d, dict):
        return None
    return next((k for k in d if k != "clickTrackingParams"), None)


def endpoint_desc(ne):
    """browse:VLPL…(PLAYLIST) / watch:videoId,playlistId / watchPlaylist:playlistId."""
    if not ne:
        return "-"
    for k, v in ne.items():
        if k == "clickTrackingParams" or not isinstance(v, dict):
            continue
        parts = [f"{a}={v[a]}" for a in ("browseId", "videoId", "playlistId", "params") if a in v]
        pt = get(v, "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType")
        mvt = get(v, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType")
        tail = (pt or mvt or "").replace("MUSIC_PAGE_TYPE_", "").replace("MUSIC_VIDEO_TYPE_", "")
        return f"{k.replace('Endpoint', '')}:{','.join(parts)}{' ' + tail if tail else ''}"
    return "-"


def runs_desc(obj):
    """Runs joined, with the browse id (or videoId) of linked runs in brackets."""
    out = []
    for r in (obj or {}).get("runs", []):
        ne = r.get("navigationEndpoint", {})
        if "browseEndpoint" in ne:
            out.append(f"{r.get('text', '')}[{ne['browseEndpoint'].get('browseId')}]")
        elif "watchEndpoint" in ne:
            out.append(f"{r.get('text', '')}[v:{ne['watchEndpoint'].get('videoId')}]")
        else:
            out.append(r.get("text", ""))
    return "".join(out)


def badges(r):
    out = []
    for key in ("badges", "subtitleBadges", "subtitleBadge"):
        for b in r.get(key) or []:
            out.append(get(b, "musicInlineBadgeRenderer", "icon", "iconType") or first_key(b))
    return out


def thumb_sizes(thumbnail_holder):
    ts = get(thumbnail_holder, "musicThumbnailRenderer", "thumbnail", "thumbnails") or []
    return ",".join(f"{t.get('width')}x{t.get('height')}" for t in ts)


# --------------------------------------------------------------------------- item summaries

def describe_list_item(r):
    """One musicResponsiveListItemRenderer."""
    cols = [runs_desc(get(c, "musicResponsiveListItemFlexColumnRenderer", "text"))
            for c in r.get("flexColumns", [])]
    fixed = [text(get(c, "musicResponsiveListItemFixedColumnRenderer", "text"))
             for c in r.get("fixedColumns", [])]
    play = get(r, "overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer",
               "playNavigationEndpoint")
    flags = badges(r)
    if r.get("musicItemRendererDisplayPolicy"):
        flags.append(r["musicItemRendererDisplayPolicy"].replace("MUSIC_ITEM_RENDERER_DISPLAY_POLICY_", ""))
    idx = text(r.get("index")) or text(get(r, "customIndexColumn", "musicCustomIndexColumnRenderer", "text"))
    return (f"  {idx + '. ' if idx else ''}{' | '.join(c for c in cols if c)}"
            f"{' | ' + ','.join(fixed) if any(fixed) else ''}"
            f"\n      videoId={get(r, 'playlistItemData', 'videoId')} nav={endpoint_desc(r.get('navigationEndpoint'))}"
            f" play={endpoint_desc(play)} thumbs=[{thumb_sizes(r.get('thumbnail'))}]"
            f"{' flags=' + ','.join(flags) if flags else ''}")


def describe_two_row(r):
    aspect = (r.get("aspectRatio") or "").replace("MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_", "")
    flags = badges(r)
    return (f"  {runs_desc(r.get('title'))} | {runs_desc(r.get('subtitle'))}"
            f"\n      nav={endpoint_desc(r.get('navigationEndpoint'))} thumbs=[{thumb_sizes(r.get('thumbnailRenderer'))}]"
            f" {aspect}{' flags=' + ','.join(flags) if flags else ''}")


def describe_item(entry):
    k = first_key(entry)
    v = entry[k]
    if k == "musicResponsiveListItemRenderer":
        return describe_list_item(v)
    if k == "musicTwoRowItemRenderer":
        return describe_two_row(v)
    if k == "musicMultiRowListItemRenderer":
        return f"  [multiRow] {runs_desc(v.get('title'))} | {runs_desc(v.get('subtitle'))}"
    if k == "musicNavigationButtonRenderer":
        colour = get(v, "solid", "leftStripeColor")
        return (f"  [button] {text(v.get('buttonText'))!r}"
                f"{' colour=#%08X' % colour if isinstance(colour, int) else ''}"
                f" -> {endpoint_desc(v.get('clickCommand'))}")
    if k == "continuationItemRenderer":
        return "  [continuationItemRenderer]"
    return f"  [{k}]"


def describe_section(s, max_items):
    k = first_key(s)
    v = s[k]
    hdr = get(v, "header", "musicCarouselShelfBasicHeaderRenderer") or {}
    title = (text(v.get("title")) or text(hdr.get("title"))
             or text(get(v, "header", "gridHeaderRenderer", "title")))
    strap = text(hdr.get("strapline"))
    more = None
    if hdr.get("moreContentButton"):
        more = endpoint_desc(get(hdr, "moreContentButton", "buttonRenderer", "navigationEndpoint"))
    elif get(hdr, "title", "runs", 0, "navigationEndpoint"):
        more = endpoint_desc(get(hdr, "title", "runs", 0, "navigationEndpoint"))
    if v.get("bottomEndpoint"):
        more = endpoint_desc(v["bottomEndpoint"])
    items = v.get("contents") or v.get("items") or []
    items = items if isinstance(items, list) else []
    # Charts: an item-less musicShelfRenderer whose subheader is the country menu.
    menu = get(v, "subheaders", 0, "musicSideAlignedItemRenderer", "startItems", 0, "musicSortFilterButtonRenderer")
    if menu:
        options = get(menu, "menu", "musicMultiSelectMenuRenderer", "options") or []
        names = [text(get(o, "musicMultiSelectMenuItemRenderer", "title")) for o in options
                 if "musicMultiSelectMenuItemRenderer" in o]
        return (f"- {k} country menu: selected={text(menu.get('title'))!r} options={len(names)} "
                f"first={names[:4]}")
    lines = [f"- {k} {title!r}{' strapline=' + repr(strap) if strap else ''} items={len(items)}"
             f"{' more=' + more if more else ''}{' CONTINUATION' if v.get('continuations') else ''}"]
    for it in items[:max_items]:
        lines.append(describe_item(it))
    if len(items) > max_items:
        lines.append(f"  … {len(items) - max_items} more")
    return "\n".join(lines)


# --------------------------------------------------------------------------- page shapes

def section_list(resp):
    """Sections of a first browse/search page, in display order."""
    c = resp.get("contents", {})
    if "tabbedSearchResultsRenderer" in c:
        tab = get(c, "tabbedSearchResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        return tab or {}, tab.get("contents", []) if tab else []
    if "singleColumnBrowseResultsRenderer" in c:
        sl = get(c, "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content",
                 "sectionListRenderer") or {}
        return sl, sl.get("contents", [])
    if "twoColumnBrowseResultsRenderer" in c:
        tc = c["twoColumnBrowseResultsRenderer"]
        head = get(tc, "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents") or []
        sl = get(tc, "secondaryContents", "sectionListRenderer") or {}
        return sl, head + sl.get("contents", [])
    return {}, []


def continuation_items(resp):
    """Items and the next token of a continuation response, whatever its shape."""
    cc = resp.get("continuationContents")
    if cc:
        k = first_key(cc)
        v = cc[k]
        tok = get(v, "continuations", 0, "nextContinuationData", "continuation")
        return k, v.get("contents", []), tok
    for a in resp.get("onResponseReceivedActions", []):
        k = first_key(a)
        items = get(a, k, "continuationItems") or []
        tok = None
        if items and "continuationItemRenderer" in items[-1]:
            tok = get(items[-1], "continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token")
        return k, items, tok
    return None, [], None


def shelf_continuation(shelf):
    """Token of a shelf on a first page: old nextContinuationData or a trailing continuationItemRenderer."""
    tok = get(shelf, "continuations", 0, "nextContinuationData", "continuation")
    if tok:
        return tok
    items = shelf.get("contents") or []
    if items and "continuationItemRenderer" in items[-1]:
        return get(items[-1], "continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token")
    return None


def print_header(resp):
    h = resp.get("header", {})
    k = first_key(h)
    if k:
        v = h[k]
        print(f"header {k}: title={text(v.get('title'))!r}")
        if k == "musicImmersiveHeaderRenderer" or k == "musicVisualHeaderRenderer":
            print(f"  monthly={text(v.get('monthlyListenerCount'))!r} "
                  f"subscribers={text(get(v, 'subscriptionButton', 'subscribeButtonRenderer', 'longSubscriberCountText'))!r} "
                  f"channelId={get(v, 'subscriptionButton', 'subscribeButtonRenderer', 'channelId')}")
            print(f"  description={text(v.get('description'))[:80]!r}…")
            print(f"  thumbs=[{thumb_sizes(v.get('thumbnail'))}]")
            print(f"  shuffle={endpoint_desc(get(v, 'playButton', 'buttonRenderer', 'navigationEndpoint'))}")
            print(f"  radio={endpoint_desc(get(v, 'startRadioButton', 'buttonRenderer', 'navigationEndpoint'))}")
    # Album and playlist pages carry their header as the first section of the left column.
    _, sections = section_list(resp)
    for s in sections:
        if "musicResponsiveHeaderRenderer" in s:
            v = s["musicResponsiveHeaderRenderer"]
            print(f"header musicResponsiveHeaderRenderer: title={text(v.get('title'))!r}")
            print(f"  subtitle={runs_desc(v.get('subtitle'))!r}")
            print(f"  strapline={runs_desc(v.get('straplineTextOne'))!r}")
            print(f"  secondSubtitle={text(v.get('secondSubtitle'))!r}")
            print(f"  description={text(get(v, 'description', 'musicDescriptionShelfRenderer', 'description'))[:80]!r}")
            fp = get(v, "facepile", "avatarStackViewModel")
            if fp:
                print(f"  facepile={get(fp, 'text', 'content')!r} "
                      f"-> {endpoint_desc(get(fp, 'rendererContext', 'commandContext', 'onTap', 'innertubeCommand'))}")
            print(f"  thumbs=[{thumb_sizes(v.get('thumbnail'))}]")
            for b in v.get("buttons", []):
                if "musicPlayButtonRenderer" in b:
                    print(f"  play={endpoint_desc(get(b, 'musicPlayButtonRenderer', 'playNavigationEndpoint'))}")
            print(f"  badges={badges(v)}")
    mf = get(resp, "microformat", "microformatDataRenderer", "urlCanonical")
    if mf:
        print(f"microformat urlCanonical={mf}")


# --------------------------------------------------------------------------- commands

def run_pages(args, endpoint, body, kind, ident, first_token, max_items):
    """Issues the first request and up to args.pages continuations."""
    page = 0
    seen = set()
    while True:
        status, raw, resp = call(endpoint, body, args.visitor, args.hl, args.gl)
        if args.save:
            os.makedirs(args.save, exist_ok=True)
            safe = re.sub(r"[^A-Za-z0-9_-]", "_", ident)[:40]
            with open(os.path.join(args.save, f"{kind}_{safe}_p{page}.json"), "wb") as f:
                f.write(raw)
        if args.fixture and status == 200:
            path = fixture_path(args.fixture, page)
            os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                json.dump(trim(resp, getattr(args, "keep", frozenset())), f, ensure_ascii=False,
                          separators=(",", ":"))
            print(f"(fixture written: {path}, {os.path.getsize(path)} bytes; raw {len(raw)} bytes)")
        if status != 200:
            print(f"page {page}: http={status} {json.dumps(resp)[:300]}")
            return
        if page == 0:
            print(f"== page 0: http={status} bytes={len(raw)} top-level={list(resp)}")
            print_header(resp)
            sl, sections = section_list(resp)
            chips = get(sl, "header", "chipCloudRenderer", "chips") or []
            if chips:
                print("chips: " + ", ".join(
                    f"{text(get(c, 'chipCloudChipRenderer', 'text'))!r}"
                    f"{'*' if get(c, 'chipCloudChipRenderer', 'isSelected') else ''}"
                    f"->{endpoint_desc(get(c, 'chipCloudChipRenderer', 'navigationEndpoint'))}"
                    for c in chips))
            for s in sections:
                if "musicResponsiveHeaderRenderer" in s:
                    continue
                print(describe_section(s, max_items))
            if sl.get("continuations"):
                print(f"sectionList continuation: yes ({first_key(sl['continuations'][0])})")
            token = first_token(resp)
        else:
            k, items, token = continuation_items(resp)
            print(f"\n== page {page}: http={status} bytes={len(raw)} shape={k} items={len(items)}")
            for it in items[:max_items]:
                inner = it.get(first_key(it), {})
                if isinstance(inner, dict) and ("contents" in inner or "header" in inner):
                    print(describe_section(it, max_items))
                else:
                    print(describe_item(it))
            if len(items) > max_items:
                print(f"  … {len(items) - max_items} more")
        ids = [get(v, "playlistItemData", "videoId") for v in walk_items(resp)]
        ids = [i for i in ids if i]
        repeats = sum(1 for i in ids if i in seen)
        seen.update(ids)
        print(f"   videoIds on page: {len(ids)}, repeats of earlier pages: {repeats}, next token: {'yes' if token else 'no'}")
        if not token or page >= args.pages:
            return resp
        page += 1
        body = dict(continuation=token)


def walk_items(node):
    if isinstance(node, dict):
        for k, v in node.items():
            if k == "musicResponsiveListItemRenderer":
                yield v
            else:
                yield from walk_items(v)
    elif isinstance(node, list):
        for x in node:
            yield from walk_items(x)


def cmd_search(args):
    params = SEARCH_FILTERS[args.filter]
    body = dict(query=args.query)
    if params:
        body["params"] = params
    print(f"search query={args.query!r} filter={args.filter} params={params}")

    def first_token(resp):
        _, sections = section_list(resp)
        for s in sections:
            if "musicShelfRenderer" in s:
                return shelf_continuation(s["musicShelfRenderer"])
        return None

    run_pages(args, "search", body, "search", f"{args.filter}_{args.query}", first_token, args.items)


def cmd_suggest(args):
    status, raw, resp = call("music/get_search_suggestions", dict(input=args.text),
                             args.visitor, args.hl, args.gl)
    if args.save:
        os.makedirs(args.save, exist_ok=True)
        with open(os.path.join(args.save, f"suggest_{re.sub(r'[^A-Za-z0-9]', '_', args.text)}.json"), "wb") as f:
            f.write(raw)
    if args.fixture and status == 200:
        os.makedirs(os.path.dirname(args.fixture) or ".", exist_ok=True)
        with open(args.fixture, "w", encoding="utf-8") as f:
            json.dump(trim(resp), f, ensure_ascii=False, separators=(",", ":"))
        print(f"(fixture written: {args.fixture}, {os.path.getsize(args.fixture)} bytes; raw {len(raw)} bytes)")
    print(f"suggest input={args.text!r} http={status} bytes={len(raw)}")
    for i, sec in enumerate(resp.get("contents", [])):
        items = get(sec, "searchSuggestionsSectionRenderer", "contents") or []
        print(f"- section {i}: {len(items)} items")
        for it in items:
            if "searchSuggestionRenderer" in it:
                s = it["searchSuggestionRenderer"]
                bold = "".join(f"[{r['text']}]" if r.get("bold") else r["text"] for r in s["suggestion"]["runs"])
                print(f"  text: {bold} -> query={get(s, 'navigationEndpoint', 'searchEndpoint', 'query')!r}")
            else:
                print(describe_item(it))


def cmd_browse(args, browse_id, params=None, kind="browse"):
    body = dict(browseId=browse_id)
    if params:
        body["params"] = params
    print(f"{kind} browseId={browse_id}{' params=' + params if params else ''}")

    def first_token(resp):
        sl, sections = section_list(resp)
        for s in sections:
            if "musicPlaylistShelfRenderer" in s:
                return shelf_continuation(s["musicPlaylistShelfRenderer"])
        # Home: the section list itself continues with more shelves.
        if kind in ("home", "browse"):
            return get(sl, "continuations", 0, "nextContinuationData", "continuation")
        return None

    run_pages(args, "browse", body, kind, browse_id, first_token, args.items)


def cmd_charts(args):
    body = dict(browseId="FEmusic_charts")
    if args.country:
        body["formData"] = dict(selectedValues=[args.country])
    print(f"charts body={json.dumps(body)}")
    # The country menu's ISO codes are only in frameworkUpdates (musicFormBooleanChoice.opaqueToken),
    # so chart fixtures keep it (its entity keys were the same in every response; only the timestamp,
    # which trim() drops, differed).
    args.keep = frozenset({"frameworkUpdates"})
    resp = run_pages(args, "browse", body, "charts", f"charts_{args.country or 'default'}",
                     lambda _: None, args.items)
    choices = [get(m, "payload", "musicFormBooleanChoice")
               for m in get(resp or {}, "frameworkUpdates", "entityBatchUpdate", "mutations") or []]
    codes = [(c.get("opaqueToken"), c.get("selected")) for c in choices if c]
    print(f"country codes ({len(codes)}): " + " ".join(f"{t}{'*' if s else ''}" for t, s in codes))


def main():
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--hl", default="en")
    common.add_argument("--gl", default="US")
    common.add_argument("--no-visitor", action="store_true", help="send no visitor id")
    common.add_argument("--save", metavar="DIR", help="write raw responses here")
    common.add_argument("--fixture", metavar="PATH", help="write trimmed responses for tests")
    common.add_argument("--items", type=int, default=5, help="items printed per section")
    common.add_argument("--pages", type=int, default=0, help="continuation pages to follow")
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("search", parents=[common])
    p.add_argument("query")
    p.add_argument("--filter", choices=sorted(SEARCH_FILTERS), default="songs")
    sub.add_parser("suggest", parents=[common]).add_argument("text")
    for name in ("album", "artist", "playlist"):
        sub.add_parser(name, parents=[common]).add_argument("id")
    sub.add_parser("home", parents=[common])
    sub.add_parser("charts", parents=[common]).add_argument("--country", help="ISO code; ZZ = global")
    p = sub.add_parser("browse", parents=[common])
    p.add_argument("id")
    p.add_argument("--params")

    args = ap.parse_args()
    args.visitor = None if args.no_visitor else visitor_data()
    print(f"visitorData={'yes' if args.visitor else 'NO'} hl={args.hl} gl={args.gl}")

    if args.cmd == "search":
        cmd_search(args)
    elif args.cmd == "suggest":
        cmd_suggest(args)
    elif args.cmd == "album":
        cmd_browse(args, args.id, kind="album")
    elif args.cmd == "artist":
        cmd_browse(args, args.id, kind="artist")
    elif args.cmd == "playlist":
        pid = args.id if args.id.startswith("VL") else "VL" + args.id
        cmd_browse(args, pid, kind="playlist")
    elif args.cmd == "home":
        cmd_browse(args, "FEmusic_home", kind="home")
    elif args.cmd == "charts":
        cmd_charts(args)
    else:
        cmd_browse(args, args.id, params=args.params, kind="browse")


if __name__ == "__main__":
    main()
