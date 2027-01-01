
import asyncio
import secrets
import time

from pathlib import Path
from dotenv import dotenv_values
from fastapi import APIRouter, HTTPException
from fastapi.responses import RedirectResponse
from spotipy import Spotify
from spotipy.oauth2 import SpotifyOAuth

config = dotenv_values(
    Path(__file__).parent / ".env"
)

router = APIRouter()

SCOPES = (
    "user-read-playback-state "
    "user-modify-playback-state "
    "user-read-currently-playing"
)

CACHE_PATH = str(
    Path(__file__).parent / ".spotify_token_cache"
)

pending_states = {}


def create_oauth():

    return SpotifyOAuth(
        client_id=config.get("SPOTIFY_CLIENT_ID"),
        client_secret=config.get("SPOTIFY_CLIENT_SECRET"),
        redirect_uri=config.get("SPOTIFY_REDIRECT_URI"),
        scope=SCOPES,
        cache_path=CACHE_PATH,
        open_browser=False
    )


@router.get("/spotify/login")
def spotify_login():

    state = secrets.token_urlsafe(32)

    pending_states.clear()
    pending_states[state] = time.monotonic()

    return RedirectResponse(
        create_oauth().get_authorize_url(state=state)
    )


@router.get("/spotify/callback")
def spotify_callback(
    code: str = "",
    state: str = "",
    error: str = ""
):

    created = pending_states.pop(state, None)

    if (
        created is None
        or time.monotonic() - created > 600
    ):
        raise HTTPException(
            status_code=400,
            detail="Invalid or expired authorization"
        )

    if error or not code:
        raise HTTPException(
            status_code=400,
            detail="Spotify authorization declined"
        )

    try:
        create_oauth().get_access_token(
            code,
            check_cache=False
        )
    except Exception:
        raise HTTPException(
            status_code=400,
            detail="Spotify token exchange failed"
        )

    return {
        "success": True,
        "message": "Spotify connected to SANA"
    }


def result(success, message, **extra):

    return {
        "success": success,
        "message": message,
        "outcome_verified": success,
        "execution_status": (
            "verified" if success else "failed"
        ),
        **extra
    }


def get_client():

    oauth = create_oauth()

    token = oauth.validate_token(
        oauth.cache_handler.get_cached_token()
    )

    if not token:
        return None

    return Spotify(
        auth=token["access_token"],
        requests_timeout=10,
        retries=0
    )


def play_media_sync(query):

    if (
        not isinstance(query, str)
        or not query.strip()
        or len(query) > 500
    ):
        return result(False, "Invalid media query")

    client = get_client()

    if client is None:
        return result(
            False,
            "Spotify authorization required"
        )

    devices = client.devices().get("devices", [])

    phones = [
        device for device in devices
        if device.get("type", "").lower() == "smartphone"
        and not device.get("is_restricted")
        and device.get("id")
    ]

    active_phones = [
        device for device in phones
        if device.get("is_active")
    ]

    if len(active_phones) == 1:
        device = active_phones[0]

    elif len(phones) == 1:
        device = phones[0]

    else:
        return result(
            False,
            "No unique available Spotify phone device"
        )

    search = client.search(
        q=query.strip(),
        type="track",
        limit=5
    )

    tracks = search.get("tracks", {}).get("items", [])

    tracks = [
        track for track in tracks
        if track.get("uri")
        and track.get("id")
        and track.get("is_playable", True)
    ]

    if not tracks:
        return result(
            False,
            "No matching playable tracks found"
        )

    track = tracks[0]

    try:
        client.start_playback(
            device_id=device["id"],
            uris=[track["uri"]]
        )

    except Exception as error:

        status = getattr(error, "http_status", None)

        print(
            "SPOTIFY PLAYBACK REJECTED:",
            status,
            flush=True
        )

        if status == 403:

            return result(
                False,
                "Spotify refused direct playback. Premium "
                "subscription or playback permissions may "
                "be required. Ask whether the user wants "
                "to open Spotify and search for the song."
            )

        if status == 401:

            return result(
                False,
                "Spotify authorization is unavailable or "
                "expired. Reconnect the Spotify account."
            )

        raise

    for attempt in range(6):

        time.sleep(1)

        playback = client.current_playback()

        if not playback:
            continue

        current = playback.get("item") or {}
        current_device = playback.get("device") or {}

        if (
            playback.get("is_playing") is True
            and current.get("id") == track["id"]
            and current_device.get("id") == device["id"]
        ):

            return result(
                True,
                "Spotify playback verified",
                track=current.get("name"),
                artists=[
                    artist.get("name")
                    for artist in current.get("artists", [])
                ],
                device=device.get("name")
            )

    return {
        "success": False,
        "message": "Playback requested but not verified",
        "outcome_verified": False,
        "execution_status": "dispatched_unverified"
    }


async def execute_spotify(query):

    try:
        return await asyncio.to_thread(
            play_media_sync,
            query
        )

    except Exception as error:

        print(
            "SPOTIFY PROVIDER ERROR:",
            type(error).__name__,
            getattr(error, "http_status", ""),
            flush=True
        )

        return result(
            False,
            "Spotify API could not complete playback"
        )
