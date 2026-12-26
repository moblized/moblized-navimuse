"""Drives the installed app with adb + uiautomator, takes screenshots, and checks the server."""
import json
import os
import re
import struct
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

OUT = "smoke-out"
ND = "http://localhost:4533"
AUTH = "u=admin&p=secret123&v=1.16.1&c=smoke&f=json"
APK = "app/build/outputs/apk/release/app-release.apk"
os.makedirs(OUT, exist_ok=True)
results = []
# Everything the phone logs, written as it happens, so a freeze still leaves a trail.
live_log = open(f"{OUT}/logcat-live.txt", "w")
subprocess.Popen(["adb", "logcat", "-v", "threadtime"], stdout=live_log, stderr=subprocess.STDOUT)


def adb(*args, check=False, timeout=60):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {r.stderr}")
    return r.stdout


def api(method, params=""):
    with urllib.request.urlopen(f"{ND}/rest/{method}?{AUTH}{params}", timeout=20) as r:
        return json.load(r)["subsonic-response"]


def shot(name):
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)


def dump():
    for _ in range(5):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=40)
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        if "<?xml" in xml:
            try:
                return ET.fromstring(xml[xml.index("<?xml"):])
            except ET.ParseError:
                pass
        time.sleep(1.5)
    return ET.fromstring("<hierarchy/>")


def dismiss_system_dialogs(root):
    """Taps "Wait" on an emulator "… isn't responding" popup, which otherwise covers the app."""
    nodes = list(root.iter("node"))
    if any("isn't responding" in n.get("text", "") for n in nodes):
        for n in nodes:
            if n.get("text", "") == "Wait":
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(2)
                return True
    return False


def first(*finds):
    """The first lookup that found something. (A screen element with no children is falsy, so `or` won't do.)"""
    for f in finds:
        n = f()
        if n is not None:
            return n
    return None


def find(text=None, desc=None, contains=False, last=False):
    hit = None
    root = dump()
    if dismiss_system_dialogs(root):
        root = dump()
    for n in root.iter("node"):
        t, d = n.get("text", ""), n.get("content-desc", "")
        if (text is not None and (t == text or (contains and text in t))) or (
            desc is not None and (d == desc or (contains and desc in d))
        ):
            hit = n
            if not last:
                return n
    return hit


def wait_for(text=None, desc=None, timeout=30, contains=False, last=False):
    end = time.time() + timeout
    while time.time() < end:
        n = find(text, desc, contains, last)
        if n is not None:
            return n
        time.sleep(1.5)
    raise AssertionError(f"didn't appear on screen: {text or desc!r}")


def tap_node(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1.5)


def tap(text=None, desc=None, timeout=30, contains=False, last=False):
    tap_node(wait_for(text, desc, timeout, contains, last))


KEYS = {":": ["KEYCODE_SHIFT_LEFT", "KEYCODE_SEMICOLON"], "/": ["KEYCODE_SLASH"], ".": ["KEYCODE_PERIOD"],
        " ": ["KEYCODE_SPACE"], "-": ["KEYCODE_MINUS"], "_": ["KEYCODE_SHIFT_LEFT", "KEYCODE_MINUS"]}


KEY_BY_KEY = False


def type_text(s, shows=None):
    """Types [s] into the focused box. With [shows], checks that text appeared and, if not, types key by key."""
    global KEY_BY_KEY
    if KEY_BY_KEY:
        press_keys(s)
        return
    r = subprocess.run(["adb", "shell", "input", "text", s.replace(" ", "%s")], capture_output=True, text=True, timeout=60)
    if r.returncode != 0 or r.stdout.strip() or r.stderr.strip():
        print(f"  input text: rc={r.returncode} {r.stdout.strip()[:200]} {r.stderr.strip()[:200]}", flush=True)
    time.sleep(0.8)
    if shows is None or find(text=shows, contains=True) is not None:
        return
    print(f"  {shows!r} didn't show after typing; typing key by key from now on", flush=True)
    KEY_BY_KEY = True
    press_keys(s)
    if find(text=shows, contains=True) is None:
        print(f"  still no {shows!r} on screen", flush=True)


def hide_keyboard():
    """Puts the on-screen keyboard away, only if it's up (with it down, Escape would mean Back)."""
    out = adb("shell", "dumpsys", "input_method")
    if "mInputShown=true" in out or "isInputViewShown=true" in out:
        adb("shell", "input", "keyevent", "111")
        time.sleep(0.5)


def fill(label, value, shows, tries=3):
    """Types [value] into the field labelled [label], starting it over (tap, clear, retype) if
    the emulator's keyboard drops the text, which it sometimes does on a fresh boot."""
    for attempt in range(tries):
        # Keyboard away first: an open keyboard can cover the field, and a tap there types a letter.
        hide_keyboard()
        n = find(text=label)
        tap_node(n if n is not None else scroll_to(label))
        time.sleep(0.5 + attempt)
        if attempt:
            adb("shell", "input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
            adb("shell", "input", "keyevent", "KEYCODE_DEL")
        type_text(value, shows=shows)
        if find(text=shows, contains=True) is not None:
            return
        print(f"  {label}: typing didn't take, starting the field over", flush=True)
    raise AssertionError(f"couldn't type into {label}")


def press_keys(s):
    for ch in s:
        if ch.isalpha():
            keys = (["KEYCODE_SHIFT_LEFT"] if ch.isupper() else []) + [f"KEYCODE_{ch.upper()}"]
        elif ch.isdigit():
            keys = [f"KEYCODE_{ch}"]
        else:
            keys = KEYS[ch]
        if len(keys) == 1:
            adb("shell", "input", "keyevent", keys[0])
        else:
            adb("shell", "input", "keycombination", *keys)
    time.sleep(0.8)


def scroll_to(text=None, swipes=8, desc=None):
    for _ in range(swipes):
        n = find(text, desc=desc)
        if n is not None:
            return n
        adb("shell", "input", "swipe", "540", "1700", "540", "700", "400")
        time.sleep(1)
    raise AssertionError(f"couldn't scroll to {text!r}")


def scroll_clear(text, swipes=6):
    """Scrolls until [text] is on screen and well above the mini player, then returns it."""
    for _ in range(swipes):
        n = find(text)
        if n is not None:
            y1, y2 = map(int, re.findall(r"\d+", n.get("bounds"))[1::2])
            if (y1 + y2) // 2 < 1750:
                return n
            adb("shell", "input", "swipe", "540", "1500", "540", "1000", "400")
        else:
            adb("shell", "input", "swipe", "540", "1700", "540", "1000", "400")
        time.sleep(1)
    raise AssertionError(f"couldn't scroll to {text!r}")


def back():
    adb("shell", "input", "keyevent", "4")
    time.sleep(1.5)


def crashed():
    log = adb("logcat", "-d", "-b", "crash")
    return "app.navimuse" in log and "FATAL EXCEPTION" in log


def step(name, fn):
    try:
        fn()
        if crashed():
            raise AssertionError("app crashed (see logcat-crash.txt)")
        results.append(f"PASS  {name}")
        print(f"PASS  {name}", flush=True)
        return True
    except Exception as e:  # noqa: BLE001
        results.append(f"FAIL  {name}: {e}")
        print(f"FAIL  {name}: {e}", flush=True)
        slug = re.sub(r'[^a-z0-9]+', '-', name.lower())
        # Clues for telling a test problem from an app problem; never let them stop the run.
        try:
            shot(f"fail-{slug}")
            adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=40)
            with open(f"{OUT}/fail-{slug}.xml", "w") as f:
                f.write(adb("shell", "cat", "/sdcard/ui.xml", timeout=20))
            with open(f"{OUT}/fail-{slug}-logcat.txt", "w") as f:
                f.write(adb("logcat", "-d", "-t", "400", timeout=20))
        except Exception as clue_error:  # noqa: BLE001
            print(f"      (couldn't save clues: {clue_error})", flush=True)
        # Start again from Home, so one stuck screen doesn't fail every step after it.
        try:
            adb("shell", "am", "force-stop", "app.navimuse")
            adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
            time.sleep(5)
        except Exception as restart_error:  # noqa: BLE001
            print(f"      (couldn't restart the app: {restart_error})", flush=True)
        return False


