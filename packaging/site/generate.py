#!/usr/bin/env python3
"""Generates the ClashFest landing page (GitHub Pages) in English, Russian and Chinese.

Run by .github/workflows/site.yml on every release publish/edit. Pulls the recent
releases via `gh` (GH_TOKEN provided by the workflow) so the page always shows the
latest version, release notes and the current dev build without manual edits.

  texts.py    every text of the page, per language
  style.css   styles, inlined into each page
  fonts/      Manrope (OFL, see licenses/Manrope-OFL.txt)

Usage: python3 packaging/site/generate.py --out site
Needs: gh, Pillow (screenshots, share image), segno (QR code)
"""

import argparse
import html
import json
import re
import shutil
import subprocess
from datetime import datetime
from pathlib import Path

import segno
from PIL import Image, ImageDraw, ImageFilter, ImageFont

from texts import LANGS, TEXTS

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
REPO = "Nemu-x/ClashFest"
GITHUB = f"https://github.com/{REPO}"
SITE = "https://nemu-x.github.io/ClashFest/"
DL = f"{GITHUB}/releases/latest/download"
FDROID = "https://f-droid.org/packages/com.nemu.clashfest.clash.alpha/"
DEV_TAG = "dev-latest"
SCREENSHOTS = {  # name on the page: (file, width of the output)
    "off": ("home_off.png", 591),
    "on": ("home_on.png", 591),
    "nodes": ("proxy_picker.png", 640),
    "profiles": ("profiles.png", 640),
    "routing": ("routing.png", 640),
    "tv": ("tv_home.png", 1280),
}
MONTHS = {
    "en": "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(),
    "ru": "января февраля марта апреля мая июня июля августа сентября октября ноября декабря".split(),
}

esc = html.escape


# ---------- data ----------

def gh_json(*args):
    out = subprocess.run(["gh", *args], capture_output=True, text=True, check=True,
                         encoding="utf-8", errors="replace").stdout
    return json.loads(out)


def gh_releases(limit=6):
    try:
        rels = gh_json("release", "list", "--repo", REPO, "--limit", str(limit),
                       "--exclude-pre-releases", "--exclude-drafts",
                       "--json", "tagName,publishedAt")
    except Exception as error:
        print(f"::warning::release feed unavailable: {error}")
        return []
    for r in rels:
        # One broken release must not blank the whole feed.
        try:
            r.update(gh_json("release", "view", r["tagName"], "--repo", REPO, "--json", "body,assets"))
        except Exception:
            r.update(body="", assets=[])
    return rels


def gh_dev_build():
    """The rolling dev pre-release: asset names carry the commit sha, so resolve them live."""
    try:
        rel = gh_json("release", "view", DEV_TAG, "--repo", REPO, "--json", "assets,publishedAt,body")
    except Exception:
        return None
    assets = {}
    dates = []
    for a in rel.get("assets", []):
        m = re.search(r"-alpha-(arm64-v8a|armeabi-v7a|universal|x86_64|x86)\.apk$", a.get("name", ""))
        if m:
            assets[m.group(1)] = a["url"]
            dates.append(a.get("updatedAt") or a.get("createdAt") or "")
    if not assets:
        return None
    sha = re.search(r"\*\*Commit:\*\* `([0-9a-f]{7,})`", rel.get("body") or "")
    # The rolling release is edited in place, so its publishedAt is the day it was first
    # created; the assets' timestamps are the real build date.
    return {"assets": assets, "sha": sha.group(1) if sha else "", "date": max(dates) or rel.get("publishedAt", "")}


# ---------- text ----------

def fmt_date(iso, lang):
    try:
        d = datetime.fromisoformat(iso.replace("Z", "+00:00"))
    except ValueError:
        return ""
    if lang == "zh":
        return f"{d.year}年{d.month}月{d.day}日"
    return f"{d.day} {MONTHS[lang][d.month - 1]} {d.year}"


def fmt_size(size, lang):
    return f"{size / 1_000_000:.0f} {'МБ' if lang == 'ru' else 'MB'}"


