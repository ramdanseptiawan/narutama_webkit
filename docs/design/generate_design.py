#!/usr/bin/env python3
"""Generate Narutama Web DevKit UI/UX design file (.figcraft) and PNG renders via figcraft-cli."""

import json
import os
import subprocess
import tempfile
from pathlib import Path

FIGCRAFT = os.environ.get("FIGCRAFT_CLI", str(Path.home() / ".local/bin/figcraft-cli"))
OUT_DIR = Path(__file__).resolve().parent
DESIGN_FILE = OUT_DIR / "narutama-ui-ux.figcraft"
RENDER_DIR = OUT_DIR / "renders"

# Design Tokens — Narutama Precision Obsidian-Pine IDE
C = {
    "canvas": "#0B0F0D",
    "surface": "#111714",
    "elevated": "#17201B",
    "hover": "#1E2A23",
    "editor": "#0E1411",
    "border": "#233128",
    "border_strong": "#34483B",
    "mint": "#7CEEA6",
    "mint_bright": "#A8F4B8",
    "mint_dim": "#143020",
    "mint_ink": "#0B2416",
    "cyan": "#7DD3FC",
    "cyan_dim": "#112938",
    "amber": "#FBBF24",
    "amber_dim": "#30240D",
    "coral": "#FB7185",
    "coral_dim": "#34141B",
    "violet": "#C4B5FD",
    "violet_dim": "#241B38",
    "text": "#EDF3EE",
    "text_sec": "#9BB0A1",
    "text_muted": "#687C6E",
    "syn_kw": "#D5B5F5",
    "syn_str": "#FFC794",
    "syn_tag": "#8CDCFE",
    "syn_cmt": "#6E8B73",
    "syn_num": "#A8F4B8",
}

FONT_SANS = "Inter"
FONT_MONO = "JetBrains Mono"


class Builder:
    def __init__(self):
        self.cmds = []
        self._next_id = 2

    def _add(self, command, params):
        self.cmds.append({"command": command, "params": params})
        nid = self._next_id
        self._next_id += 1
        return nid

    def frame(self, name, x, y, w, h, fill=None, parent=None, radius=0, stroke=None, stroke_w=1, clip=True):
        props = {"clip": clip}
        if fill:
            props["fill"] = fill
        if radius:
            props["cornerRadius"] = radius
        if stroke:
            props["stroke"] = stroke
            props["strokeWeight"] = stroke_w
        p = {"name": name, "x": x, "y": y, "width": w, "height": h, "props": props, "select": False}
        if parent is not None:
            p["parent"] = parent
        return self._add("frame.create", p)

    def rect(self, parent, x, y, w, h, fill=None, radius=0, stroke=None, stroke_w=1, name="rect", opacity=1.0):
        props = {}
        if fill is not None:
            props["fill"] = fill
        if radius:
            props["cornerRadius"] = radius
        if stroke is not None:
            props["stroke"] = stroke
            props["strokeWeight"] = stroke_w
        if opacity < 1.0:
            props["opacity"] = opacity
        return self._add("shape.rectangle", {
            "parent": parent, "x": x, "y": y, "width": w, "height": h,
            "name": name, "props": props, "select": False,
        })

    def dot(self, parent, x, y, size, fill, name="dot"):
        return self._add("shape.ellipse", {
            "parent": parent, "x": x, "y": y, "width": size, "height": size,
            "name": name, "props": {"fill": fill}, "select": False,
        })

    def text(self, parent, x, y, content, size=13, color=None, weight="Regular", mono=False, width=None, align="left", name=None, line_h=None):
        props = {
            "fontSize": size,
            "fill": color or C["text"],
            "fontFamily": FONT_MONO if mono else FONT_SANS,
            "fontStyle": weight,
            "textAlign": align,
        }
        if line_h is not None:
            props["lineHeight"] = line_h
        p = {
            "parent": parent, "x": x, "y": y, "text": content,
            "name": name or content[:28], "props": props, "select": False,
        }
        if width is not None:
            p["width"] = width
            props["textAutoResize"] = "height"
        return self._add("text.create", p)

    def pill(self, parent, x, y, w, h, label, bg, fg, stroke=None, size=10, mono=True, dot_color=None):
        self.rect(parent, x, y, w, h, fill=bg, radius=h / 2, stroke=stroke, name=f"pill:{label}")
        tx = x + (18 if dot_color else 10)
        if dot_color:
            self.dot(parent, x + 8, y + (h - 6) / 2, 6, dot_color)
        self.text(parent, tx, y + (h - size) / 2 - 1, label, size=size, color=fg, weight="Medium", mono=mono)

    def brand_mark(self, parent, x, y, size=32):
        self.rect(parent, x, y, size, size, fill=C["mint_dim"], radius=8, stroke=C["border_strong"], name="BrandMark")
        s = size
        self.text(parent, x + s * 0.24, y + s * 0.18, "N.", size=int(s * 0.48), color=C["mint_bright"], weight="Bold", mono=True)

    def phone_status_bar(self, parent):
        self.text(parent, 20, 14, "11:10", size=12, color=C["text"], weight="SemiBold")
        self.text(parent, 300, 14, "5G  100%", size=11, color=C["text_sec"], mono=True)

    def phone_bottom_nav(self, parent, active_idx=0):
        y = 776
        self.rect(parent, 0, y, 390, 68, fill=C["surface"], name="BottomNav")
        self.rect(parent, 0, y, 390, 1, fill=C["border"])
        items = [("Proyek", "▣"), ("AI CLI", "›_"), ("API", "{ }"), ("Diag", "✓")]
        cw = 390 / 4
        for i, (label, glyph) in enumerate(items):
            cx = i * cw
            active = i == active_idx
            if active:
                self.rect(parent, cx + 18, y + 10, cw - 36, 28, fill=C["mint_dim"], radius=14, stroke=C["border_strong"])
            self.text(parent, cx, y + 16, glyph, size=12, color=C["mint"] if active else C["text_muted"], weight="Bold", mono=True, width=cw, align="center")
            self.text(parent, cx, y + 43, label, size=10, color=C["text"] if active else C["text_muted"], weight="Medium" if active else "Regular", width=cw, align="center")

    def button(self, parent, x, y, w, h, label, primary=True, bg=None, fg=None, size=12, radius=9):
        fill = bg or (C["mint"] if primary else C["elevated"])
        color = fg or (C["mint_ink"] if primary else C["text"])
        stroke = None if primary and not bg else C["border_strong"]
        self.rect(parent, x, y, w, h, fill=fill, radius=radius, stroke=stroke, name=f"btn:{label}")
        self.text(parent, x, y + (h - size) / 2 - 1, label, size=size, color=color, weight="SemiBold", width=w, align="center")


