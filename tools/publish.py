#!/usr/bin/env python3
"""Uploads the APKs that tools/release.sh has built, which offers them to everyone who has the app."""
import hashlib
import json
import os
import pathlib
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "app/build/outputs/release"


def update_url():
    lines = (ROOT / "gradle.properties").read_text().splitlines()
    saved = next(line.partition("=")[2] for line in lines if line.startswith("updateUrl="))
    # Gradle, which builds the address into the app, looks here first as well.
    url = os.environ.get("ORG_GRADLE_PROJECT_updateUrl", saved)
    return url or sys.exit("Set updateUrl in gradle.properties and run tools/release.sh.")


def published(url):
    """What the server offers now, or None if that is nothing yet."""
    try:
        with urllib.request.urlopen(url, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        sys.exit(f"{url} answers with HTTP {error.code}.")
    except (OSError, ValueError) as error:
        sys.exit(f"{url} doesn't work: {error}")


def upload(files, destination):
    # rsync gives a file its name once it is complete.
    command = ["rsync", "--times", "--chmod=F644", "--info=progress2", *files, destination]
    if subprocess.run(command).returncode != 0:
        sys.exit("The upload failed. Nobody is offered the new version yet.")


def main():
    if len(sys.argv) != 2:
        sys.exit("Usage: tools/publish.py user@updates.example.com:/srv/updates/xvplayer")
    destination = sys.argv[1].rstrip("/") + "/"
    description = OUTPUT / "update.json"
    if not description.exists():
        sys.exit("There is no update.json. Set updateUrl in gradle.properties and run tools/release.sh.")
    new = json.loads(description.read_text())
    apks = [OUTPUT / file["url"] for file in new["files"].values()]
    for apk, file in zip(apks, new["files"].values()):
        if hashlib.sha256(apk.read_bytes()).hexdigest() != file["sha256"]:
            sys.exit(f"{apk.name} has changed since tools/release.sh built it.")

    url = update_url()
    old = published(url)
    if old and old != new and old["versionCode"] >= new["versionCode"]:
        sys.exit(
            f"The server already offers {old['versionName']} ({old['versionCode']}). "
            "Raise versionCode and versionName and run tools/release.sh."
        )

    upload(apks, destination)
    upload([description], destination)

    if published(url) != new:
        sys.exit(f"Uploaded, but {url} doesn't offer it. Is {destination} the right folder?")
    for file in new["files"].values():
        address = urllib.parse.urljoin(url, file["url"])
        request = urllib.request.Request(address, method="HEAD")
        with urllib.request.urlopen(request, timeout=20) as response:
            if int(response.headers["Content-Length"]) != file["size"]:
                sys.exit(f"Uploaded, but {address} has the wrong size.")
    print(f"XvPlayer {new['versionName']} ({new['versionCode']}) is now offered at {url}")


main()
