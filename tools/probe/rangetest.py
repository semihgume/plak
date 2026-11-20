"""How do direct audio URLs behave for open-ended and differently sized range requests?"""
import sys, time
import probe

probe.VIDEO_ID = sys.argv[1] if len(sys.argv) > 1 else "4D7u5KF7SP8"
visitor = probe.visitor_data()
for name in ("VISIONOS", "ANDROID_VR"):
    client = next(c for c in probe.CLIENTS if c["name"] == name)
    _, resp = probe.player(client, visitor)
    audio = [f for f in resp.get("streamingData", {}).get("adaptiveFormats", [])
             if f.get("mimeType", "").startswith("audio/") and "url" in f]
    best = max(audio, key=lambda f: f.get("bitrate", 0))
    total = int(best["contentLength"])
    print(f"== {name} itag={best['itag']} size={total}")
    tests = [("no Range header", None), ("bytes=0-", "bytes=0-"),
             ("bytes=1000000-", "bytes=1000000-"),
             ("256K chunk", "bytes=0-262143"), ("512K chunk", "bytes=0-524287"),
             ("1M chunk", "bytes=0-1048575"), ("2M chunk", "bytes=0-2097151")]
    for label, rng in tests:
        headers = {"User-Agent": client["ua"]}
        if rng:
            headers["Range"] = rng
        t = time.time()
        s, h, b = probe.http(best["url"], headers=headers, timeout=60)
        dt = time.time() - t
        print(f"   {label:16s} http={s} bytes={len(b):8d} {dt:5.1f}s "
              f"{len(b) / max(dt, 0.001) / 1024:7.0f} KiB/s")
    # same URL with a different User-Agent: is the URL bound to the UA?
    s, h, b = probe.http(best["url"], headers={"User-Agent": "okhttp/5.0", "Range": "bytes=0-65535"})
    print(f"   other UA, 64K     http={s} bytes={len(b)}")