def build_phone_hub(b: Builder, ox: int, oy: int):
    f = b.frame("01-Phone-Hub", ox, oy, 390, 844, fill=C["canvas"])
    b.phone_status_bar(f)
    # Top bar
    b.brand_mark(f, 16, 46, 34)
    b.text(f, 60, 47, "Narutama", size=16, weight="Bold")
    b.text(f, 60, 66, "WEB DEVKIT · ARM64", size=9, color=C["text_muted"], mono=True)
    b.pill(f, 280, 51, 94, 24, "PRoot Ready", C["mint_dim"], C["mint"], stroke=C["border_strong"], size=9, dot_color=C["mint"])
    b.rect(f, 0, 92, 390, 1, fill=C["border"])

    # Hero
    b.text(f, 16, 110, "Workspace Proyek", size=24, weight="SemiBold")
    b.text(f, 16, 142, "Bangun, jalankan, dan uji aplikasi web lokal di Android tanpa root.", size=12, color=C["text_sec"], width=358)

    # Clear 4-Step Workflow Card
    b.rect(f, 16, 182, 358, 86, fill=C["surface"], radius=12, stroke=C["border"])
    b.text(f, 28, 194, "ALUR KERJA", size=9, color=C["mint"], weight="Bold", mono=True)
    steps = [("1", "Proyek"), ("2", "Code + AI"), ("3", "Run & API"), ("4", "Share")]
    sw = 82
    for i, (num, lbl) in enumerate(steps):
        sx = 28 + i * sw
        b.dot(f, sx + 28, 214, 22, C["mint_dim"] if i == 0 else C["elevated"])
        b.text(f, sx + 28, 219, num, size=10, color=C["mint"] if i == 0 else C["text_sec"], weight="Bold", mono=True, width=22, align="center")
        b.text(f, sx, 242, lbl, size=10, color=C["text"] if i == 0 else C["text_muted"], width=78, align="center")

    # Quick Actions
    b.button(f, 16, 284, 174, 42, "+ Buat Proyek", primary=True)
    b.button(f, 198, 284, 84, 42, "Impor ZIP", primary=False, size=11)
    b.button(f, 290, 284, 84, 42, "Git Clone", primary=False, size=11)

    # Search
    b.rect(f, 16, 340, 358, 38, fill=C["elevated"], radius=10, stroke=C["border"])
    b.text(f, 30, 353, "Cari proyek…", size=12, color=C["text_muted"])

    # Section
    b.text(f, 16, 396, "PROYEK TERSIMPAN (3)", size=10, color=C["text_muted"], weight="Bold", mono=True)

    projects = [
        ("toko-kopi-api", "React · Express · PostgreSQL", "RUNNING", C["mint"], C["mint_dim"], ":8080 · 24 file"),
        ("portal-kasir", "Laravel · PostgreSQL", "STOPPED", C["text_muted"], C["elevated"], "42 file"),
        ("gateway-go", "Backend saja · Go", "STOPPED", C["text_muted"], C["elevated"], "9 file"),
    ]
    py = 418
    for name, stack, status, sc, sbg, meta in projects:
        b.rect(f, 16, py, 358, 86, fill=C["surface"], radius=12, stroke=C["border_strong"] if status == "RUNNING" else C["border"])
        b.text(f, 30, py + 14, name, size=15, weight="SemiBold")
        b.pill(f, 278, py + 14, 82, 22, status, sbg, sc, size=9, dot_color=sc if status == "RUNNING" else None)
        b.text(f, 30, py + 38, stack, size=12, color=C["text_sec"])
        b.text(f, 30, py + 60, meta, size=10, color=C["text_muted"], mono=True)
        b.text(f, 310, py + 60, "Buka →", size=11, color=C["mint"], weight="Medium")
        py += 98

    # Direct AI CLI promo card (replaces external DevKit link)
    b.rect(f, 16, 718, 358, 44, fill=C["cyan_dim"], radius=10, stroke="#234B63")
    b.text(f, 28, 732, "›_ AI CLI & Terminal berjalan langsung di dalam app", size=11, color=C["cyan"], weight="Medium")

    b.phone_bottom_nav(f, 0)