def inline(text):
    """Inline Markdown to HTML. Code spans and links are set aside so nothing else touches them."""
    kept = []

    def keep(fragment):
        kept.append(fragment)
        return f"\0{len(kept) - 1}\0"

    def link(m):
        return keep(f'<a href="{m[2]}">{inline_marks(m[1])}</a>')

    def bare(m):
        url = m[0]
        short = re.sub(rf"^https://github\.com/{REPO}/(pull|issues)/(\d+)$", r"#\2", url)
        short = re.sub(rf"^https://github\.com/{REPO}/compare/", "", short)
        return keep(f'<a href="{url}">{short}</a>')

    def inline_marks(s):
        s = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)
        return re.sub(r"(?<![\w*])\*([^*\s][^*]*?)\*(?![\w*])", r"<em>\1</em>", s)

    s = esc(text, quote=False).replace('"', "&quot;")
    s = re.sub(r"`([^`]+)`", lambda m: keep(f"<code>{m[1]}</code>"), s)
    s = re.sub(r"\[([^\]]+)\]\((https?://[^)\s]+)\)", link, s)
    s = re.sub(r"https?://[^\s<)]+[^\s<).,;:]", bare, s)
    s = re.sub(r"(?<![\w/&])#(\d{2,5})\b", rf'<a href="{GITHUB}/issues/\1">#\1</a>', s)
    s = inline_marks(s)
    while "\0" in s:
        s = re.sub(r"\0(\d+)\0", lambda m: kept[int(m[1])], s)
    return s


def markdown(text):
    """Small, safe Markdown subset for release notes: headings, lists, quotes, code, rules, paragraphs."""
    out = []
    block = []  # lines of the paragraph, list item or quote being collected
    kind = None

    def flush():
        nonlocal block, kind
        if block:
            body = inline(" ".join(block))
            out.append({"li": f"<li>{body}</li>", "quote": f"<blockquote>{body}</blockquote>"}.get(kind, f"<p>{body}</p>"))
        block, kind = [], None

    lines = iter(re.sub(r"<!--.*?-->", "", text, flags=re.S).splitlines())
    for raw in lines:
        line = raw.strip()
        if line.startswith("```"):
            flush()
            code = []
            for raw in lines:
                if raw.strip().startswith("```"):
                    break
                code.append(raw)
            out.append(f"<pre>{esc(chr(10).join(code))}</pre>")
        elif not line:
            flush()
        elif re.fullmatch(r"([-*_])\1{2,}", line):
            flush()
            out.append("<hr>")
        elif m := re.match(r"#{1,6} +(.+)", line):
            flush()
            out.append(f"<h4>{inline(m[1])}</h4>")
        elif m := re.match(r"(?:[-*+]|\d+\.) +(.+)", line):
            flush()
            kind, block = "li", [m[1]]
        elif line.startswith(">"):
            if kind != "quote":
                flush()
            kind = "quote"
            block.append(line.lstrip("> "))
        else:
            block.append(line)  # a wrapped line continues the block it is in
    flush()
    joined = "\n".join(out)
    return re.sub(r"(?:<li>.*?</li>\n?)+", lambda m: f"<ul>{m[0]}</ul>", joined, flags=re.S)