def login():
    adb("install", "-r", APK, check=True, timeout=180)
    # Answer the notification prompt up front so it never covers a button mid-test.
    adb("shell", "pm", "grant", "app.navimuse", "android.permission.POST_NOTIFICATIONS")
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity", check=True)
    wait_for(text="Connect", timeout=60)
    shot("01-login")
    fill("Navidrome address", "http://10.0.2.2:4533", shows="10.0.2.2")
    fill("Username", "admin", shows="admin")
    tap(text="Password")
    type_text("secret123")
    adb("shell", "input", "keyevent", "66")  # Enter = Go on the password field
    # A new sign-in is asked what it listens to first.
    wait_for(text="What do you listen to?", timeout=45)
    tap(text="Skip")
    wait_for(text="Recently added", timeout=45)
    time.sleep(5)
    shot("02-home")


def library():
    tap(text="Collection")
    wait_for(text="Mixes & Radio")
    shot("03-collection")
    tap(text="Albums")
    wait_for(text="Square Album")
    time.sleep(3)
    shot("03b-albums")
    back()
    tap(text="Artists")
    wait_for(text="Test Artist")
    shot("04-artists")
    back()
    tap(text="Playlists")
    wait_for(text="Chill_automatic")
    shot("05-playlists")


def keep_copy():
    tap(text="Chill_automatic")
    wait_for(text="Keep a copy")
    shot("06-automatic-playlist")
    tap(text="Keep a copy")
    time.sleep(4)
    shot("07-after-keep")
    names = [p["name"] for p in api("getPlaylists")["playlists"]["playlist"]]
    assert "Chill (kept)" in names, f"kept copy missing: {names}"
    assert "Chill_automatic" in names, f"original playlist disappeared: {names}"
    back()


def playlist_from_title():
    """New playlist, named in plain words: songs come from the library, saved under that name."""
    tap(text="New playlist")
    wait_for(text="Find songs")
    time.sleep(1)
    type_text("Chill ambient", shows="Chill ambient")
    adb("shell", "input", "keyevent", "111")  # keyboard away
    time.sleep(1)
    tap(text="Find songs")
    wait_for(text="Save playlist", timeout=40)
    time.sleep(1)
    shot("05b-playlist-from-title")
    tap(text="Save playlist")
    saved = None
    for _ in range(15):
        saved = next((p for p in api("getPlaylists")["playlists"]["playlist"] if p["name"] == "Chill ambient"), None)
        if saved:
            break
        time.sleep(1)
    assert saved, "no playlist named Chill ambient"
    assert saved.get("songCount", 0) > 0, f"the new playlist is empty: {saved}"
    print(f"  saved: {saved['name']} with {saved['songCount']} songs", flush=True)
    wait_for(text="Road trip")


def import_list():
    """Import a pasted song list: the song the library has is found, the other is listed as missing."""
    tap(text="Import")
    wait_for(text="Import a playlist")
    tap(text="TIDAL link or songs")
    time.sleep(1)
    type_text("Test Artist - Sine Song 1", shows="Sine Song 1")
    adb("shell", "input", "keyevent", "66")  # new line
    type_text("Nobody - Not A Real Song")
    adb("shell", "input", "keyevent", "66")  # new line
    type_text("Gone Artist - Faded Track")
    adb("shell", "input", "keyevent", "111")  # keyboard away
    time.sleep(1)
    tap(text="Import", last=True)
    wait_for(text="Not in your library (1)", timeout=40)
    assert find(text="Sine Song 1") is not None, "the song the library has wasn't found"
    # Found in the library but its file is gone: left out, not imported.
    assert find(text="In your library, but won't play (1)") is not None, "the song that won't play wasn't set apart"
    time.sleep(1)
    shot("05c-import")
    tap(text="Save playlist")
    wait_for(text="Save as playlist")
    tap(text="Save")
    saved = None
    for _ in range(15):
        saved = next((p for p in api("getPlaylists")["playlists"]["playlist"] if p["name"] == "Imported playlist"), None)
        if saved:
            break
        time.sleep(1)
    assert saved, "no playlist named Imported playlist"
    assert saved.get("songCount") == 1, f"expected only the 1 song that plays: {saved}"
    back()
    wait_for(text="Road trip")


def play():
    tap(text="Road trip")
    wait_for(text="Road trip")
    shot("08-playlist")
    # The playlist header is tall; scroll the song into view first.
    tap_node(scroll_to("Sine Song 1"))
    wait_for(desc="Pause", timeout=30)
    time.sleep(4)
    shot("09-playing")
    now = api("getNowPlaying").get("nowPlaying", {}).get("entry", [])
    assert now, "Navidrome didn't get a 'now playing' report"


def now_playing():
    tap(text="Sine Song 1", last=True)  # the mini player, below the list
    wait_for(text="Playing from")
    # Repeat the queue, so music is still playing when background playback is checked at the end.
    tap(desc="Repeat")
    time.sleep(2)
    shot("10-now-playing")
    assert find(desc="Share") is None, "the playing screen still has a Share button"
    # Tap the art for lyrics, then tap the lyrics to get the art back.
    tap(desc="Album art")
    wait_for(desc="Lyrics")
    shot("10b-lyrics")
    tap(desc="Lyrics")
    wait_for(desc="Album art")
    # Swipe up from the bottom of the screen for the queue.
    adb("shell", "input", "swipe", "540", "2150", "540", "1250", "350")
    wait_for(text="Save as playlist", contains=True)
    shot("11-queue")
    back()
    back()  # closes the playing screen