def build_phone_workspace_aicli(b: Builder, ox: int, oy: int):
    f = b.frame("02-Phone-Workspace-AICLI", ox, oy, 390, 844, fill=C["canvas"])
    b.phone_status_bar(f)
    # Header
    b.text(f, 16, 48, "←", size=18, color=C["text_sec"])
    b.text(f, 44, 44, "toko-kopi-api", size=15, weight="SemiBold")
    b.text(f, 44, 63, "127.0.0.1:41280", size=10, color=C["mint"], mono=True)
    b.button(f, 274, 46, 52, 28, "Stop", bg=C["coral_dim"], fg=C["coral"], size=11, radius=7)
    b.button(f, 332, 46, 42, 28, "↗", bg=C["elevated"], fg=C["text"], size=12, radius=7)
    b.rect(f, 0, 84, 390, 1, fill=C["border"])

    # Workspace sub-tabs
    tabs = ["Editor", "File", "AI CLI", "Shell", "Preview", "More"]
    tx = 12
    for i, t in enumerate(tabs):
        tw = 58
        active = i == 2
        if active:
            b.rect(f, tx, 92, tw, 28, fill=C["mint_dim"], radius=7, stroke=C["border_strong"])
        b.text(f, tx, 100, t, size=11, color=C["mint"] if active else C["text_muted"], weight="SemiBold" if active else "Regular", width=tw, align="center")
        tx += 61
    b.rect(f, 0, 128, 390, 1, fill=C["border"])

    # AI CLI header bar
    b.rect(f, 0, 129, 390, 38, fill=C["surface"])
    b.pill(f, 12, 136, 136, 24, "Gemini 2.5 Flash", C["violet_dim"], C["violet"], stroke="#3E2E63", size=9, dot_color=C["violet"])
    b.pill(f, 154, 136, 118, 24, "ctx: main.jsx", C["elevated"], C["text_sec"], stroke=C["border"], size=9)
    b.text(f, 332, 142, "Config", size=11, color=C["cyan"], weight="Medium")
    b.rect(f, 0, 167, 390, 1, fill=C["border"])

    # Transcript area
    b.text(f, 14, 180, "Narutama AI CLI v1.0 · /workspace/toko-kopi-api", size=10, color=C["text_muted"], mono=True)
    b.text(f, 14, 196, "Ketik pertanyaan atau /help · langsung di PRoot shell.", size=10, color=C["text_muted"], mono=True)

    # User prompt
    b.rect(f, 14, 222, 362, 46, fill=C["elevated"], radius=10, stroke=C["border"])
    b.text(f, 26, 232, "narutama>", size=11, color=C["mint"], weight="Bold", mono=True)
    b.text(f, 100, 232, "Tambahkan endpoint /api/health", size=12, color=C["text"])
    b.text(f, 26, 249, "di backend/server.js lalu cek statusnya.", size=12, color=C["text"])

    # AI response
    b.text(f, 14, 282, "✦ ASSISTANT · gemini-2.5-flash · 1.2s", size=9, color=C["violet"], weight="Bold", mono=True)
    b.text(f, 14, 300, "Berikut handler /api/health yang mengembalikan status JSON dan uptime proses:", size=12, color=C["text_sec"], width=362)

    # Code block with inline action chips
    b.rect(f, 14, 338, 362, 134, fill=C["editor"], radius=10, stroke=C["border_strong"])
    b.rect(f, 14, 338, 362, 28, fill=C["surface"], radius=10)
    b.text(f, 26, 347, "backend/server.js", size=10, color=C["cyan"], mono=True)
    b.pill(f, 226, 341, 78, 22, "Terapkan", C["mint_dim"], C["mint"], stroke=C["border_strong"], size=9)
    b.pill(f, 310, 341, 56, 22, "Salin", C["elevated"], C["text_sec"], size=9)
    code_lines = [
        ("app.get('/api/health', (req, res) => {", C["syn_kw"]),
        ("  res.json({", C["text"]),
        ("    ok: true,", C["syn_num"]),
        ("    uptime: process.uptime()", C["text"]),
        ("  });", C["text"]),
        ("});", C["syn_kw"]),
    ]
    cy = 376
    for ln, col in code_lines:
        b.text(f, 26, cy, ln, size=11, color=col, mono=True)
        cy += 15

    # Shell block
    b.rect(f, 14, 484, 362, 68, fill=C["editor"], radius=10, stroke=C["border"])
    b.text(f, 26, 494, "sh · PRoot", size=9, color=C["text_muted"], mono=True)
    b.pill(f, 294, 490, 72, 20, "Jalankan ▶", C["cyan_dim"], C["cyan"], size=9)
    b.text(f, 26, 520, "curl -s http://127.0.0.1:41280/api/health", size=11, color=C["mint"], mono=True)

    # Tool output confirmation
    b.rect(f, 14, 564, 362, 46, fill=C["mint_dim"], radius=8, stroke=C["border_strong"])
    b.text(f, 26, 574, "✓ /api/health → 200 OK (4 ms)", size=10, color=C["mint"], weight="SemiBold", mono=True)
    b.text(f, 26, 591, '{"ok":true,"uptime":142.8}', size=10, color=C["text"], mono=True)

    # Slash command bar
    b.rect(f, 0, 672, 390, 36, fill=C["surface"])
    b.rect(f, 0, 672, 390, 1, fill=C["border"])
    slashes = ["/help", "/fix", "/read", "/run", "/logs", "/files", "/clear"]
    sx = 12
    for s in slashes:
        b.pill(f, sx, 679, 48, 22, s, C["elevated"], C["text_sec"], stroke=C["border"], size=9)
        sx += 52

    # Input bar
    b.rect(f, 0, 708, 390, 68, fill=C["surface"])
    b.rect(f, 12, 718, 298, 44, fill=C["elevated"], radius=10, stroke=C["border_strong"])
    b.text(f, 24, 734, "›_", size=12, color=C["mint"], weight="Bold", mono=True)
    b.text(f, 44, 734, "Tanya AI atau ketik /run…", size=12, color=C["text_muted"])
    b.button(f, 318, 718, 60, 44, "Kirim", primary=True, size=11, radius=10)

    b.phone_bottom_nav(f, 1)


