#!/usr/bin/env python3
"""
Monthly cloud sync: fetches public Chassidic playlists from zingmusic.app
(via standard schema.org MusicPlaylist JSON-LD) and resolves each track to
YouTube Music (InnerTube WEB_REMIX) for ZemerDrive.

Uses an incremental cache (track_cache.json) so monthly runs only query
newly added tracks (~5-15s per month on GitHub Actions free tier).
"""

import json
import os
import re
import time
import urllib.request
from datetime import datetime, timezone

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
YTM_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
FILTER_SONGS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"


def http_get(url: str) -> str:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "he-IL,he;q=0.9,en;q=0.8"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return resp.read().decode("utf-8", errors="replace")


def parse_zing_playlist(playlist_id: str, fallback_title: str) -> dict:
    url = f"https://zingmusic.app/playlist/{playlist_id}"
    html = http_get(url)

    ld_blocks = re.findall(r'<script[^>]+type="application/ld\+json"[^>]*>(.*?)</script>', html, re.S)
    music_pl = None
    for block in ld_blocks:
        try:
            data = json.loads(block)
            if isinstance(data, dict) and data.get("@type") == "MusicPlaylist":
                music_pl = data
                break
            if isinstance(data, list):
                for item in data:
                    if isinstance(item, dict) and item.get("@type") == "MusicPlaylist":
                        music_pl = item
                        break
        except Exception:
            continue

    if not music_pl:
        return {"id": f"zing_{playlist_id}", "title": fallback_title, "sourceUrl": url, "raw_tracks": []}

    title = fallback_title or music_pl.get("alternateName") or music_pl.get("name") or f"Zing {playlist_id}"
    raw_tracks = []
    for t in music_pl.get("track", []):
        if not isinstance(t, dict):
            continue
        name = (t.get("name") or "").strip()
        t_url = t.get("url") or ""
        m = re.search(r"/track/(\d+)", t_url)
        tid = m.group(1) if m else name
        artist = ""
        by_artist = t.get("byArtist")
        if isinstance(by_artist, dict):
            artist = (by_artist.get("name") or "").strip()
        elif isinstance(by_artist, list) and by_artist:
            artist = ", ".join((a.get("name") or "").strip() for a in by_artist if isinstance(a, dict))
        if name:
            raw_tracks.append({"zingId": tid, "name": name, "artist": artist})

    return {"id": f"zing_{playlist_id}", "title": title, "sourceUrl": url, "raw_tracks": raw_tracks}


def ytm_search_track(query: str, use_filter: bool = True):
    payload = {
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": "1.20250101.01.00",
                "hl": "iw",
                "gl": "IL",
            }
        },
        "query": query,
    }
    if use_filter:
        payload["params"] = FILTER_SONGS

    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        YTM_SEARCH_URL,
        data=data,
        headers={
            "User-Agent": UA,
            "Content-Type": "application/json",
            "Origin": "https://music.youtube.com",
            "Referer": "https://music.youtube.com/",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        res = json.loads(resp.read().decode("utf-8", errors="replace"))

    # Walk tabbedSearchResultsRenderer -> musicShelfRenderer -> musicResponsiveListItemRenderer
    tabs = (
        res.get("contents", {})
        .get("tabbedSearchResultsRenderer", {})
        .get("tabs", [])
    )
    for tab in tabs:
        sections = (
            tab.get("tabRenderer", {})
            .get("content", {})
            .get("sectionListRenderer", {})
            .get("contents", [])
        )
        for sec in sections:
            shelf = sec.get("musicShelfRenderer")
            if not shelf:
                continue
            for item in shelf.get("contents", []):
                r = item.get("musicResponsiveListItemRenderer")
                if not r:
                    continue
                vid = (
                    r.get("playlistItemData", {}).get("videoId")
                    or r.get("overlay", {})
                    .get("musicItemThumbnailOverlayRenderer", {})
                    .get("content", {})
                    .get("musicPlayButtonRenderer", {})
                    .get("playNavigationEndpoint", {})
                    .get("watchEndpoint", {})
                    .get("videoId")
                )
                if not vid:
                    continue
                cols = r.get("flexColumns", [])
                title = ""
                artist = ""
                if cols:
                    runs = cols[0].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])
                    title = "".join(x.get("text", "") for x in runs).strip()
                if len(cols) > 1:
                    runs = cols[1].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])
                    # Filter out bullets/types like "Song" / "שיר" / durations
                    parts = [
                        x.get("text", "").strip()
                        for x in runs
                        if x.get("text", "").strip() not in ("•", "·", "-", "שיר", "Song", "Video", "סרטון")
                        and not re.match(r"^\d+:\d+$", x.get("text", "").strip())
                    ]
                    artist = parts[0] if parts else ""
                thumbs = r.get("thumbnail", {}).get("musicThumbnailRenderer", {}).get("thumbnail", {}).get("thumbnails", [])
                thumb = thumbs[-1].get("url") if thumbs else f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"
                return {
                    "id": vid,
                    "title": title or query,
                    "artist": artist,
                    "thumbnail": thumb,
                }
    return None


def resolve_track(name: str, artist: str, pl_title: str):
    q = f"{name} {artist}".strip() if artist else f"{name} jewish music"
    found = ytm_search_track(q, use_filter=True)
    if not found:
        found = ytm_search_track(name, use_filter=True)
    if not found:
        found = ytm_search_track(q, use_filter=False)
    return found


def main():
    with open("playlists.json", "r", encoding="utf-8") as f:
        pl_defs = json.load(f)

    cache_path = "track_cache.json"
    cache = {}
    if os.path.exists(cache_path):
        try:
            with open(cache_path, "r", encoding="utf-8") as f:
                cache = json.load(f)
        except Exception:
            cache = {}

    out_playlists = []
    new_lookups = 0

    for pl_def in pl_defs:
        pid = str(pl_def["id"])
        ptitle = pl_def["title"]
        print(f"Fetching Zing playlist {pid} ({ptitle})...")
        try:
            pl = parse_zing_playlist(pid, ptitle)
        except Exception as e:
            print(f"  WARN failed to fetch playlist {pid}: {e}")
            continue

        tracks = []
        seen_vids = set()
        for rt in pl["raw_tracks"]:
            key = f"{rt['zingId']}::{rt['name']}"
            if key in cache:
                resolved = cache[key]
            else:
                try:
                    resolved = resolve_track(rt["name"], rt["artist"], ptitle)
                except Exception as e:
                    print(f"  WARN search failed for {rt['name']}: {e}")
                    resolved = None
                cache[key] = resolved
                new_lookups += 1
                time.sleep(0.15)

            if resolved and resolved["id"] not in seen_vids:
                seen_vids.add(resolved["id"])
                tracks.append(resolved)

        print(f"  -> {len(tracks)}/{len(pl['raw_tracks'])} tracks matched on YouTube Music")
        if tracks:
            out_playlists.append({
                "id": pl["id"],
                "title": pl["title"],
                "sourceUrl": pl["sourceUrl"],
                "trackCount": len(tracks),
                "tracks": tracks,
            })

    with open(cache_path, "w", encoding="utf-8") as f:
        json.dump(cache, f, ensure_ascii=False, indent=2)

    output = {
        "updatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "playlistCount": len(out_playlists),
        "playlists": out_playlists,
    }
    with open("zing_playlists.json", "w", encoding="utf-8") as f:
        json.dump(output, f, ensure_ascii=False, indent=2)

    print(f"Done! {len(out_playlists)} playlists written ({new_lookups} new YouTube lookups).")


if __name__ == "__main__":
    main()