def auto_buttons():
    # What Android Auto (and the phone's media controls) get: favourite, shuffle, repeat, radio.
    out = adb("shell", "dumpsys", "media_session")
    with open(f"{OUT}/media-session.txt", "w") as f:
        f.write(out)
    for name in ("favourites", "Shuffle", "Repeat all", "Instant Mix"):
        assert name in out, f"{name!r} isn't among the media session's buttons"
    assert re.search(r"queueTitle=[^\n]*size=[1-9]", out), "the queue isn't shared with Android Auto"


def open_player():
    """Opens the playing screen from the mini player, whatever song it shows."""
    end = time.time() + 30
    n = None
    while n is None and time.time() < end:
        n = first(lambda: find(desc="Pause"), lambda: find(desc="Play"))
        if n is None:
            time.sleep(1.5)
    if n is not None:
        _, y1, _, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        y = (y1 + y2) // 2
    else:
        # Fall back to where the mini player sits: just above the bottom tabs.
        home = wait_for(text="Home")
        _, y1, _, y2 = map(int, re.findall(r"\d+", home.get("bounds")))
        y = (y1 + y2) // 2 - 228
        with open(f"{OUT}/no-mini-player.xml", "w") as f:
            f.write(adb("shell", "cat", "/sdcard/ui.xml"))
    adb("shell", "input", "tap", "300", str(y))
    wait_for(text="Playing from")


def song_menu():
    # The ⋯ sheet on the playing screen, like Tidal's.
    open_player()
    tap(desc="More")
    wait_for(text="Go to track radio")
    shot("12a-song-menu")
    tap(text="Save for later")
    wait_for(text="Saved for later: ", contains=True, timeout=20)
    saved = [p for p in api("getPlaylists")["playlists"]["playlist"] if p["name"] == "Saved for later"]
    assert saved and saved[0]["songCount"] == 1, f"no Saved for later playlist with the song: {saved}"
    tap(desc="More")
    tap(text="Credits")
    wait_for(text="Done")
    time.sleep(2)
    shot("12b-credits")
    tap(text="Done")
    tap(desc="More")
    tap_node(scroll_to("Block track", swipes=3))
    wait_for(text="Blocked \"", contains=True, timeout=15)
    shot("12c-blocked")
    back()  # closes the playing screen


def save_queue():
    # Save what's playing (the Road trip playlist) from the queue, as you would an Instant Mix.
    road_trip = next(p for p in api("getPlaylists")["playlists"]["playlist"] if p["name"] == "Road trip")
    open_player()
    tap(desc="Queue")
    tap(text="Save as playlist", contains=True)
    wait_for(text="Save as playlist")  # the save box's title (the queue's button has an icon and spaces)
    assert find(text="Road trip copy", contains=True) is not None, "the save box didn't suggest a name"
    shot("11b-save-queue")
    tap(text="Save")
    wait_for(text="Saved playlist", contains=True, timeout=30)
    shot("11c-queue-saved")
    saved = [p for p in api("getPlaylists")["playlists"]["playlist"] if p["name"] == "Road trip copy"]
    assert saved, "the queue wasn't saved as a playlist"
    assert saved[0]["songCount"] == road_trip["songCount"], f"saved {saved[0]['songCount']} of {road_trip['songCount']} songs"
    back()  # closes the playing screen


def swipe_to_queue():
    # Still on the Road trip playlist: swipe a song right to add it to the end of the queue.
    n = scroll_to("Sine Song 2")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    y = (y1 + y2) // 2
    adb("shell", "input", "swipe", "150", str(y), "800", str(y), "500")
    wait_for(text="Added to queue: Sine Song 2", timeout=15)
    shot("11d-swiped-to-queue")


def audiomuse_tab():
    tap(text="Mixes")
    wait_for(text="Instant Mix")
    shot("12-mixes")
    scroll_to("Song path")


def genres():
    tap(text="Search")
    wait_for(text="Browse genres")
    shot("13a-genres")
    tap(text="Ambient")
    wait_for(text="Shuffle Ambient")
    time.sleep(2)
    shot("13b-genre")
    back()


def search():
    tap(text="Search")
    tap(text="Songs, albums, artists")
    type_text("Noise")
    wait_for(text="Noise Song 1", timeout=20)
    adb("shell", "input", "keyevent", "111")
    shot("13-search")


def album_and_artist():
    tap(text="Collection")
    tap(text="Albums")
    tap_node(scroll_to("Square Album"))
    wait_for(desc="Instant Mix")
    time.sleep(2)
    shot("14-album")
    # Instant Mix opens the mix as a page and plays nothing until Play is pressed. Pause first,
    # so the queue can't move on by itself while we look.
    adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    time.sleep(2)

    def now_playing():
        out = adb("shell", "dumpsys", "media_session")
        return re.findall(r"description=([^\n]*)", out), re.findall(r"state=PlaybackState \{state=(\w+)", out)

    before = now_playing()
    tap(desc="Instant Mix")
    wait_for(text="Based on Square Album by", contains=True, timeout=20)
    wait_for(text="New mix")
    time.sleep(2)
    shot("14a-instant-mix-page")
    after = now_playing()
    assert before == after, f"opening the Instant Mix changed what's playing: {before} → {after}"
    adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PLAY")
    back()
    wait_for(desc="Instant Mix")
    tap(text="Other Artist")
    wait_for(text="Artist radio")
    time.sleep(2)
    shot("15-artist")
    back()
    back()
    back()


def dolby_album():
    # Keep what Navidrome reports for the Dolby songs, to see which details it gives away.
    with open(f"{OUT}/dolby-songs.json", "w") as f:
        json.dump(api("search3", "&query=Dolby&songCount=5&albumCount=0&artistCount=0"), f, indent=1)
    tap(text="Collection")
    tap(text="Albums")
    tap_node(scroll_to("Dolby Album"))
    wait_for(text="Dolby Digital Plus", timeout=40)
    time.sleep(1)
    shot("16a-dolby-album")
    back()
    back()


def settings_and_dark():
    tap(text="Home")
    tap(desc="Settings")
    wait_for(text="Navidrome")
    shot("17-settings")
    # Safety lives in Settings now.
    tap_node(scroll_to("Safety"))
    wait_for(text="This app never")
    shot("16-safety")
    back()
    time.sleep(1)
    settings_tab("Look")
    tap_node(scroll_to("Dark"))
    shot("17b-settings-dark")
    time.sleep(2)
    back()
    time.sleep(3)
    shot("18-home-dark")
    adb("shell", "input", "keyevent", "3")  # home: app goes to the background, icon should switch
    time.sleep(4)
    pkg = adb("shell", "dumpsys", "package", "app.navimuse")
    enabled = ""
    if "enabledComponents:" in pkg:
        enabled = re.split(r"disabledComponents:|\n\s*\n", pkg.split("enabledComponents:", 1)[1])[0]
    assert "LauncherDark" in enabled, "dark launcher icon wasn't switched on"
    shot("19-launcher")
    # Pressing Home puts the launcher in keyboard mode, which rings the selected app; a tap ends that.
    adb("shell", "input", "tap", "540", "1000")
    time.sleep(2)
    shot("19b-launcher-touch")