def build_phone_api(b: Builder, ox: int, oy: int):
    f = b.frame("03-Phone-API-Workbench", ox, oy, 390, 844, fill=C["canvas"])
    b.phone_status_bar(f)
    b.text(f, 16, 46, "API Workbench", size=20, weight="SemiBold")
    b.text(f, 16, 70, "toko-kopi-api · OpenAPI 3.1", size=11, color=C["text_sec"], mono=True)
    b.button(f, 300, 48, 74, 30, "Ekspor", primary=False, size=11, radius=8)
    b.rect(f, 0, 92, 390, 1, fill=C["border"])

    b.text(f, 16, 108, "ENDPOINTS", size=10, color=C["text_muted"], weight="Bold", mono=True)
    eps = [
        ("GET", "/api/notes", "Daftar semua catatan", C["cyan"], C["cyan_dim"]),
        ("POST", "/api/notes", "Buat catatan baru", C["violet"], C["violet_dim"]),
        ("DELETE", "/api/notes/{id}", "Hapus catatan", C["coral"], C["coral_dim"]),
    ]
    ey = 128
    for m, path, desc, fg, bg in eps:
        b.rect(f, 16, ey, 358, 58, fill=C["surface"], radius=10, stroke=C["border"])
        b.pill(f, 26, ey + 11, 56, 20, m, bg, fg, size=9)
        b.text(f, 92, ey + 14, path, size=12, color=C["text"], weight="Medium", mono=True)
        b.text(f, 26, ey + 36, desc, size=11, color=C["text_muted"])
        ey += 66

    b.text(f, 16, 338, "REQUEST LOKAL", size=10, color=C["text_muted"], weight="Bold", mono=True)
    b.rect(f, 16, 358, 78, 42, fill=C["violet_dim"], radius=9, stroke="#3E2E63")
    b.text(f, 16, 372, "POST ▾", size=11, color=C["violet"], weight="Bold", mono=True, width=78, align="center")
    b.rect(f, 102, 358, 272, 42, fill=C["elevated"], radius=9, stroke=C["border_strong"])
    b.text(f, 114, 372, "/api/notes", size=12, color=C["text"], mono=True)

    b.rect(f, 16, 410, 358, 76, fill=C["editor"], radius=9, stroke=C["border"])
    b.text(f, 28, 422, '{"title": "Espresso", "done": false}', size=11, color=C["syn_str"], mono=True)
    b.button(f, 16, 496, 358, 42, "Kirim Request  →", primary=True)

    # Response
    b.rect(f, 16, 554, 358, 200, fill=C["surface"], radius=12, stroke=C["border"])
    b.pill(f, 28, 566, 98, 22, "201 Created", C["mint_dim"], C["mint"], size=9, dot_color=C["mint"])
    b.text(f, 136, 571, "12 ms · 148 B", size=10, color=C["text_muted"], mono=True)
    b.text(f, 326, 571, "Salin", size=10, color=C["cyan"], weight="Medium")
    b.rect(f, 28, 598, 334, 142, fill=C["editor"], radius=8, stroke=C["border"])
    resp = ['{', '  "id": 7,', '  "title": "Espresso",', '  "done": false,', '  "createdAt": "2026-12-18"', '}']
    ry = 610
    for r in resp:
        b.text(f, 40, ry, r, size=11, color=C["text"], mono=True)
        ry += 19

    b.phone_bottom_nav(f, 2)