def teaser(body):
    """First plain sentence(s) of the notes, or the names of the first sections."""
    for line in body.splitlines():
        line = line.strip()
        if line and not re.match(r"[#>\-*`|<\d]", line):
            return re.sub(r"[*`]", "", re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", line))
        if line.startswith("#"):
            break
    heads = [re.sub(r"[*`]", "", h) for h in re.findall(r"^#{2,3} +(.+)$", body, flags=re.M)]
    heads = [re.sub(r"^\W+", "", h) for h in heads if "What's Changed" not in h]
    return ", ".join(heads[:3])


# ---------- images ----------

def build_images(out):
    img = out / "img"
    img.mkdir(parents=True, exist_ok=True)
    sizes = {}
    for name, (file, width) in SCREENSHOTS.items():
        with Image.open(ROOT / "docs" / "screenshots" / file) as im:
            im = im.convert("RGB")
            im.thumbnail((width, 4000), Image.LANCZOS)
            im.save(img / f"{name}.webp", quality=84, method=6)
            sizes[name] = im.size
    with Image.open(ROOT / "app/src/main/ic_launcher-web.png") as im:
        icon = im.convert("RGBA")
    icon.resize((192, 192), Image.LANCZOS).save(out / "logo.png", optimize=True)

    # Picture for link previews in chats.
    card = Image.new("RGB", (1200, 630), "#0e0d0e")
    glow = Image.new("L", card.size, 0)
    ImageDraw.Draw(glow).ellipse((700, 0, 1210, 510), fill=150)
    card.paste("#c2185b", mask=glow.filter(ImageFilter.GaussianBlur(130)))
    with Image.open(ROOT / "docs/screenshots/home_on.png") as im:
        phone = im.convert("RGB").resize((330, 715), Image.LANCZOS)
    mask = Image.new("L", phone.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, *phone.size), 44, fill=255)
    card.paste(phone, (790, 70), mask)
    small = icon.resize((120, 120), Image.LANCZOS)
    mask = Image.new("L", small.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, *small.size), 30, fill=255)
    card.paste(small, (80, 90), mask)
    draw = ImageDraw.Draw(card)
    font = ImageFont.truetype(str(ROOT / "design/src/main/res/font/manrope.ttf"), 92)
    font.set_variation_by_axes([700])
    draw.text((76, 250), "ClashFest", font=font, fill="#f6f1f3")
    font = ImageFont.truetype(str(ROOT / "design/src/main/res/font/manrope.ttf"), 38)
    font.set_variation_by_axes([500])
    draw.multiline_text((80, 385), "Mihomo on your\nphone and TV", font=font, fill="#ffafc8", spacing=12)
    card.save(out / "og.png", optimize=True)
    return sizes


# ---------- page ----------

EYES = "".join(
    f'<g transform="translate({x} {y}) rotate(-14) scale(.7)"><ellipse rx="66" ry="34" cy="4" fill="#403530"/>'
    '<g class="eye"><circle r="46" cy="-6" fill="#f6ead8"/><circle r="33" cy="-2" fill="#6b3f1d"/>'
    '<circle r="20" cy="-2" fill="#120c09"/><circle r="9" cx="12" cy="-15" fill="#fff"/>'
    '<path d="M-50-20Q0-46 50-20V-60H-50Z" fill="#403530"/>'
    '<path d="M-46-20Q0-46 46-20" fill="none" stroke="#16100d" stroke-width="9" stroke-linecap="round"/></g></g>'
    for x, y in ((388, 402), (563, 354))
)