def earbud_tuning():
    """The page opens, a song plays with it on, and without the earbuds nothing is tuned."""
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Home")
    tap(desc="Settings")
    settings_tab("Playback")
    tap_node(scroll_to("Earbud tuning", swipes=14))
    tap(text="Tune my earbuds")
    wait_for(text="Waiting for WF-1000XM5", contains=True)
    tap(text="Rtings")
    time.sleep(1)
    shot("17c-earbud-tuning")
    assert find(text="On now", contains=True) is None, "it tuned something that isn't the earbuds"
    scroll_to("Bluetooth codec")
    scroll_to("Bluetooth settings")
    shot("17d-earbud-codec")
    back()
    back()
    tap(text="Collection")
    tap(text="Albums")
    tap_node(scroll_to("Square Album"))
    tap(text="Play")
    wait_for(desc="Pause", timeout=30)

    def position():
        out = adb("shell", "dumpsys", "media_session")
        return re.findall(r"state=PLAYING\(3\), position=(\d+)|state=3, position=(\d+)", out)

    time.sleep(4)
    first_look = position()
    shot("17e-playing-with-tuning-on")
    assert first_look, "no song is playing"
    # The song's own clock moves only when sound really goes out.
    adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    paused = adb("shell", "dumpsys", "media_session")
    at = [int(p) for p in re.findall(r"state=(?:PAUSED\(2\)|2), position=(\d+)", paused)]
    assert at and max(at) > 2000, f"the song didn't move on: {at}"
    adb("shell", "input", "keyevent", "KEYCODE_MEDIA_PLAY")


def downloads():
    # The emulator's network may count as mobile data, so let downloads use any connection.
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Home")
    tap(desc="Settings")
    settings_tab("Downloads")
    tap_node(scroll_to("Download on Wi-Fi only"))
    back()
    tap(text="Collection")
    tap(text="Albums")
    tap_node(scroll_to("Square Album"))
    tap(desc="Download")
    wait_for(desc="Remove download", timeout=90)
    shot("20-album-downloaded")
    back()
    back()
    tap(text="Downloads")
    wait_for(text="On this phone")
    shot("21-downloads")


def settings_tab(name):
    """Opens one of the tabs across the top of Settings; the row scrolls sideways for the later ones."""
    n = find(text=name)
    if n is None:
        anchor = first(lambda: find(text="General"), lambda: find(text="Playback"), lambda: find(text="Look"))
        _, y1, _, y2 = map(int, re.findall(r"\d+", anchor.get("bounds")))
        y = str((y1 + y2) // 2)
        adb("shell", "input", "swipe", "950", y, "150", y, "300")
        time.sleep(1)
        n = wait_for(text=name)
    tap_node(n)
    time.sleep(1)


def open_customize():
    """Settings → Look (colours, themes, styles)."""
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    # Collection's gear: Home may be scrolled down (an app style's sections), hiding its own.
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("Look")
    wait_for(text="Accent colour")


def customize():
    open_customize()
    shot("22a-customize")
    tap(desc="Pink")
    # Layout → Home: switch on Random songs.
    settings_tab("Layout")
    shot("22a2-layout-tab")
    tap_node(scroll_to("Random songs", swipes=12))
    # Player: a spinning record and a round play button (Share is off by default).
    settings_tab("Player")
    tap_node(scroll_to("Album art", swipes=6))
    tap(text="Spinning record")
    tap_node(scroll_to("Circle", swipes=6))
    tap_node(scroll_to("Open the playing screen", swipes=10))
    wait_for(text="Playing from")
    time.sleep(3)
    assert find(desc="Share") is None, "the share button is still on the playing screen"
    assert find(desc="Pause") is not None or find(desc="Play") is not None, "no play button"
    shot("22b-playing-customized")
    back()  # closes the playing screen
    # Mini player: floating.
    tap_node(scroll_to("Floating", swipes=6))
    time.sleep(1)
    shot("22c-customize-mini")
    back()  # Collection
    tap(text="Home")
    scroll_to("Random songs", swipes=10)
    time.sleep(2)
    shot("22d-home-customized")


def pixel(x, y):
    """The colour on screen at (x, y), from a raw screenshot (RGBA after a small header)."""
    raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, timeout=60).stdout
    w, h = struct.unpack("<II", raw[:8])
    off = len(raw) - w * h * 4 + (y * w + x) * 4
    return tuple(raw[off:off + 3])


def fine_tune():
    open_customize()
    settings_tab("Fine-tune")
    wait_for(text="Colours in dark mode")
    shot("22e-fine-tune")
    # Set the dark background to exactly #203040 with the hex box.
    # What the phone is busy with, every 3 seconds, while the colour picker opens.
    top_log = open(f"{OUT}/top-colour-picker.txt", "w")
    subprocess.Popen(["adb", "shell", "top", "-b", "-d", "3", "-n", "20", "-m", "12"], stdout=top_log, stderr=subprocess.STDOUT)
    tap(text="Background")
    time.sleep(2)
    shot("22e2-colour-picker")
    # The picker opens under the row, so the hex box can be below the mini player: scroll to it.
    tap_node(scroll_clear("Hex code"))
    adb("shell", "input", "keyevent", "123")  # end of the text
    for _ in range(6):
        adb("shell", "input", "keyevent", "67")  # delete
    type_text("203040")
    # Put the keyboard away so it can't cover the Use button.
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        back()
    tap_node(scroll_clear("Use"))
    time.sleep(2)
    shot("22f-fine-tune-background")
    samples = [pixel(1075, y) for y in (700, 1100, 1500)]
    hits = [p for p in samples if all(abs(a - b) <= 3 for a, b in zip(p, (0x20, 0x30, 0x40)))]
    assert len(hits) >= 2, f"the background isn't #203040: {samples}"
    # Back to normal for the rest of the test.
    tap_node(scroll_to("Reset fine-tuning", swipes=14))
    tap(text="Reset")
    time.sleep(1)
    back()


def auto_cache():
    # Songs played so far should be in the cache, and Clear cache should empty it.
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("Downloads")
    n = None
    for _ in range(10):
        n = find(text=" cached ·", contains=True)
        if n is not None:
            break
        adb("shell", "input", "swipe", "540", "1700", "540", "900", "400")
        time.sleep(1.5)
    assert n is not None, "no cache status in Settings → Downloads"
    count = int(re.match(r"(\d+)", n.get("text")).group(1))
    assert count >= 2, f"only {count} songs cached: {n.get('text')!r}"
    shot("21b-auto-cache")
    tap(text="Clear cache")
    wait_for(text="Cache cleared", contains=True, timeout=20)
    back()