def build_dex_ide(b: Builder, ox: int, oy: int):
    f = b.frame("04-DeX-Desktop-IDE", ox, oy, 1440, 900, fill=C["canvas"])

    # Far-left Activity Rail (56px)
    b.rect(f, 0, 0, 56, 900, fill=C["surface"], name="ActivityRail")
    b.rect(f, 56, 0, 1, 900, fill=C["border"])
    b.brand_mark(f, 11, 14, 34)
    rail_items = [("▣", True), ("›_", False), ("{ }", False), ("☁", False), ("✓", False)]
    ry = 74
    for glyph, active in rail_items:
        if active:
            b.rect(f, 8, ry, 40, 38, fill=C["mint_dim"], radius=9, stroke=C["border_strong"])
        b.text(f, 0, ry + 11, glyph, size=13, color=C["mint"] if active else C["text_muted"], weight="Bold", mono=True, width=56, align="center")
        ry += 48
    b.text(f, 0, 850, "⌘K", size=10, color=C["text_muted"], mono=True, width=56, align="center")

    # Top Workspace Header (48px)
    b.rect(f, 57, 0, 1383, 48, fill=C["surface"], name="TopBar")
    b.rect(f, 57, 48, 1383, 1, fill=C["border"])
    b.text(f, 74, 16, "Proyek  /", size=12, color=C["text_muted"])
    b.text(f, 132, 15, "toko-kopi-api", size=13, weight="SemiBold")
    b.pill(f, 236, 12, 118, 24, "React · Express", C["elevated"], C["text_sec"], stroke=C["border"], size=9)
    b.pill(f, 362, 12, 112, 24, "RUNNING :41280", C["mint_dim"], C["mint"], stroke=C["border_strong"], size=9, dot_color=C["mint"])

    # Center Mode Switcher: Code | Split | Preview
    b.rect(f, 610, 10, 210, 28, fill=C["elevated"], radius=8, stroke=C["border"])
    b.text(f, 610, 17, "Code", size=11, color=C["text_muted"], width=70, align="center")
    b.rect(f, 680, 12, 70, 24, fill=C["mint_dim"], radius=6, stroke=C["border_strong"])
    b.text(f, 680, 17, "Split", size=11, color=C["mint"], weight="SemiBold", width=70, align="center")
    b.text(f, 750, 17, "Preview", size=11, color=C["text_muted"], width=70, align="center")

    # Right header controls
    b.button(f, 1118, 9, 64, 30, "Stop", bg=C["coral_dim"], fg=C["coral"], size=11, radius=7)
    b.button(f, 1190, 9, 86, 30, "Hosting ▾", bg=C["elevated"], fg=C["text"], size=11, radius=7)
    b.pill(f, 1286, 12, 138, 24, "DeX · 1440×900", C["cyan_dim"], C["cyan"], stroke="#234B63", size=9, dot_color=C["cyan"])

    # Left Explorer Sidebar (232px)
    b.rect(f, 57, 49, 232, 851, fill=C["surface"], name="Explorer")
    b.rect(f, 289, 49, 1, 851, fill=C["border"])
    b.text(f, 72, 64, "EXPLORER", size=10, color=C["text_muted"], weight="Bold", mono=True)
    b.text(f, 224, 62, "+  ⌕  ↻", size=12, color=C["text_sec"], mono=True)
    tree = [
        ("▾ backend", 0, False),
        ("  server.js", 1, True),
        ("  package.json", 1, False),
        ("▾ frontend", 0, False),
        ("  ▾ src", 1, False),
        ("    main.jsx", 2, False),
        ("    App.css", 2, False),
        ("  index.html", 1, False),
        ("openapi.json", 0, False),
        ("narutama.yml", 0, False),
    ]
    ty = 92
    for item, depth, sel in tree:
        if sel:
            b.rect(f, 65, ty - 4, 216, 26, fill=C["mint_dim"], radius=6)
        b.text(f, 74 + depth * 12, ty + 2, item, size=11, color=C["mint"] if sel else C["text_sec"], mono=True)
        ty += 28

    # Sidebar quick tools bottom
    b.rect(f, 57, 738, 232, 1, fill=C["border"])
    b.text(f, 72, 752, "AKSI PROYEK", size=9, color=C["text_muted"], weight="Bold", mono=True)
    b.button(f, 72, 774, 202, 28, "Git · 2 diubah (main)", primary=False, size=10, radius=7)
    b.button(f, 72, 810, 97, 28, "Backup DB", primary=False, size=10, radius=7)
    b.button(f, 177, 810, 97, 28, "Restore DB", primary=False, size=10, radius=7)
    b.button(f, 72, 846, 202, 28, "Ekspor Source ZIP", primary=False, size=10, radius=7)

    # Center Stage (x=290..1079, w=790) -> Split Editor (430) + Preview (360), above Bottom Dock (y=670..900)
    # File Tabs Bar (36px)
    b.rect(f, 290, 49, 790, 36, fill=C["surface"])
    b.rect(f, 290, 85, 790, 1, fill=C["border"])
    b.rect(f, 290, 49, 138, 36, fill=C["editor"])
    b.rect(f, 290, 83, 138, 2, fill=C["mint"])
    b.text(f, 304, 61, "● server.js   ×", size=11, color=C["text"], mono=True)
    b.text(f, 444, 61, "main.jsx  ×", size=11, color=C["text_muted"], mono=True)
    b.text(f, 548, 61, "openapi.json  ×", size=11, color=C["text_muted"], mono=True)
    b.button(f, 996, 54, 72, 26, "Simpan", primary=True, size=10, radius=6)
    b.text(f, 926, 61, "Wrap  A±", size=10, color=C["text_muted"], mono=True)

    # Code Editor Pane (290..720, y=86..669)
    b.rect(f, 290, 86, 430, 583, fill=C["editor"])
    b.rect(f, 720, 86, 1, 583, fill=C["border"])
    editor_lines = [
        (" 1", "import express from 'express';", C["syn_kw"]),
        (" 2", "import pg from 'pg';", C["syn_kw"]),
        (" 3", "", C["text"]),
        (" 4", "const app = express();", C["text"]),
        (" 5", "app.use(express.json());", C["text"]),
        (" 6", "", C["text"]),
        (" 7", "app.get('/api/health', (_, res) => {", C["syn_tag"]),
        (" 8", "  res.json({ ok: true });", C["syn_num"]),
        (" 9", "});", C["syn_tag"]),
        ("10", "", C["text"]),
        ("11", "app.get('/api/notes', async (_, res) => {", C["syn_kw"]),
        ("12", "  const rows = await pool.query(", C["text"]),
        ("13", "    'SELECT * FROM notes ORDER BY id'", C["syn_str"]),
        ("14", "  );", C["text"]),
        ("15", "  res.json(rows.rows);", C["text"]),
        ("16", "});", C["syn_kw"]),
    ]
    ly = 104
    for num, code, col in editor_lines:
        if num == " 7":
            b.rect(f, 290, ly - 3, 430, 22, fill="#16211B")
        b.text(f, 304, ly, num, size=11, color=C["text_muted"], mono=True)
        b.text(f, 336, ly, code, size=11, color=col, mono=True)
        ly += 22

    # Embedded Live Preview Pane (721..1079, y=86..669)
    b.rect(f, 721, 86, 359, 583, fill="#0D1210")
    b.rect(f, 721, 86, 359, 34, fill=C["surface"])
    b.rect(f, 721, 120, 359, 1, fill=C["border"])
    b.rect(f, 732, 92, 220, 22, fill=C["elevated"], radius=6, stroke=C["border"])
    b.text(f, 742, 97, "http://127.0.0.1:41280/", size=10, color=C["text_sec"], mono=True)
    b.text(f, 964, 97, "↻  📱 🖥  ↗", size=10, color=C["text_muted"])
    # Simulated preview webpage inside WebView
    b.rect(f, 741, 140, 319, 490, fill="#141C18", radius=10, stroke=C["border"])
    b.text(f, 761, 164, "Toko Kopi · Catatan", size=16, weight="Bold")
    b.text(f, 761, 188, "Live preview WebView di dalam app", size=11, color=C["text_sec"])
    for i, note in enumerate(["Espresso Arabika", "V60 Gayo Wine", "Matcha Latte"]):
        ny = 224 + i * 56
        b.rect(f, 761, ny, 279, 44, fill=C["elevated"], radius=8, stroke=C["border"])
        b.text(f, 777, ny + 15, note, size=12, color=C["text"])
        b.pill(f, 972, ny + 12, 54, 20, "Aktif", C["mint_dim"], C["mint"], size=9)

    # Bottom Dock (x=290..1079, y=670..900, h=230)
    b.rect(f, 290, 670, 790, 230, fill=C["surface"], name="BottomDock")
    b.rect(f, 290, 670, 790, 1, fill=C["border"])
    b.rect(f, 290, 671, 790, 32, fill=C["surface"])
    b.rect(f, 290, 703, 790, 1, fill=C["border"])
    dtabs = ["Terminal (PRoot)", "Log (18)", "Git Diff"]
    dx = 302
    for i, dt in enumerate(dtabs):
        act = i == 0
        if act:
            b.rect(f, dx, 701, 110, 2, fill=C["mint"])
        b.text(f, dx + 6, 680, dt, size=10, color=C["text"] if act else C["text_muted"], weight="SemiBold" if act else "Regular", mono=True)
        dx += 118
    b.text(f, 932, 680, "120×36  Ctrl+C  Clear", size=9, color=C["text_muted"], mono=True)
    b.rect(f, 290, 704, 790, 154, fill=C["editor"])
    term_lines = [
        ("narutama $ pwd", C["mint"]),
        ("/workspace", C["text_sec"]),
        ("narutama $ node -v && go version", C["mint"]),
        ("v22.14.0  go1.24.0 linux/arm64", C["text_sec"]),
        ("narutama $ curl -s http://127.0.0.1:41280/api/health", C["mint"]),
        ('{"ok":true,"uptime":142.8}', C["text"]),
    ]
    tly = 716
    for tl, col in term_lines:
        b.text(f, 306, tly, tl, size=11, color=col, mono=True)
        tly += 20
    # Terminal input
    b.rect(f, 290, 858, 790, 42, fill=C["surface"])
    b.rect(f, 290, 858, 790, 1, fill=C["border"])
    b.text(f, 306, 872, "narutama $  _", size=11, color=C["mint"], mono=True)
    b.text(f, 960, 873, "↑ ↓ Riwayat · Enter", size=9, color=C["text_muted"], mono=True)

    # Right Dock: Embedded AI CLI (x=1080..1440, w=360, y=49..900)
    b.rect(f, 1080, 49, 1, 851, fill=C["border"])
    b.rect(f, 1081, 49, 359, 851, fill=C["surface"], name="RightAICLI")
    b.rect(f, 1081, 49, 359, 36, fill=C["surface"])
    b.rect(f, 1081, 85, 359, 1, fill=C["border"])
    b.text(f, 1096, 60, "›_ AI CLI", size=12, color=C["text"], weight="Bold", mono=True)
    b.pill(f, 1176, 56, 120, 22, "Gemini 2.5 Flash", C["violet_dim"], C["violet"], size=9, dot_color=C["violet"])
    b.text(f, 1384, 61, "Config", size=10, color=C["cyan"], weight="Medium")

    # Context chip
    b.pill(f, 1096, 98, 166, 22, "ctx: backend/server.js", C["elevated"], C["text_sec"], stroke=C["border"], size=9)
    b.pill(f, 1270, 98, 86, 22, "+ Lampirkan", C["elevated"], C["mint"], stroke=C["border"], size=9)

    # Messages
    b.rect(f, 1096, 134, 328, 48, fill=C["elevated"], radius=9, stroke=C["border"])
    b.text(f, 1108, 144, "narutama>", size=10, color=C["mint"], weight="Bold", mono=True)
    b.text(f, 1174, 144, "Tambahkan /api/health", size=11, color=C["text"])
    b.text(f, 1108, 161, "dan verifikasi respons JSON.", size=11, color=C["text_sec"])

    b.text(f, 1096, 196, "✦ ASSISTANT", size=9, color=C["violet"], weight="Bold", mono=True)
    b.text(f, 1096, 214, "Sudah saya siapkan route health check. Klik Terapkan untuk langsung menyimpan ke backend/server.js.", size=11, color=C["text_sec"], width=328)
    b.rect(f, 1096, 260, 328, 96, fill=C["editor"], radius=9, stroke=C["border_strong"])
    b.text(f, 1108, 270, "backend/server.js", size=9, color=C["cyan"], mono=True)
    b.pill(f, 1340, 266, 74, 20, "Terapkan", C["mint_dim"], C["mint"], size=9)
    b.text(f, 1108, 296, "app.get('/api/health', (_, res) =>", size=10, color=C["syn_tag"], mono=True)
    b.text(f, 1108, 312, "  res.json({ ok: true })", size=10, color=C["syn_num"], mono=True)
    b.text(f, 1108, 328, ");", size=10, color=C["syn_tag"], mono=True)

    b.rect(f, 1096, 370, 328, 42, fill=C["mint_dim"], radius=8, stroke=C["border_strong"])
    b.text(f, 1108, 384, "✓ Diterapkan · curl 200 OK (4 ms)", size=10, color=C["mint"], mono=True)

    # Slash pills & input
    b.rect(f, 1081, 800, 359, 1, fill=C["border"])
    for i, s in enumerate(["/fix", "/read", "/run", "/logs", "/clear"]):
        b.pill(f, 1092 + i * 62, 810, 56, 22, s, C["elevated"], C["text_sec"], stroke=C["border"], size=9)
    b.rect(f, 1092, 842, 268, 42, fill=C["elevated"], radius=9, stroke=C["border_strong"])
    b.text(f, 1104, 857, "›_ Perintah AI atau /help…", size=11, color=C["text_muted"])
    b.button(f, 1368, 842, 60, 42, "Kirim", primary=True, size=11, radius=9)


