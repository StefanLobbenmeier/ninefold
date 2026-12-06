#!/usr/bin/env python3
"""Refresh a source-neutral SudokuPad index and retain previously discovered entries."""
import argparse
import base64
import hashlib
import http.client
import datetime as dt
import json
import logging
import os
import urllib.error
import urllib.parse
import pathlib
import re
import subprocess
import tempfile
import urllib.request
import xml.etree.ElementTree as ET

ATOM = "http://www.w3.org/2005/Atom"
MEDIA = "http://search.yahoo.com/mrss/"
YOUTUBE = "http://www.youtube.com/xml/schemas/2015"
LOGGER = logging.getLogger(__name__)


def utc_timestamp(value: str) -> str:
    return dt.datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(dt.timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def youtube_entries(source: dict, payload: bytes) -> list[dict]:
    root = ET.fromstring(payload)
    if root.tag != f"{{{ATOM}}}feed":
        raise ValueError("YouTube returned an invalid feed")
    entries = []
    for video in root.findall(f"{{{ATOM}}}entry"):
        description = video.findtext(f"{{{MEDIA}}}group/{{{MEDIA}}}description", "")
        video_id = video.findtext(f"{{{YOUTUBE}}}videoId", "")
        if not re.fullmatch(r"[A-Za-z0-9_-]{11}", video_id):
            continue
        published = utc_timestamp(video.findtext(f"{{{ATOM}}}published", ""))
        title = video.findtext(f"{{{ATOM}}}title", "")
        entries.extend(video_entries(source, video_id, title, description, published))
    return entries


def video_entries(source: dict, video_id: str, title: str, description: str, published: str) -> list[dict]:
    entries = []
    puzzle_ids = {}
    for url in re.findall(r"https?://(?:www\.)?sudokupad\.app/[^\s<>\"']+", description, re.I):
        puzzle_id = re.split(r"[?#]", re.sub(r"^https?://(?:www\.)?sudokupad\.app/", "", url, flags=re.I))[0]
        puzzle_id = puzzle_id.rstrip(".,;)]!").strip("/").removeprefix("api/puzzle/")
        if valid_puzzle_id(puzzle_id):
            puzzle_ids.setdefault(puzzle_id, url.rstrip(".,;)]!"))
    for puzzle_id, original_url in puzzle_ids.items():
        entries.append({
            "id": f"{source['id']}:{video_id}:{puzzle_id}",
            "sourceId": source["id"],
            "title": title,
            "publishedAt": published,
            "puzzleUrl": f"https://sudokupad.app/{puzzle_id}",
            "originalPuzzleUrl": original_url,
            "links": [{"role": "walkthrough", "mediaType": "video", "url": f"https://www.youtube.com/watch?v={video_id}"}],
            "metadata": {"youtubeVideoId": video_id, "thumbnailUrl": f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"},
        })
    return entries


def request_json(url):
    try:
        with urllib.request.urlopen(url, timeout=30) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        # API URLs contain the secret key; do not include them in tracebacks.
        raise RuntimeError(f"YouTube Data API returned HTTP {error.code}") from None


def youtube_api_entries(source: dict, api_key: str, fetch=None) -> list[dict]:
    """Read recent uploads when the public RSS endpoint is unavailable."""
    fetch = fetch or request_json
    channel_id = urllib.parse.parse_qs(urllib.parse.urlsplit(source["feedUrl"]).query)["channel_id"][0]

    def request(resource, **params):
        query = urllib.parse.urlencode({**params, "key": api_key})
        return fetch("https://www.googleapis.com/youtube/v3/" + resource + "?" + query)

    channels = request("channels", part="contentDetails", id=channel_id)
    uploads = channels["items"][0]["contentDetails"]["relatedPlaylists"]["uploads"]
    payload = request("playlistItems", part="snippet,contentDetails", playlistId=uploads, maxResults=50)
    entries = []
    for item in payload["items"]:
        details = item["contentDetails"]
        video_id = details["videoId"]
        if not re.fullmatch(r"[A-Za-z0-9_-]{11}", video_id):
            continue
        snippet = item["snippet"]
        entries.extend(video_entries(source, video_id, snippet["title"], snippet["description"],
                                     utc_timestamp(details["videoPublishedAt"])))
    return entries


def fetch_source(source: dict, api_key: str = None) -> list[dict]:
    request = urllib.request.Request(source["feedUrl"], headers={"User-Agent": "SudokuPad puzzle index"})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return ADAPTERS[source["type"]](source, response.read())
    except (urllib.error.URLError, TimeoutError):
        if source["type"] != "youtube" or not api_key:
            raise
        LOGGER.warning("Feed unavailable for source %s; falling back to YouTube Data API", source["id"])
        return youtube_api_entries(source, api_key)


def enrich_video_metadata(entries: list[dict], api_key: str, fetch=None) -> None:
    """Optional YouTube Data API enrichment. RSS itself does not include running time."""
    fetch = fetch or request_json
    ids = list(dict.fromkeys(entry.get("metadata", {}).get("youtubeVideoId") for entry in entries))
    ids = [video_id for video_id in ids if video_id]
    for start in range(0, len(ids), 50):
        query = urllib.parse.urlencode({"part": "contentDetails", "id": ",".join(ids[start:start + 50]), "key": api_key})
        payload = fetch("https://www.googleapis.com/youtube/v3/videos?" + query)
        durations = {}
        for item in payload.get("items", []):
            match = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?", item.get("contentDetails", {}).get("duration", ""))
            if match:
                hours, minutes, seconds = (int(value or 0) for value in match.groups())
                duration = hours * 3600 + minutes * 60 + seconds
                if duration > 0:
                    durations[item["id"]] = duration
        for entry in entries:
            metadata = entry.get("metadata", {})
            if metadata.get("youtubeVideoId") in durations:
                metadata["durationSeconds"] = durations[metadata["youtubeVideoId"]]


# New providers can register another adapter without changing the index contract or app.
ADAPTERS = {"youtube": youtube_entries}


def merge_index(previous: dict, sources: list[dict], updates: list[dict], generated_at: str) -> dict:
    if previous.get("schemaVersion", 1) != 1:
        raise ValueError("Unsupported existing index version; refusing to overwrite it")
    known_sources = {source["id"]: source for source in previous.get("sources", [])}
    for source in sources:
        known_sources[source["id"]] = {**known_sources.get(source["id"], {}), **source}
    known_entries = {entry["id"]: entry for entry in previous.get("entries", [])}
    for entry in updates:
        # Preserve provider extensions added by other index publishers.
        old = known_entries.get(entry["id"], {})
        known_entries[entry["id"]] = {**old, **entry, "metadata": {**old.get("metadata", {}), **entry.get("metadata", {})}}
    return {
        **previous,
        "schemaVersion": 1,
        "generatedAt": generated_at,
        "sources": list(known_sources.values()),
        "entries": sorted(known_entries.values(), key=lambda entry: entry["publishedAt"], reverse=True),
    }


def write_resources(index: dict, output: pathlib.Path) -> None:
    output.mkdir(parents=True, exist_ok=True)
    data = json.dumps(index, ensure_ascii=True, separators=(",", ":")) + "\n"
    (output / "index.json").write_text(data, encoding="utf-8")
    (output / "index.js").write_text("globalThis.sudokuIndex = JSON.parse(" + json.dumps(data) + ");\n", encoding="utf-8")
    (output / ".nojekyll").touch()


def backfill_source(source, api_key, progress, now, fetch=None):
    """Scan one 30-day window and keep an overlapping playlist page for the next run."""
    if progress.get("complete"):
        return [], progress
    fetch = fetch or request_json
    upper = progress.get("before", now)
    lower = utc_timestamp((dt.datetime.fromisoformat(upper.replace("Z", "+00:00")) - dt.timedelta(days=30)).isoformat())

    def request(resource, **params):
        query = urllib.parse.urlencode({**params, "key": api_key})
        return fetch("https://www.googleapis.com/youtube/v3/" + resource + "?" + query)

    channel = urllib.parse.parse_qs(urllib.parse.urlsplit(source["feedUrl"]).query)["channel_id"][0]
    uploads = request("channels", part="contentDetails", id=channel)["items"][0]["contentDetails"]["relatedPlaylists"]["uploads"]

    def item_date(item):
        date = item["snippet"].get("publishedAt") or item["contentDetails"].get("videoPublishedAt")
        return utc_timestamp(date) if date else None

    token = progress.get("pageToken", "")
    scanned = progress.get("pageOffset", 0)
    previous_page = (token, scanned)
    resuming = bool(token)
    entries = []
    while True:
        params = {"pageToken": token} if token else {}
        try:
            page = request("playlistItems", part="snippet,contentDetails", playlistId=uploads, maxResults=50, **params)
        except RuntimeError as error:
            if not resuming or str(error) != "YouTube Data API returned HTTP 400":
                raise
            page = {"items": []}
        if resuming:
            resuming = False
            first_date = next((date for item in page["items"] if (date := item_date(item))), None)
            if first_date is None or first_date < upper:
                # A stale token or deletion shifted the start past the overlap. Recover from the head.
                token, scanned = "", 0
                previous_page = (token, scanned)
                continue
        page_start = (token, scanned)
        for item in page["items"]:
            details = item["contentDetails"]
            published_at = details.get("videoPublishedAt")
            added = item_date(item)
            if added and added < lower:
                remaining = max(1, page.get("pageInfo", {}).get("totalResults", scanned + 1) - scanned)
                cursor = {"before": lower, "unscannedVideosEstimate": remaining}
                if previous_page[0]:
                    cursor.update(pageToken=previous_page[0], pageOffset=previous_page[1])
                return entries, cursor
            scanned += 1
            if published_at and added and added < upper and re.fullmatch(r"[A-Za-z0-9_-]{11}", details["videoId"]):
                snippet = item["snippet"]
                entries.extend(video_entries(source, details["videoId"], snippet["title"], snippet["description"],
                                             utc_timestamp(published_at)))
        token = page.get("nextPageToken")
        if not token:
            return entries, {"before": lower, "complete": True, "unscannedVideosEstimate": 0}
        previous_page = page_start


def valid_puzzle_id(puzzle_id):
    return (re.fullmatch(r"[A-Za-z0-9_./-]+", puzzle_id)
            and ".." not in puzzle_id and all(part not in ("", ".") for part in puzzle_id.split("/")))


def puzzle_path(url):
    puzzle_id = url.removeprefix("https://sudokupad.app/")
    if not valid_puzzle_id(puzzle_id):
        raise ValueError("Invalid SudokuPad puzzle ID")
    encoded = base64.urlsafe_b64encode(puzzle_id.encode()).decode().rstrip("=")
    return "puzzles/" + "/".join(encoded[i:i + 120] for i in range(0, len(encoded), 120)) + ".json"


def fetch_puzzle(url):
    path = urllib.parse.quote(url.removeprefix("https://sudokupad.app/"), safe="/")
    request = urllib.request.Request("https://sudokupad.svencodes.com/ctclegacy/" + path,
                                     headers={"User-Agent": "Ninefold puzzle index"})
    with urllib.request.urlopen(request, timeout=15) as response:
        payload = response.read(20_000_001)
    if not payload or len(payload) > 20_000_000:
        raise ValueError("Empty or oversized puzzle response")
    return payload


def analyze_puzzles(output, paths):
    with tempfile.TemporaryDirectory() as directory:
        manifest = pathlib.Path(directory) / "manifest.json"
        manifest.write_text(json.dumps(paths))
        subprocess.run(["./gradlew", ":shared:analyzeCatalog", "--console=plain",
                        f"-PcatalogDirectory={output.resolve()}", f"-PcatalogManifest={manifest}"], check=True)
        return json.loads(manifest.read_text())


def recognition_version():
    root = pathlib.Path(__file__).resolve().parents[1]
    sources = root / "shared/src"
    files = sorted((sources / "commonMain/kotlin").rglob("*.kt"))
    files.extend([sources / "jvmMain/kotlin/de/ninefold/CatalogAnalysis.kt", root / "gradle/libs.versions.toml"])
    digest = hashlib.sha256()
    for path in files:
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def archive_puzzles(index, output, state, version, fetch=fetch_puzzle, analyze=analyze_puzzles, limit=200):
    records = state.setdefault("puzzles", {})
    by_path = {}
    for entry in index["entries"]:
        path = puzzle_path(entry["puzzleUrl"])
        by_path.setdefault(path, []).append(entry)
    missing = [path for path in by_path if not (output / path).is_file()]
    # Old failures go behind untried URLs and rotate through the retry queue.
    for path in sorted(missing, key=lambda path: records.get(path, {}).get("lastAttempt", ""))[:limit]:
        record = records.setdefault(path, {})
        record["lastAttempt"] = index["generatedAt"]
        try:
            payload = fetch(by_path[path][0]["puzzleUrl"])
            destination = output / path
            destination.parent.mkdir(parents=True, exist_ok=True)
            temporary = destination.with_suffix(".tmp")
            try:
                temporary.write_bytes(payload)
                temporary.replace(destination)
            finally:
                temporary.unlink(missing_ok=True)
            record.pop("error", None)
            record.pop("version", None)
        except (OSError, ValueError, http.client.HTTPException) as error:
            record["error"] = str(error)
            LOGGER.warning("Could not archive %s: %s", by_path[path][0]["puzzleUrl"], error)

    stale = [path for path in by_path if (output / path).is_file() and records.get(path, {}).get("version") != version]
    if stale:
        for path, result in analyze(output, stale).items():
            records[path] = {**result, "version": version}
    ready = []
    pending = []
    for path, entries in by_path.items():
        record = records.get(path, {})
        for entry in entries:
            if "rules" in record and (output / path).is_file():
                ready.append({**entry, "puzzlePath": path, "rules": record["rules"]})
            else:
                pending.append(entry)
    state["pendingEntries"] = pending
    state["pendingVideoIds"] = sorted({entry["metadata"]["youtubeVideoId"] for entry in pending
                                       if entry.get("metadata", {}).get("youtubeVideoId")})
    state["pendingVideoCount"] = len(state["pendingVideoIds"])
    return {**index, "entries": sorted(ready, key=lambda entry: entry["publishedAt"], reverse=True)}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    parser.add_argument("--sources", type=pathlib.Path, default=pathlib.Path(__file__).with_name("index-sources.json"))
    args = parser.parse_args()
    previous_file = args.output / "index.json"
    previous = json.loads(previous_file.read_text()) if previous_file.exists() else {}
    sources = json.loads(args.sources.read_text())
    state_file = args.output / "import-state.json"
    state = json.loads(state_file.read_text()) if state_file.exists() else {}
    progress = state.setdefault("backfill", {})
    updates = state.get("pendingEntries", []).copy()
    generated_at = utc_timestamp(dt.datetime.now(dt.timezone.utc).isoformat())
    api_key = os.environ.get("YOUTUBE_API_KEY")
    for source in sources:
        LOGGER.info("Fetching source %s from %s", source["id"], source["feedUrl"])
        try:
            entries = fetch_source(source, api_key)
        except Exception as error:
            LOGGER.error("Failed to refresh source %s from %s: %s: %s",
                         source["id"], source["feedUrl"], type(error).__name__, error)
            raise
        LOGGER.info("Fetched %d entries from source %s", len(entries), source["id"])
        updates.extend(entries)
        if source["type"] == "youtube" and api_key:
            try:
                history, cursor = backfill_source(source, api_key, progress.get(source["id"], {}), generated_at)
                progress[source["id"]] = cursor
                LOGGER.info("Backfill for %s: %s", source["id"], cursor)
                updates.extend(history)
            except (OSError, RuntimeError) as error:
                LOGGER.warning("Backfill for %s will retry the same window: %s", source["id"], error)
    index = merge_index(previous, sources, updates, generated_at)
    if api_key:
        missing_durations = [entry for entry in index["entries"] if not entry.get("metadata", {}).get("durationSeconds")]
        try:
            enrich_video_metadata(missing_durations[:500], api_key)
        except (OSError, RuntimeError) as error:
            LOGGER.warning("Could not enrich video durations: %s", error)
    published = archive_puzzles(index, args.output, state, recognition_version())
    write_resources(published, args.output)
    state_file.write_text(json.dumps(state, ensure_ascii=True, indent=2) + "\n")
    LOGGER.info("%d discovered videos still have pending puzzles", state["pendingVideoCount"])


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s: %(message)s")
    main()
