#################################################################################
#  Copyright (c) 2026 Contributors to the Eclipse Foundation
#
#  See the NOTICE file(s) distributed with this work for additional
#  information regarding copyright ownership.
#
#  This program and the accompanying materials are made available under the
#  terms of the Apache License, Version 2.0 which is available at
#  https://www.apache.org/licenses/LICENSE-2.0.
#
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
#  WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
#  License for the specific language governing permissions and limitations
#  under the License.
#
#  SPDX-License-Identifier: Apache-2.0
#  Assisted-By: Claude Code (claude-opus-5-5)
#################################################################################

"""MkDocs hook that builds the changelog page from the GitHub releases of the repository.

The release notes live on GitHub Releases, written by the release workflow, so this hook
fetches them at build time and renders ``changelog/index.md``: newest first, one section
per release, with pull request links, ``@user`` mentions and compare links turned into links,
and the notes' own headings turned into bold lines below the release heading. Nothing has to be copied by
hand; the docs workflow rebuilds the site on every release.

Settings (environment variables):

* ``GITHUB_TOKEN``: optional, raises the GitHub API rate limit (set in GitHub Actions).
* ``TX_DOCS_OFFLINE=1``: skip the download, for example when building without network.

On the landing page it also shows the major release (the highest version) and the release that
GitHub marks as Latest, and sets the image tag of the copy-paste snippets (``tractusx/edc-*:<version>``)
to that Latest release.

If the releases cannot be fetched, the page links to GitHub Releases instead and the build
goes on, so a GitHub outage never breaks the documentation build; the snippets then keep the
version written in ``docs/index.md``.
"""

from __future__ import annotations

import json
import logging
import os
import re
import urllib.error
import urllib.request

from mkdocs.structure.files import File, Files

REPO = "eclipse-tractusx/tractusx-edc"
CHANGELOG = "changelog/index.md"
# The landing page shows the major and the latest release as chips in place of this marker.
HOME = "index.md"
LATEST_MARKER = "<!-- latest-release -->"
RELEASES_URL = f"https://github.com/{REPO}/releases"
API_URL = f"https://api.github.com/repos/{REPO}/releases?per_page=100&page={{page}}"
LATEST_API_URL = f"https://api.github.com/repos/{REPO}/releases/latest"
MAX_PAGES = 5

log = logging.getLogger("mkdocs.hooks.release_notes")

_PULL = re.compile(rf"(?<![(\[<])https://github\.com/{re.escape(REPO)}/pull/(\d+)")
_COMPARE = re.compile(rf"(?<![(\[<])(https://github\.com/{re.escape(REPO)}/compare/([\w.\-]+\.\.\.[\w.\-]+))")
_MENTION = re.compile(r"(?<![\w/@\[`])@([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))(?![\w-])")
_HEADING = re.compile(r"^#{1,6}[ \t]+(.+?)[ \t]*#*[ \t]*$", re.M)
# Image references in the landing page snippets, such as tractusx/edc-runtime-memory:0.13.0.
_IMAGE_TAG = re.compile(r"(tractusx/edc-[a-z0-9-]+:)v?\d+(?:\.\d+)+\b")


def _get(url: str):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "tractusx-edc-docs"}
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def _fetch_releases() -> list[dict]:
    releases: list[dict] = []
    for page in range(1, MAX_PAGES + 1):
        batch = _get(API_URL.format(page=page))
        releases += batch
        if len(batch) < 100:
            break
    return [r for r in releases if not r.get("draft")]


def _render_body(body: str) -> str:
    body = (body or "").replace("\r\n", "\n").strip()
    if not body:
        return "_No release notes._"
    # The notes' own headings ("What's Changed", "Bugfixes", ...) become bold lines, so that
    # "On this page" lists one entry per release.
    body = _HEADING.sub(lambda m: f"**{m.group(1)}**\n", body)
    body = _PULL.sub(lambda m: f"[#{m.group(1)}]({m.group(0)})", body)
    body = _COMPARE.sub(lambda m: f"[{m.group(2)}]({m.group(1)})", body)
    body = _MENTION.sub(lambda m: f"[@{m.group(1)}](https://github.com/{m.group(1)})", body)
    return body