def build_workflow_map(b: Builder, ox: int, oy: int):
    f = b.frame("05-UX-Workflow-Map", ox, oy, 1280, 420, fill=C["canvas"])
    b.text(f, 36, 28, "Narutama Web DevKit — Alur Kerja & Arsitektur Adaptif", size=22, weight="SemiBold")
    b.text(f, 36, 60, "Semua fitur berjalan langsung di dalam aplikasi (tanpa lempar CLI ke aplikasi lain).", size=13, color=C["text_sec"])

    stages = [
        ("01", "Proyek Hub", "Buat dari template\nImpor ZIP · Git Clone\nCari & hapus proyek", C["mint"], C["mint_dim"]),
        ("02", "Code & AI CLI", "Sora Editor multi-tab\nAI CLI tertanam (Gemini/\nOpenAI/Claude/Lokal)\nTerminal PRoot PTY", C["violet"], C["violet_dim"]),
        ("03", "Run, Preview & API", "One-click Run / Stop\nWebView Live Preview\nOpenAPI 3.1 Tester\nLog & Diagnostik G0", C["cyan"], C["cyan_dim"]),
        ("04", "Git, DB & Hosting", "Git status & commit\nBackup / Restore Postgres\nShare LAN / Tailscale /\nCloudflare Access", C["amber"], C["amber_dim"]),
    ]
    sx = 36
    for i, (num, title, desc, fg, bg) in enumerate(stages):
        b.rect(f, sx, 106, 276, 146, fill=C["surface"], radius=14, stroke=C["border_strong"])
        b.pill(f, sx + 18, 124, 52, 24, f"STEP {num}", bg, fg, size=9)
        b.text(f, sx + 18, 158, title, size=16, weight="SemiBold")
        b.text(f, sx + 18, 184, desc, size=11, color=C["text_sec"], width=240, line_h=16)
        if i < 3:
            b.text(f, sx + 282, 166, "→", size=22, color=C["mint"], weight="Bold")
        sx += 310

    # Responsive breakpoints strip
    b.text(f, 36, 278, "ADAPTASI LAYAR & SAMSUNG DEX", size=10, color=C["mint"], weight="Bold", mono=True)
    modes = [
        ("Phone · < 600dp", "Bottom Navigation + sub-tab proyek (Editor / File / AI CLI / Shell / Preview)", C["elevated"]),
        ("Medium · 600–839dp", "Navigation Rail + Explorer + Editor dengan bottom dock terminal/AI", C["elevated"]),
        ("DeX · 840–1179dp", "Rail + Explorer + Editor/Preview + Bottom Dock (AI CLI | Shell | Log | Git)", C["elevated"]),
        ("Desktop · ≥ 1180dp", "Full 4-Pane IDE: Rail + Explorer + Split Editor/Preview + Right AI CLI + Bottom Dock", C["mint_dim"]),
    ]
    mx = 36
    for title, desc, bg in modes:
        b.rect(f, mx, 300, 290, 88, fill=bg, radius=10, stroke=C["border_strong"])
        b.text(f, mx + 14, 314, title, size=12, weight="SemiBold", mono=True, color=C["mint"] if "Desktop" in title else C["text"])
        b.text(f, mx + 14, 338, desc, size=11, color=C["text_sec"], width=262, line_h=15)
        mx += 306