def render(lang, rels, dev, sizes):
    t = TEXTS[lang]
    base = "" if lang == "en" else "../"
    suffix = "" if lang == "en" else f"-{lang}"
    path = {code: "" if code == "en" else f"{code}/" for code in LANGS}
    latest = rels[0] if rels else None
    assets = {a["name"]: a["size"] for a in latest["assets"]} if latest else {}

    def wiki(page):
        return f"{GITHUB}/wiki/{page}{suffix}"

    def img(name, alt="", lazy=True, cls=""):
        w, h = sizes[name]
        return (f'<img src="{base}img/{name}.webp" width="{w}" height="{h}" alt="{esc(alt)}"'
                + (f' class="{cls}"' if cls else "") + (' loading="lazy"' if lazy else "") + ">")

    langs = "".join(
        f'<a href="{base}{path[code] or "./"}" lang="{tag}" hreflang="{tag}" title="{name}"'
        + (' aria-current="true"' if code == lang else "") + f'>{ {"en": "EN", "ru": "RU", "zh": "中文"}[code] }</a>'
        for code, (name, tag) in LANGS.items()
    )
    alternates = "".join(
        f'<link rel="alternate" hreflang="{tag}" href="{SITE}{path[code]}">' for code, (_, tag) in LANGS.items()
    ) + f'<link rel="alternate" hreflang="x-default" href="{SITE}">'

    shots = "".join(
        f"<figure><div>{img(name, title)}</div><figcaption><h3>{esc(title)}</h3><p>{esc(text)}</p></figcaption></figure>"
        for name, (title, text) in zip(("nodes", "profiles", "routing"), t["shots"], strict=True)
    )
    desync = f"https://nemux.dev/{path[lang]}desync/"
    features = "".join(
        f"<div><dt>{esc(title)}</dt><dd>{esc(text)}"
        + (f' <a href="{desync}">{esc(t["desync_link"])}</a>' if i == 0 else "") + "</dd></div>"
        for i, (title, text) in enumerate(t["features"])
    )
    files = "".join(
        f'<li><a href="{DL}/clashfest-alpha-{abi}.apk"><span><b>{esc(title)}</b><small>{esc(text)}</small></span>'
        f'<small class="size">{fmt_size(assets[f"clashfest-alpha-{abi}.apk"], lang) if f"clashfest-alpha-{abi}.apk" in assets else ""}</small>'
        '<svg class="get" viewBox="0 0 20 20" aria-hidden="true"><path d="M10 3v10m-4-4 4 4 4-4M4 17h12"/></svg></a></li>'
        for abi, (title, text) in t["devices"].items()
    )
    qr = segno.make(SITE + path[lang], error="m").svg_inline(omitsize=True, border=0, dark="#0e0d0e")

    dev_html = ""
    if dev:
        links = "".join(f'<a href="{esc(url)}">{abi}</a>' for abi, url in dev["assets"].items())
        build = " · ".join(filter(None, [esc(dev["sha"]), fmt_date(dev["date"], lang)]))
        dev_html = (f'<details class="dev"><summary>{esc(t["dev"])}</summary><p>{esc(t["dev_note"])} {build}</p>'
                    f'<p class="links">{links}<a href="{GITHUB}/releases/tag/{DEV_TAG}">{esc(t["dev_changes"])}</a></p></details>')

    def version(rel):
        return esc(rel["tagName"].lstrip("v"))

    def notes(rel):
        # The teaser is already on the page, right above the full notes.
        first, _, rest = rel["body"].lstrip().partition("\n")
        return markdown(rest if first.strip() == teaser(rel["body"]) else rel["body"])

    if latest:
        news = (f'<article class="latest"><h3>ClashFest {version(latest)}<span class="date">{fmt_date(latest["publishedAt"], lang)}</span></h3>'
                f'<p class="teaser" lang="en">{esc(teaser(latest["body"]))}</p>'
                f'<details><summary>{esc(t["rel_full"])}</summary><div class="notes" lang="en">{notes(latest)}</div></details></article>')
        news += "".join(
            f'<details class="old"><summary><b>{version(r)}</b><span class="teaser" lang="en">{esc(teaser(r["body"]))}</span>'
            f'<span class="date">{fmt_date(r["publishedAt"], lang)}</span></summary>'
            f'<div class="notes" lang="en">{notes(r)}</div></details>' for r in rels[1:]
        )
        release_fact = f'<a href="#news">{version(latest)}</a>, {fmt_date(latest["publishedAt"], lang)} · '
    else:
        news = f'<p class="muted">{esc(t["rel_none"])}</p>'
        release_fact = ""

    css = (HERE / "style.css").read_text(encoding="utf-8").replace("BASE", base)
    font = "cyrillic" if lang == "ru" else "latin"
    return f"""<!doctype html>
<html lang="{LANGS[lang][1]}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{esc(t["title"])}</title>
<meta name="description" content="{esc(t["description"])}">
<meta name="theme-color" content="#0e0d0e">
<link rel="canonical" href="{SITE}{path[lang]}">
{alternates}
<link rel="icon" href="{base}logo.png">
<link rel="preload" href="{base}fonts/manrope-{font}-wght-normal.woff2" as="font" type="font/woff2" crossorigin>
<meta property="og:type" content="website">
<meta property="og:title" content="{esc(t["title"])}">
<meta property="og:description" content="{esc(t["description"])}">
<meta property="og:url" content="{SITE}{path[lang]}">
<meta property="og:image" content="{SITE}og.png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta name="twitter:card" content="summary_large_image">
<style>{css}</style>
</head>
<body>
<header class="wrap top">
<a class="name" href="./">ClashFest</a>
<a class="ext" href="{wiki("Home")}">{esc(t["wiki"])}</a>
<a class="ext" href="{GITHUB}">GitHub</a>
<a class="ext" href="https://t.me/nemux_dev">Telegram</a>
<nav class="langs" aria-label="{esc(t["language"])}">{langs}</nav>
</header>
<main>
<div class="wrap hero">
<div>
<div class="sloth"><img src="{base}logo.png" width="96" height="96" alt=""><svg class="eyes" viewBox="0 0 1024 1024" aria-hidden="true">{EYES}</svg></div>
<h1>{esc(t["h1"])}</h1>
<p class="lead">{esc(t["lead"])}</p>
<div class="actions"><a class="btn" href="{DL}/clashfest-alpha-arm64-v8a.apk">{esc(t["download"])}</a><a href="{FDROID}">{esc(t["fdroid"])}</a><a href="#download">{esc(t["other"])}</a></div>
<p class="facts">{release_fact}{esc(t["min"])}</p>
</div>
<div class="demo">
<label class="phone">{img("off", lazy=False)}{img("on", lazy=False, cls="on")}<span class="ring"></span><input type="checkbox" role="switch" aria-label="{esc(t["demo"])}" autocomplete="off"></label>
<p class="hint" aria-hidden="true">{esc(t["press"])}</p>
</div>
</div>
<section><div class="wrap"><h2>{esc(t["tour"])}</h2><div class="shots">{shots}</div></div></section>
<section><div class="wrap tv"><div><h2>{esc(t["tv_title"])}</h2><p>{esc(t["tv"])}</p><a href="{wiki("Companion-Remote")}">{esc(t["tv_link"])}</a></div>{img("tv", "ClashFest, Android TV")}</div></section>
<section><div class="wrap"><h2>{esc(t["more"])}</h2><dl class="features">{features}</dl></div></section>
<section id="download"><div class="wrap"><h2>{esc(t["dl_title"])}</h2><p class="muted" style="margin-top:.6rem">{esc(t["dl_lead"])}</p>
<div class="dl"><ul class="files">{files}</ul><div class="qr">{qr}{esc(t["qr"])}</div></div>
<div class="notes-dl"><p><a href="{FDROID}">{esc(t["fdroid"])}</a>. {esc(t["fdroid_note"])}</p>{dev_html}</div></div></section>
<section id="news"><div class="wrap"><h2>{esc(t["rel_title"])}</h2>{f'<p class="muted" style="margin-top:.6rem">{esc(t["rel_note"])}</p>' if t["rel_note"] else ""}
{news}
<p class="all"><a href="{GITHUB}/releases">{esc(t["rel_all"])}</a></p></div></section>
</main>
<footer><div class="wrap">
<a href="{wiki("Getting-Started")}">{esc(t["guide"])}</a>
<a href="{wiki("Operator-API")}">{esc(t["providers"])}</a>
<a href="{GITHUB}/blob/HEAD/PRIVACY_POLICY{".ru" if lang == "ru" else ""}.md">{esc(t["privacy"])}</a>
<a href="https://t.me/nemux_dev">Telegram</a>
<a href="{GITHUB}">GitHub</a>
<span>GPL-3.0</span>
<a class="by" href="https://nemux.dev/{path[lang]}">{esc(t["by"])}</a>
</div></footer>
</body>
</html>
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="site")
    out = Path(ap.parse_args().out)
    out.mkdir(parents=True, exist_ok=True)

    for lang, texts in TEXTS.items():
        if texts.keys() != TEXTS["en"].keys():
            raise SystemExit(f"texts.py: keys of '{lang}' differ from 'en': {texts.keys() ^ TEXTS['en'].keys()}")

    sizes = build_images(out)
    shutil.copytree(HERE / "fonts", out / "fonts", dirs_exist_ok=True)
    rels = gh_releases()
    dev = gh_dev_build()
    for lang in LANGS:
        folder = out if lang == "en" else out / lang
        folder.mkdir(exist_ok=True)
        (folder / "index.html").write_text(render(lang, rels, dev, sizes), encoding="utf-8")
    (out / ".nojekyll").write_text("", encoding="utf-8")
    print(f"wrote {len(LANGS)} pages to {out} ({len(rels)} releases, dev={'yes' if dev else 'no'})")


if __name__ == "__main__":
    main()