NIGHT_DRIVE = {
    "name": "Night Drive", "id": "", "imported": True,
    "schemes": {
        "light": {"primary": "#A6005C", "onPrimary": "#FFFFFF", "secondaryContainer": "#FFDEA0",
                  "surface": "#FFF8FC", "onSurface": "#1F1826", "onSurfaceVariant": "#443A54",
                  "outline": "#766B87", "surfaceContainer": "#F2E6F5", "surfaceContainerHigh": "#ECDFF0"},
        "dark": {"primary": "#FF2E92", "onPrimary": "#4A0028", "secondaryContainer": "#593D00",
                 "surface": "#150F1C", "onSurface": "#EEE3F5", "onSurfaceVariant": "#CBBEDD",
                 "outline": "#9186A6", "surfaceContainerLow": "#1A1424", "surfaceContainer": "#1F1829",
                 "surfaceContainerHigh": "#2A2235", "surfaceContainerHighest": "#352C41"},
    },
}


def symfonium_theme():
    # Serve a Symfonium-format colour theme from this machine (the emulator sees it as 10.0.2.2).
    os.makedirs("theme-site", exist_ok=True)
    with open("theme-site/night-drive.json", "w") as f:
        json.dump(NIGHT_DRIVE, f)
    server = subprocess.Popen(["python3", "-m", "http.server", "8088", "--directory", "theme-site"],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(2)
        adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
        time.sleep(2)
        open_customize()
        tap_node(scroll_to("Import link", swipes=12))
        wait_for(text="Import from a link")
        tap(text="styles.symfonium.app/styles", contains=True)
        type_text("http://10.0.2.2:8088/night-drive.json")
        tap(text="Import")
        wait_for(text="Night Drive", timeout=30)
        time.sleep(2)
        shot("23-theme-imported")
        back()
        tap(text="Home")
        time.sleep(2)
        shot("24-home-night-drive")
    finally:
        server.terminate()


NOW_PLAYING_STYLE = {
    "name": "Smoke Combo", "type": "nowplaying", "version": 1,
    "style": json.dumps({
        "compactConfiguration": {
            "floating": True, "playerCornerRadius": 50, "swipeToSkip": True,
            "playerMargins": {"horizontal": 8, "bottom": 4}, "thumbnailRoundedCorners": 50,
            "title": {"text": 100, "customText": "Mini %title%"},
        },
        "portraitConfiguration": {
            "coverArtRoundedCornerPercent": 50, "sliderSize": 1.3, "sliderShowTimes": 1,
            "controlsOrder": [10, 11, 20, 30],
            "controlText1": {"text": 100, "style": 2, "size": 1.4, "customText": "Styled %title%"},
            "controlText2": {"text": 100, "color": 1, "customText": "%artist%{ · %album%}{ (%year%)}"},
            "topBarTitle": {"text": 100, "customText": "{Up next: %next.title%}"},
        },
    }),
}

APP_STYLE = {
    "name": "Smoke App", "type": "application", "version": 1,
    "style": json.dumps({"i": {
        "home.rows": "s:shortcut;q:recentalbums;q:lastplayedalbums;q:favoritesongs",
        "home.rows.hidden": "",
        "home.shortcuts": "playlists;artists;settings",
        "library.shortcuts": "artists;realalbums;playlists",
        "library.page.configuration": json.dumps({"gridColumns": 2}),
        "overview.row.q:recentalbums": json.dumps({"headerVisible": True, "headerCustomText": "Fresh in", "dataItemCount": 20}),
        "overview.row.q:lastplayedalbums": json.dumps({"headerVisible": True, "headerCustomText": "Jump back in"}),
    }}),
}


def import_link(url):
    """Imports a style from a link in Settings → Look, then goes back to Home."""
    open_customize()
    tap_node(scroll_to("Import link", swipes=12))
    wait_for(text="Import from a link")
    tap(text="styles.symfonium.app/styles", contains=True)
    type_text(url)
    tap(text="Import")
    time.sleep(3)
    back()
    tap(text="Home")


def symfonium_styles():
    with open("theme-site/smoke-combo.json", "w") as f:
        json.dump(NOW_PLAYING_STYLE, f)
    with open("theme-site/smoke-app.json", "w") as f:
        json.dump(APP_STYLE, f)
    server = subprocess.Popen(["python3", "-m", "http.server", "8088", "--directory", "theme-site"],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(2)
        import_link("http://10.0.2.2:8088/smoke-app.json")
        time.sleep(3)
        scroll_to("Fresh in")
        time.sleep(2)
        shot("25-home-app-style")
        import_link("http://10.0.2.2:8088/smoke-combo.json")
        wait_for(text="Mini ", contains=True, timeout=20)
        shot("26-mini-player-style")
        tap(text="Mini ", contains=True)
        wait_for(text="Styled ", contains=True, timeout=20)
        time.sleep(2)
        shot("27-now-playing-style")
        back()
    finally:
        server.terminate()


def moods():
    """Discover's mood tiles: Chill opens a mix (from the test library's Ambient album) that plays."""
    tap(text="Home")
    for _ in range(3):  # back to the top of Home
        adb("shell", "input", "swipe", "540", "700", "540", "1800", "300")
    tap_node(scroll_clear("Chill", swipes=8))
    wait_for(text="New mix")
    wait_for(text="From your genres: Ambient")
    shot("13c-mood-chill")
    tap(text="Play")
    time.sleep(3)
    out = adb("shell", "dumpsys", "media_session")
    assert "Noise Song" in out, "the Chill mix didn't start playing"
    tap(text="New mix")
    wait_for(text="From your genres: Ambient")
    back()
    # Leave Home at the top again: later steps open Settings from the gear up there.
    for _ in range(4):
        adb("shell", "input", "swipe", "540", "700", "540", "1800", "300")


def unplayable_switches():
    """A song the phone can't play as sent (a WMA file) switches by itself to a form that plays."""
    # Send original files on any network, so the WMA itself comes first.
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("Playback")
    # If a random mix already ran into the WMA song, forget that so this check starts fresh.
    forget = find(text="Forget")
    if forget is not None:
        tap_node(forget)
    tap(text="Streaming on mobile data")
    tap(text="Original")
    back()
    tap(text="Search")
    box = first(lambda: find(text="Vanished"), lambda: find(text="Sine Song 4"), lambda: find(text="Noise"),
                lambda: find(text="Songs, albums, artists"))
    tap_node(box)
    adb("shell", "input", "keyevent", "123")  # end of the text
    for _ in range(12):
        adb("shell", "input", "keyevent", "67")  # delete
    type_text("Odd")
    wait_for(text="Odd Song 1", timeout=20)
    adb("shell", "input", "keyevent", "111")
    tap(text="Odd Song 1")
    # The player says what it did, then plays on.
    note = None
    for _ in range(15):
        root = dump()
        note = next((x.get("text") for x in root.iter("node") if "playing as MP3" in x.get("text", "")), None)
        if note:
            break
        time.sleep(1)
    shot("15b-unplayable-switched")
    assert note and "the original WMA" in note, "no note that the WMA song switched to MP3"
    print(f"  note: {note}", flush=True)
    time.sleep(4)
    out = adb("shell", "dumpsys", "media_session")
    # Newer Android writes "state=PLAYING(3)", older "state=3".
    assert "Odd Song 1" in out and re.search(r"state=(PLAYING\()?3\b", out), "the WMA song isn't playing after switching"
    # Back to the usual quality on mobile data.
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(1)
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("Playback")
    tap(text="Streaming on mobile data")
    tap(text="Normal (192 kbps)")
    back()


def missing_song_skips():
    """A song Navidrome lists but whose file is gone: the app says so, without trying every format."""
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Search")
    box = first(lambda: find(text="Noise"), lambda: find(text="Songs, albums, artists"))
    tap_node(box)
    adb("shell", "input", "keyevent", "123")  # end of the text
    for _ in range(12):
        adb("shell", "input", "keyevent", "67")  # delete
    type_text("Vanished")
    wait_for(text="Vanished Track", timeout=20)
    adb("shell", "input", "keyevent", "111")
    tap(text="Vanished Track")
    note = None
    switched = None
    for _ in range(20):
        root = dump()
        texts = [x.get("text", "") for x in root.iter("node")]
        note = next((t for t in texts if "can't find its file" in t), None)
        switched = switched or next((t for t in texts if "Vanished" in t and ("playing as" in t or "in any form" in t)), None)
        if note:
            break
        time.sleep(1)
    shot("15c-missing-song")
    assert note, "no note that Navidrome can't find the song's file"
    assert "Vanished Track" in note, f"the note doesn't name the song: {note}"
    assert not switched, f"it tried other formats for a missing file: {switched}"
    print(f"  note: {note}", flush=True)


def ghost_songs():
    """The song whose file is gone is now a ghost song: listed in Settings, and found again by
    looking through the whole library after being taken off the list."""
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("Playback")
    tap_node(scroll_to("Ghost songs (2)"))
    wait_for(text="Vanished Track")
    assert find(text="Faded Track") is not None, "the song the import found wouldn't play isn't a ghost"
    time.sleep(1)
    shot("15e-ghost-songs")
    tap(text="Not a ghost")
    time.sleep(1)
    tap(text="Not a ghost")
    wait_for(text="No ghost songs", contains=True)
    tap(text="Look for them")
    wait_for(text="Checked all", contains=True, timeout=120)
    status = find(text="Checked all", contains=True).get("text", "")
    print(f"  {status}", flush=True)
    assert find(text="Vanished Track") is not None, f"looking through the library didn't find the ghost song: {status}"
    assert find(text="Faded Track") is not None, f"looking through the library didn't find the other ghost: {status}"
    shot("15f-ghost-scan")
    back()  # Settings
    back()  # Collection


def trash_and_put_back():
    """Set up the music share, find the single + album duplicate, move the single to the Trash on
    the share, then put it back: the file really moves, and nothing is deleted."""
    single = "music/Twin Artist/Twin Tune - Single/01.mp3"
    trashed = "music/_Trash/Twin Artist/Twin Tune - Single/01.mp3"
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Collection")
    tap(desc="Settings")
    settings_tab("General")
    scroll_to("NAS address")
    # The NAS address starts as the Navidrome server's (10.0.2.2 here).
    assert find(text="10.0.2.2", contains=True) is not None, "the NAS address didn't start as Navidrome's"
    # Typed the way people do: the NAS address again in Share, the share's path in Folder.
    # Test works out that the share is "music" and saves that.
    fill("Share", "smb://10.0.2.2", shows="smb://10.0.2.2")
    fill("Folder in the share (optional)", "/music", shows="/music")
    fill("SMB username", "smoke", shows="smoke")
    hide_keyboard()
    tap_node(scroll_to("SMB password"))
    time.sleep(0.5)
    type_text("smbpass")
    hide_keyboard()
    time.sleep(1)
    tap_node(scroll_to("Test"))
    works = wait_for(text="Works: found", contains=True, timeout=60)
    print(f"  {works.get('text')}", flush=True)
    assert 'Share "music"' in works.get("text"), "Test didn't sort out the share's name"
    # The Test result can run a few lines and push Save below the player: bring it up first.
    adb("shell", "input", "swipe", "540", "1500", "540", "900", "400")
    time.sleep(1)
    tap(text="Save", last=True)
    time.sleep(1)
    settings_tab("Playback")
    tap_node(scroll_to("Duplicates"))
    wait_for(text="Single and album version", timeout=90)
    time.sleep(1)
    shot("15g-duplicates")
    # The single is listed after the album copy marked Keep: its Trash button is the last.
    tap(desc="Move this copy to the Trash", last=True)
    wait_for(text="Move to Trash?")
    tap(text="Move to Trash", last=True)
    for _ in range(30):
        if os.path.exists(trashed):
            break
        time.sleep(1)
    assert os.path.exists(trashed), "the single wasn't moved into the Trash on the share"
    assert not os.path.exists(single), "the single is still where it was"
    assert os.path.exists("music/_Trash/.ndignore"), "the Trash has no .ndignore, so Navidrome would list it"
    back()  # Settings
    tap_node(scroll_to("Trash"))
    wait_for(text="Put back", timeout=60)
    shot("15h-trash")
    # Opening the Trash emptied the song that had been there 40 days; the one just moved stays.
    old = "music/_Trash/Old Artist/Old Album/01.mp3"
    assert not os.path.exists(old), "the song 40 days in the Trash wasn't deleted"
    assert not os.path.exists("music/_Trash/Old Artist"), "its emptied folders weren't removed"
    assert find(text="deleted for good in", contains=True) is not None, "the Trash doesn't say when songs go"
    tap(text="Put back")
    wait_for(text="The Trash is empty.", timeout=60)
    assert os.path.exists(single) and not os.path.exists(trashed), "Put back didn't put the single back"
    back()  # Settings
    back()  # Collection


def more_for(title):
    """The ⋯ button on the row showing [title]."""
    row = wait_for(text=title)
    y = sum(map(int, re.findall(r"\d+", row.get("bounds"))[1::2])) // 2
    mores = [n for n in dump().iter("node") if n.get("content-desc") == "More"]
    assert mores, f"no ⋯ buttons next to {title!r}"
    return min(mores, key=lambda n: abs(sum(map(int, re.findall(r"\d+", n.get("bounds"))[1::2])) // 2 - y))


def share_answers():
    import socket
    try:
        with socket.create_connection(("127.0.0.1", 445), timeout=2):
            return True
    except OSError:
        return False


def app_on_top():
    out = adb("shell", "dumpsys", "activity", "activities")
    return any("app.navimuse" in line for line in out.splitlines() if "ResumedActivity" in line)


def trash_while_away():
    """Away from home (the share doesn't answer), a deleted song is hidden and waits; back home,
    opening the app moves it to the Trash on the share, and Put back brings it back."""
    song_file = "music/Test Artist/Sine Album/04.mp3"
    trashed = "music/_Trash/Test Artist/Sine Album/04.mp3"
    subprocess.run(["docker", "stop", "samba"], check=True, timeout=90, capture_output=True)
    try:
        assert not share_answers(), "the share still answers after stopping it"
        adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
        time.sleep(2)
        tap(text="Search")
        box = first(lambda: find(text="Vanished"), lambda: find(text="Noise"), lambda: find(text="Songs, albums, artists"))
        tap_node(box)
        adb("shell", "input", "keyevent", "123")  # end of the text
        for _ in range(12):
            adb("shell", "input", "keyevent", "67")  # delete
        type_text("Sine Song 4")
        wait_for(text="Sine Song 4", timeout=20)
        hide_keyboard()
        tap_node(more_for("Sine Song 4"))
        tap_node(scroll_to("Move to Trash", swipes=3))
        wait_for(text="Move to Trash?")
        tap(text="Move to Trash", last=True)
        note = wait_for(text="next time you're on home Wi-Fi", contains=True, timeout=40)
        print(f"  {note.get('text')}", flush=True)
        shot("15i-trash-queued")
        # The search box takes focus back after the dialog: keyboard away, so the tabs show.
        hide_keyboard()
        assert os.path.exists(song_file) and not os.path.exists(trashed), "the file moved while the share was away"
        tap(text="Collection")
        tap(desc="Settings")
        settings_tab("Playback")
        assert scroll_to("1 song waiting to move there next time you're on home Wi-Fi.") is not None
        tap_node(scroll_to("Trash"))
        wait_for(text="Waiting for home Wi-Fi (1)", timeout=30)
        assert find(text="Sine Song 4") is not None, "the waiting song isn't on the Trash page"
        wait_for(text="Can't reach your NAS from here", contains=True, timeout=30)
        shot("15j-trash-waiting")
    finally:
        hide_keyboard()
        subprocess.run(["docker", "start", "samba"], check=True, timeout=90, capture_output=True)
        for _ in range(60):
            if share_answers():
                break
            time.sleep(1)
        time.sleep(3)  # Samba up and taking logins
    # Back home: the app opens and moves it. Out of sight first, for sure: a slow emulator can
    # miss a Home press, and then opening the app again doesn't count as coming back.
    for _ in range(5):
        adb("shell", "input", "keyevent", "3")  # Home
        time.sleep(3)
        if not app_on_top():
            break
    assert not app_on_top(), "the app didn't go to the background"
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    for _ in range(60):
        if os.path.exists(trashed):
            break
        time.sleep(1)
    assert os.path.exists(trashed) and not os.path.exists(song_file), "back home, the waiting song wasn't moved to the Trash"
    wait_for(text="Put back", timeout=60)
    assert find(text="Waiting for home Wi-Fi (1)") is None, "the song still shows as waiting after it moved"
    shot("15k-trash-moved-at-home")
    tap(text="Put back")
    wait_for(text="The Trash is empty.", timeout=60)
    assert os.path.exists(song_file) and not os.path.exists(trashed), "Put back didn't put it back"
    back()  # Settings
    back()  # Collection


ND_AUTH = "u=admin&p=secret123&v=1.16.1&c=smoke&f=json"


def nd(method, **params):
    q = urllib.parse.urlencode(params)
    with urllib.request.urlopen(f"http://localhost:4533/rest/{method}?{q}&{ND_AUTH}", timeout=30) as r:
        return json.load(r)["subsonic-response"]


def nd_song_titles(query):
    found = nd("search3", query=query, songCount=20, artistCount=0, albumCount=0)
    return [s.get("title") for s in found.get("searchResult3", {}).get("song", [])]


def nd_quick_scan():
    nd("startScan")
    time.sleep(2)
    for _ in range(60):
        if not nd("getScanStatus").get("scanStatus", {}).get("scanning"):
            return
        time.sleep(2)


def delete_ghosts():
    """A song's file moved away with no Navidrome scan since (so its Missing Files page is empty):
    it won't play, so it's a ghost. Deleted from the Ghost songs page, one picked by hand and the
    rest with Delete all: Navidrome's quick scan drops them, and no file is deleted."""
    song_file = "music/Test Artist/Sine Album/04.mp3"
    aside = "sine-song-4-moved-away.mp3"
    os.replace(song_file, aside)
    try:
        assert "Sine Song 4" in nd_song_titles("Sine Song 4"), "Navidrome dropped the song with no scan"
        adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
        time.sleep(2)
        tap(text="Collection")
        tap(desc="Settings")
        settings_tab("Playback")
        row = None
        for _ in range(8):
            row = find(text="Ghost songs", contains=True)
            if row is not None:
                break
            adb("shell", "input", "swipe", "540", "1700", "540", "700", "400")
            time.sleep(1)
        assert row is not None, "no Ghost songs row in Settings"
        tap_node(row)
        tap(text="Look for them")
        wait_for(text="Checked all", contains=True, timeout=180)
        wait_for(text="Sine Song 4", timeout=20)
        shot("15l-ghosts-to-delete")
        # One picked by hand.
        tap(text="Sine Song 4")
        tap(text="Delete (1)")
        wait_for(text="Delete this ghost song?")
        shot("15m-delete-ghost-dialog")
        tap(text="Delete", last=True)
        note = wait_for(text="Deleted 1 ghost song", contains=True, timeout=240)
        print(f"  {note.get('text')}", flush=True)
        assert "dropped by Navidrome's scan" in note.get("text", ""), "the deleted ghost wasn't dropped by Navidrome's scan"
        assert "Sine Song 4" not in nd_song_titles("Sine Song 4"), "Navidrome still lists the deleted ghost"
        assert find(text="Sine Song 4") is None, "the deleted ghost is still on the Ghost songs list"
        # The rest at once.
        tap(text="Delete all", contains=True)
        wait_for(text="ghost song", contains=True)
        tap(text="Delete", last=True)
        wait_for(text="No ghost songs", contains=True, timeout=240)
        shot("15n-ghosts-deleted")
    finally:
        # The file comes back (it was only moved), and Navidrome lists it again.
        if os.path.exists(aside):
            os.replace(aside, song_file)
        nd_quick_scan()
    for _ in range(30):
        if "Sine Song 4" in nd_song_titles("Sine Song 4"):
            break
        time.sleep(2)
    assert "Sine Song 4" in nd_song_titles("Sine Song 4"), "the song didn't come back after its file did"
    back()  # Settings
    back()  # Collection


def playlist_ids(name):
    return [p["id"] for p in api("getPlaylists").get("playlists", {}).get("playlist", []) if p.get("name") == name]


def long_press(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "900")


def deleted_on_purpose(playlist_id):
    """The workflow's log check lets through deletePlaylist for these ids only."""
    with open(f"{OUT}/deleted-playlists.txt", "a") as f:
        f.write(playlist_id + "\n")


def delete_playlist():
    """Delete one of your playlists (held in the list), Undo it, delete it again from its page,
    then restore it from Recently deleted: same name, same songs. Its songs are never touched."""
    name = "Old Road Trip"
    songs = [s["id"] for s in api("search3", "&query=Noise&songCount=3&artistCount=0&albumCount=0")["searchResult3"]["song"]][:3]
    api("createPlaylist", "&" + urllib.parse.urlencode([("name", name)] + [("songId", i) for i in songs]))
    first = playlist_ids(name)
    assert len(first) == 1, f"couldn't make the test playlist: {first}"
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    tap(text="Collection")
    tap(text="Playlists")
    # Held in the list.
    deleted_on_purpose(first[0])
    long_press(scroll_clear(name))
    wait_for(text=f'Delete "{name}"?')
    shot("15o-delete-playlist-dialog")
    tap(text="Delete", last=True)
    wait_for(text=f'Deleted "{name}"', contains=True, timeout=30)
    shot("15p-playlist-deleted")
    assert not playlist_ids(name), "the playlist is still in Navidrome after deleting it"
    tap(text="Undo")
    wait_for(text=f'Restored "{name}"', contains=True, timeout=30)
    again = playlist_ids(name)
    assert len(again) == 1, f"Undo didn't bring the playlist back: {again}"
    got = [s["id"] for s in api("getPlaylist", f"&id={again[0]}")["playlist"].get("entry", [])]
    assert got == songs, f"the restored playlist has other songs: {got} vs {songs}"
    # From its own page.
    deleted_on_purpose(again[0])
    tap_node(scroll_clear(name))
    wait_for(desc="Delete playlist")  # the button next to Copy
    tap(desc="More")
    tap(text="Delete playlist")  # and in the ⋯ menu
    wait_for(text=f'Delete "{name}"?')
    tap(text="Delete", last=True)
    wait_for(text=f'Deleted "{name}"', contains=True, timeout=30)
    assert not playlist_ids(name), "the playlist is still in Navidrome after deleting it from its page"
    # Restored from Recently deleted.
    # The last row, just above the mini player (the list can't scroll it any higher).
    tap_node(scroll_to("Recently deleted (1)"))
    wait_for(text=name)
    shot("15q-recently-deleted")
    tap(text="Restore")
    wait_for(text="No deleted playlists.", timeout=30)
    back_again = playlist_ids(name)
    assert len(back_again) == 1, f"Restore didn't bring the playlist back: {back_again}"
    got = [s["id"] for s in api("getPlaylist", f"&id={back_again[0]}")["playlist"].get("entry", [])]
    assert got == songs, f"the restored playlist has other songs: {got} vs {songs}"
    for i in songs:
        assert api("getSong", f"&id={i}").get("song"), f"song {i} is gone after deleting a playlist"
    back()  # Playlists
    back()  # Collection


def repeat_mode():
    out = adb("shell", "dumpsys", "media_session")
    return "one" if "Repeat one" in out else "all" if "Repeat all" in out else "off"


def autoplay_radio():
    """The WMA song from search is a queue of one: with repeat off, radio is added after it."""
    adb("shell", "am", "start", "-n", "app.navimuse/.MainActivity")
    time.sleep(2)
    open_player()
    try:
        for _ in range(3):
            if repeat_mode() == "off":
                break
            tap(desc="Repeat")
            time.sleep(1.5)
        assert repeat_mode() == "off", "couldn't turn repeat off"
        tap(desc="Queue")
        wait_for(text="Autoplay", timeout=40)
        time.sleep(1)
        shot("15d-autoplay-queue")
        out = adb("shell", "dumpsys", "media_session")
        sizes = [int(n) for n in re.findall(r"queueTitle=[^\n]*size=(\d+)", out)]
        print(f"  queue sizes: {sizes}", flush=True)
        assert any(n > 1 for n in sizes), f"nothing was added after the single: {sizes}"
    finally:
        # Whatever happened: repeat back on (later checks expect music to keep playing), and out
        # of the queue and the playing screen, so the next checks start from the tabs.
        for _ in range(3):
            if repeat_mode() == "all":
                break
            n = find(desc="Repeat")
            if n is None:
                back()
                time.sleep(1)
                continue
            tap_node(n)
            time.sleep(1.5)
        for _ in range(3):
            if find(text="Home") is not None:
                break
            back()
            time.sleep(1)


def background_playback():
    # Music should keep playing with the app in the background.
    out = adb("shell", "dumpsys", "media_session")
    assert "state=PLAYING" in out or "state=3" in out, "media session isn't playing in the background"


ok = True
# Just the steps whose name matches this (signing in always runs); empty: all of them.
ONLY = os.environ.get("SMOKE_ONLY", "")
for name, fn in [
    ("log in", login),
    ("collection", library),
    ("keep a copy of an _automatic playlist", keep_copy),
    ("a new playlist filled from its title", playlist_from_title),
    ("import a pasted song list", import_list),
    ("play a song + now-playing report", play),
    ("now playing screen and queue", now_playing),
    ("Android Auto buttons: favourite, shuffle, repeat, radio", auto_buttons),
    ("song menu: save for later, credits, block", song_menu),
    ("save the queue as a playlist", save_queue),
    ("swipe a song right to add it to the queue", swipe_to_queue),
    ("Mixes tab", audiomuse_tab),
    ("genres", genres),
    ("moods in Discover", moods),
    ("search", search),
    ("album and artist pages", album_and_artist),
    ("Dolby badge on a Dolby album", dolby_album),
    ("a song whose file is gone on the server is skipped with a note", missing_song_skips),
    ("ghost songs: listed, and found by looking through the library", ghost_songs),
    ("duplicates: move a copy to the Trash on the share, then put it back", trash_and_put_back),
    ("away from home: a deleted song waits, then moves to the Trash at home", trash_while_away),
    ("delete ghost songs: one picked, then all; Navidrome's scan drops them", delete_ghosts),
    ("delete a playlist: Undo, delete from its page, restore from Recently deleted", delete_playlist),
    ("a song the phone can't play switches by itself", unplayable_switches),
    ("autoplay radio after the last song", autoplay_radio),
    ("safety, settings, dark mode + dark icon", settings_and_dark),
    ("earbud tuning page", earbud_tuning),
    ("download an album for offline play", downloads),
    ("auto cache: played songs kept, then cleared", auto_cache),
    ("customize look and layout", customize),
    ("import a Symfonium colour theme", symfonium_theme),
    ("import Symfonium app and now-playing styles", symfonium_styles),
    ("background playback", background_playback),
    # Last, so if it ever freezes the phone again the other checks have already run.
    ("fine-tune: exact background colour", fine_tune),
]:
    if ONLY and name != "log in" and not re.search(ONLY, name):
        continue
    ok = step(name, fn) and ok

# The phone's logs, if it still answers.
for name, args in [("logcat-crash.txt", ("logcat", "-d", "-b", "crash")), ("logcat-app.txt", None)]:
    try:
        if args is None:
            pid = adb("shell", "pidof", "app.navimuse", timeout=20).strip()
            args = ("logcat", "-d", f"--pid={pid}") if pid else ("logcat", "-d", "-t", "3000")
        with open(f"{OUT}/{name}", "w") as f:
            f.write(adb(*args, timeout=60))
    except Exception as log_error:  # noqa: BLE001
        print(f"(couldn't save {name}: {log_error})", flush=True)
with open(f"{OUT}/results.txt", "w") as f:
    f.write("\n".join(results) + "\n")
print("\n".join(results))
sys.exit(0 if ok else 1)