def main():
    b = Builder()
    build_phone_hub(b, 0, 0)
    build_phone_workspace_aicli(b, 440, 0)
    build_phone_api(b, 880, 0)
    build_dex_ide(b, 0, 920)
    build_workflow_map(b, 0, 1900)

    RENDER_DIR.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as tf:
        json.dump(b.cmds, tf)
        script_path = tf.name

    try:
        res = subprocess.run(
            [FIGCRAFT, "run", script_path, "--out", str(DESIGN_FILE)],
            capture_output=True, text=True, check=False,
        )
        if res.returncode != 0:
            print("FIGCRAFT RUN FAILED:", res.returncode)
            print(res.stdout[-2000:])
            print(res.stderr[-2000:])
            raise SystemExit(1)
        print(f"Created {DESIGN_FILE} ({len(b.cmds)} commands)")

        info = subprocess.run([FIGCRAFT, "info", str(DESIGN_FILE)], capture_output=True, text=True)
        print(info.stdout)

        exp = subprocess.run(
            [FIGCRAFT, "export", "--out", str(RENDER_DIR), "--format", "png", "--scale", "1", str(DESIGN_FILE)],
            capture_output=True, text=True, check=False,
        )
        if exp.returncode != 0:
            print("EXPORT FAILED:", exp.stderr)
            raise SystemExit(1)
        print(exp.stderr.strip() or exp.stdout.strip())
    finally:
        os.unlink(script_path)


if __name__ == "__main__":
    main()