def _page(releases: list[dict]) -> str:
    lines = [
        "# Changelog",
        "",
        "Every release of Tractus-X EDC with its release notes, newest first. This page is generated from",
        f"[GitHub Releases]({RELEASES_URL}) when the documentation is built. Before you upgrade, read the",
        "[migration guides](../migration/index.md) and the [upgrade procedure](../deployment/upgrades.md).",
        "",
    ]
    if not releases:
        lines += [
            '!!! info "Release notes not available in this build"',
            "",
            f"    The release notes could not be loaded. See them on [GitHub Releases]({RELEASES_URL}).",
            "",
        ]
        return "\n".join(lines)

    releases = sorted(releases, key=lambda r: r.get("published_at") or "", reverse=True)
    lines += ["| Release | Published |", "|---|---|"]
    for release in releases:
        tag = release["tag_name"]
        kind = " (pre-release)" if release.get("prerelease") else ""
        anchor = re.sub(r"[^a-z0-9-]", "", tag.lower().replace(".", ""))
        lines.append(f"| [{tag}](#{anchor}){kind} | {(release.get('published_at') or '')[:10]} |")
    lines.append("")
    for release in releases:
        tag = release["tag_name"]
        anchor = re.sub(r"[^a-z0-9-]", "", tag.lower().replace(".", ""))
        title = release.get("name") or tag
        meta = [f"Published {(release.get('published_at') or '')[:10]}"]
        if release.get("prerelease"):
            meta.append("pre-release")
        meta.append(f"[on GitHub]({release['html_url']})")
        lines += [
            f"## {title} {{ #{anchor} }}",
            "",
            " · ".join(meta),
            "",
            _render_body(release.get("body", "")),
            "",
        ]
    return "\n".join(lines) + "\n"


_major: dict | None = None
_latest: dict | None = None


def _version_key(tag: str) -> tuple[int, ...] | None:
    """(0, 13, 0) for "0.13.0" or "v0.13.0"; None for pre-releases such as "0.14.0-rc1"."""
    match = re.fullmatch(r"v?(\d+(?:\.\d+)*)", tag or "")
    return tuple(int(part) for part in match.group(1).split(".")) if match else None


def _major_release(releases: list[dict]) -> dict | None:
    """The major release: the highest final version. It differs from GitHub's Latest release when
    a release is published without being marked Latest (release workflow input ``latest: false``)."""
    final = [r for r in releases if not r.get("prerelease") and _version_key(r.get("tag_name", ""))]
    return max(final, key=lambda r: _version_key(r["tag_name"]), default=None)


def _chip(release: dict, label: str, tooltip: str, icon: str) -> str:
    tag = release["tag_name"]
    url = release.get("html_url") or f"{RELEASES_URL}/tag/{tag}"
    return (f'<a class="tx-chip tx-chip--release" href="{url}" title="{tooltip} {tag}: release notes">'
            f":{icon}: {label} <strong>{tag}</strong></a>")


def on_page_markdown(markdown: str, page, **_: object) -> str:
    """On the landing page, show the major and GitHub's Latest release (one chip when they are the
    same) and use the Latest release as the image tag of the snippets."""
    if page.file.src_uri != HOME or not _latest:
        return markdown
    version = _latest["tag_name"].removeprefix("v")
    markdown = _IMAGE_TAG.sub(lambda m: m.group(1) + version, markdown)
    if LATEST_MARKER not in markdown:
        return markdown
    if _major is None or _major["tag_name"] == _latest["tag_name"]:
        chips = _chip(_latest, "Latest release", "Latest release", "material-tag-outline")
    else:
        chips = (_chip(_major, "Major", "Highest released version,", "material-star-four-points-outline")
                 + _chip(_latest, "Latest", "Release marked Latest on GitHub,", "material-tag-outline"))
    return markdown.replace(LATEST_MARKER, chips, 1)


def on_files(files: Files, config, **_: object) -> Files:
    """Add the generated changelog page to the site."""
    global _major, _latest
    releases: list[dict] = []
    _latest = None
    if os.environ.get("TX_DOCS_OFFLINE") != "1":
        try:
            releases = _fetch_releases()
        except (urllib.error.URLError, TimeoutError, ValueError, OSError) as error:
            log.info("Release notes not loaded (%s); the changelog links to GitHub Releases.", error)
        if releases:
            # The release GitHub marks as Latest, which is not always the newest or highest one.
            try:
                _latest = _get(LATEST_API_URL)
            except (urllib.error.URLError, TimeoutError, ValueError, OSError) as error:
                log.info("Latest release not loaded (%s); the landing page shows no Latest chip.", error)
    _major = _major_release(releases)
    if files.get_file_from_path(CHANGELOG) is None:
        files.append(File.generated(config, CHANGELOG, content=_page(releases)))
    return files
