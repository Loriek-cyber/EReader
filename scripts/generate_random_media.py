#!/usr/bin/env python3
"""
Generates randomized valid audiobook (.m4b), ebook (.epub), external metadata (.json),
and a ground-truth manifest.json for EReader unit and instrumentation verification.

Uses only the Python standard library and ffmpeg.
"""

import argparse
import json
import os
import random
import secrets
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile
from xml.sax.saxutils import escape


BOOK_ADJECTIVES = [
    "Notturna", "Silente", "Perduta", "Antica", "Oscura", "Segreta",
    "Lontana", "Eterna", "Sospesa", "Svelata", "Astrale", "Velata",
    "Inattesa", "Dimenticata", "Nascosta", "Vèra", "Limpidà", "Boreale",
]

BOOK_NOUNS = [
    "Cronaca", "Sinfonia", "Mappa", "Biblioteca", "Odissea", "Memoria",
    "Sentinella", "Torre", "Stagione", "Ombra", "Costellazione", "Riva",
    "Soglia", "Lanterna", "Cittadella", "Erèdità", "Voce", "Bussola",
]

BOOK_COMPLEMENTS = [
    "del Vento", "delle Nebbie", "dell'Alba", "d'Inverno", "del Nord",
    "di Pietra", "sul Confine", "tra le Stelle", "d'Ambra", "del Silenzio",
    "dei Sogni", "dell'Orizzonte", "di Vetro", "del Tempo", "d'Oltremare",
]

FIRST_NAMES = [
    "Elena", "Marco", "Lucia", "Matteo", "Chiara", "Lorenzo", "Sofia",
    "Davide", "Beatrice", "Tommaso", "Valeria", "Federico", "Giulia",
    "Niccolò", "Arianna", "Gabriele", "Camilla", "Edoardo",
]

LAST_NAMES = [
    "Ferrantè", "Moretti", "Bellini", "Rinaldi", "Visconti", "Marchetti",
    "DeLuca", "Sartori", "Lombardi", "Galli", "Ferri", "Conti",
    "Mancini", "Brambilla", "D'Amico", "Valenti", "Neri", "Pellegrini",
]

CHAPTER_THEMES = [
    "Risveglio nella valle", "Sentiero d'inverno", "Lettera sigillata",
    "Voci oltre il ponte", "Archivio sommerso", "Orizzonte d'acciaio",
    "Passi nella bruma", "Rifugio sul crinale", "Eco del faro",
    "Diario di bordo", "Notte alla stazione", "Traccia nel bosco",
    "Specchio d'acqua", "Segnale lontano", "Ritorno al porto",
    "Chiave di bronzo", "Giardino d'ombra", "Ultimo incrocio",
    "Memorià d'estate", "Città di pietra", "Vento d'autunno",
    "Orologio fermo", "Ponte sospeso", "Cielo d'ardesia",
]

PROSE_SENTENCES = [
    "La luce obliqua del tardo pomeriggio attraversava le vetrate alte della sala e disegnava ombre lunghe sui tavoli di legno scuro.",
    "Tra gli scaffali silenziosi si udiva soltanto il fruscio regolare delle pagine voltate con cura e il ticchettio lontano di un pendolo.",
    "Ogni annotazione a margine sembrava dialogare con una mano diversa, come se il volume avesse attraversato generazioni di lettori attenti.",
    "Fuori dal porto il vento cambiò direzione prima del tramonto, portando con sé l'odore salmastro della marea che risaliva il canale.",
    "Sulla mappa piegata in quattro erano stati segnati a matita i sentieri secondari che aggiravano la cresta rocciosa verso oriente.",
    "Nessuno ricordava con esattezza l'anno in cui la torre di osservazione era stata chiusa, ma la lanterna in cima conservava ancora il vetro intatto.",
    "Il diario riportava date precise, coordinate incomplete e brevi appunti sul mutare delle correnti lungo la costa settentrionale.",
    "Quando la pioggia cessò di battere sui tetti di ardesia, l'aria divenne improvvisamente limpida e lasciò intravedere le cime innevate.",
    "Le lettere conservate nella cassetta di ferro erano legate con uno spago sottile e numerate in ordine inverso rispetto alla partenza.",
    "Nel silenzio della biblioteca centrale, anche un passo appena accennato risuonava sul pavimento in pietra levigata.",
    "L'accordo tra i viaggiatori prevedeva di attendere il primo segnale luminoso prima di lasciare il molo principale.",
    "Dietro la rilegatura consumata si celava un foglio piegato con cura contenente l'indice completo delle spedizioni precedenti.",
]


class TreeNode:
    def __init__(self, title, level, own_duration_ms=0, children=None):
        self.title = title
        self.level = level
        self.own_duration_ms = own_duration_ms
        self.children = list(children) if children else []
        self.index = 0
        self.start_ms = 0
        self.rolled_up_duration_ms = own_duration_ms
        self.expected_snippet = ""
        self.min_content_length = 0
        self.start_page = 0
        self.end_page = 0

    @property
    def is_leaf(self):
        return len(self.children) == 0


def pick_unique_title(rng, used_titles, prefix=""):
    for _ in range(100):
        adj = rng.choice(BOOK_ADJECTIVES)
        noun = rng.choice(BOOK_NOUNS)
        comp = rng.choice(BOOK_COMPLEMENTS)
        suffix = rng.randint(100, 9999)
        candidate = f"{prefix}{noun} {adj} {comp} #{suffix}".strip()
        if candidate not in used_titles:
            used_titles.add(candidate)
            return candidate
    fallback = f"{prefix}Titolo {rng.randint(10000, 99999)}".strip()
    used_titles.add(fallback)
    return fallback


def pick_unique_person(rng, used_people):
    # Strictly two whitespace-separated tokens so epub4j Author(first, last) round-trips identically
    for _ in range(100):
        first = rng.choice(FIRST_NAMES)
        last = rng.choice(LAST_NAMES)
        candidate = f"{first} {last}"
        if candidate not in used_people:
            used_people.add(candidate)
            return candidate
    fallback = f"Autore Test{rng.randint(100, 999)}"
    used_people.add(fallback)
    return fallback


def pick_chapter_label(rng):
    base = rng.choice(CHAPTER_THEMES)
    code = rng.randint(10, 99)
    return f"{base} ({code})"


def build_random_hierarchy(rng, is_audio):
    roots = []
    include_prologue = rng.random() < 0.5
    include_appendix = rng.random() < 0.5
    num_parts = rng.randint(2, 4)

    if include_prologue:
        dur = rng.choice([5000, 6000, 7000, 8000]) if is_audio else 0
        roots.append(TreeNode(f"Prologo — {pick_chapter_label(rng)}", level=0, own_duration_ms=dur))

    level2_count = 0
    leaf_count = 1 if include_prologue else 0

    for p in range(1, num_parts + 1):
        part_node = TreeNode(
            f"Parte {p} — {pick_chapter_label(rng)}",
            level=0,
            own_duration_ms=2000 if is_audio else 0,
        )
        num_sub = rng.randint(1, 3)
        for s in range(1, num_sub + 1):
            # Force at least one level-2 subchapter in the tree
            must_force_sub = (p == 1 and s == 1)
            add_level2 = must_force_sub or (rng.random() < 0.45)
            if add_level2:
                ch_node = TreeNode(
                    f"{p}.{s} {pick_chapter_label(rng)}",
                    level=1,
                    own_duration_ms=2000 if is_audio else 0,
                )
                num_l2 = rng.randint(1, 2)
                for sub_idx in range(1, num_l2 + 1):
                    dur = rng.choice([5000, 6000, 7000, 8000]) if is_audio else 0
                    ch_node.children.append(
                        TreeNode(
                            f"{p}.{s}.{sub_idx} {pick_chapter_label(rng)}",
                            level=2,
                            own_duration_ms=dur,
                        )
                    )
                    level2_count += 1
                    leaf_count += 1
                part_node.children.append(ch_node)
            else:
                dur = rng.choice([5000, 6000, 7000, 8000]) if is_audio else 0
                part_node.children.append(
                    TreeNode(
                        f"{p}.{s} {pick_chapter_label(rng)}",
                        level=1,
                        own_duration_ms=dur,
                    )
                )
                leaf_count += 1
        roots.append(part_node)

    if include_appendix or leaf_count < 3:
        dur = rng.choice([5000, 6000, 7000, 8000]) if is_audio else 0
        roots.append(TreeNode(f"Appendice — {pick_chapter_label(rng)}", level=0, own_duration_ms=dur))

    if level2_count == 0:
        raise RuntimeError("Internal generator error: expected at least one level-2 node")
    return roots


def flatten_preorder(roots):
    flat = []

    def walk(nodes):
        for node in nodes:
            flat.append(node)
            if node.children:
                walk(node.children)

    walk(roots)
    for idx, node in enumerate(flat, start=1):
        node.index = idx
    return flat


def rollup_audio_durations(node):
    if not node.children:
        node.rolled_up_duration_ms = node.own_duration_ms
        return node.start_ms + node.own_duration_ms
    max_end = node.start_ms + node.own_duration_ms
    for child in node.children:
        max_end = max(max_end, rollup_audio_durations(child))
    node.rolled_up_duration_ms = max(node.own_duration_ms, max_end - node.start_ms)
    return max_end


def generate_cover_jpeg(rng, out_path):
    # Pick rich saturated dark/mid colors for visible covers
    r = rng.randint(35, 210)
    g = rng.randint(35, 210)
    b = rng.randint(35, 210)
    hex_color = f"0x{r:02x}{g:02x}{b:02x}"
    cmd = [
        "ffmpeg", "-y", "-loglevel", "error",
        "-f", "lavfi",
        "-i", f"color=c={hex_color}:s=256x256",
        "-frames:v", "1",
        out_path,
    ]
    subprocess.run(cmd, check=True)


def escape_ffmetadata(value):
    escaped = []
    for ch in value:
        if ch in ("\\", "=", ";", "#"):
            escaped.append("\\" + ch)
        elif ch == "\n":
            escaped.append("\\\n")
        else:
            escaped.append(ch)
    return "".join(escaped)


def generate_random_audiobook(rng, output_dir, work_dir, used_titles, used_people):
    title = pick_unique_title(rng, used_titles)
    author = pick_unique_person(rng, used_people)
    narrator = pick_unique_person(rng, used_people)
    roots = build_random_hierarchy(rng, is_audio=True)
    flat = flatten_preorder(roots)

    cursor_ms = 0
    for node in flat:
        node.start_ms = cursor_ms
        cursor_ms += node.own_duration_ms
    total_duration_ms = cursor_ms

    for root in roots:
        rollup_audio_durations(root)

    cover_path = os.path.join(work_dir, "audio_cover.jpg")
    generate_cover_jpeg(rng, cover_path)

    ffmeta_path = os.path.join(work_dir, "ffmetadata.txt")
    lines = [
        ";FFMETADATA1",
        f"title={escape_ffmetadata(title)}",
        f"artist={escape_ffmetadata(author)}",
        f"composer={escape_ffmetadata(narrator)}",
        f"album={escape_ffmetadata(title)}",
        "genre=Audiobook",
    ]
    for node in flat:
        end_ms = node.start_ms + node.own_duration_ms
        raw_chapter_title = ("  " * node.level) + node.title
        lines.extend([
            "[CHAPTER]",
            "TIMEBASE=1/1000",
            f"START={node.start_ms}",
            f"END={end_ms}",
            f"title={escape_ffmetadata(raw_chapter_title)}",
        ])

    with open(ffmeta_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    filename = "random_audiobook.m4b"
    out_m4b = os.path.join(output_dir, filename)
    freq = rng.randint(220, 660)
    total_sec = total_duration_ms / 1000.0
    cmd = [
        "ffmpeg", "-y", "-loglevel", "error",
        "-f", "lavfi",
        "-i", f"sine=frequency={freq}:sample_rate=22050:duration={total_sec:.3f}",
        "-i", cover_path,
        "-i", ffmeta_path,
        "-map", "0:a",
        "-map", "1:v",
        "-map_metadata", "2",
        "-map_chapters", "2",
        "-c:a", "aac",
        "-b:a", "32k",
        "-ac", "1",
        "-c:v", "mjpeg",
        "-disposition:v:0", "attached_pic",
        "-f", "ipod",
        "-movflags", "+faststart",
        out_m4b,
    ]
    subprocess.run(cmd, check=True)

    leaves = [n for n in flat if n.is_leaf]
    chapters_manifest = [
        {
            "index": n.index,
            "title": n.title,
            "level": n.level,
            "startMs": n.start_ms,
            "ownDurationMs": n.own_duration_ms,
            "rolledUpDurationMs": n.rolled_up_duration_ms,
            "isLeaf": n.is_leaf,
        }
        for n in flat
    ]

    return {
        "filename": filename,
        "title": title,
        "author": author,
        "narrator": narrator,
        "hasCover": True,
        "totalDurationMs": total_duration_ms,
        "rootCount": len(roots),
        "totalNodes": len(flat),
        "leafCount": len(leaves),
        "leafIndices": [n.index for n in leaves],
        "chapters": chapters_manifest,
    }


def first_leaf_of(node):
    if node.is_leaf:
        return node
    return first_leaf_of(node.children[0])


def build_leaf_xhtml(rng, node):
    num_paragraphs = rng.randint(4, 7)
    token = f"{rng.randint(100000, 999999):06d}"
    snippet = f"Sentinel phrase EBOOK-CH-{node.index}-{token} confirms chapter body integrity."
    node.expected_snippet = snippet

    paragraphs = []
    snippet_pos = rng.randint(0, num_paragraphs - 1)
    for p_idx in range(num_paragraphs):
        sentences = [rng.choice(PROSE_SENTENCES) for _ in range(rng.randint(2, 4))]
        if p_idx == snippet_pos:
            sentences.append(snippet)
        paragraphs.append(" ".join(sentences))

    body_paragraphs = "\n    ".join(f"<p>{escape(p)}</p>" for p in paragraphs)
    xhtml = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" '
        '"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="it">\n'
        "<head>\n"
        f"  <title>{escape(node.title)}</title>\n"
        "</head>\n"
        "<body>\n"
        f"  <h1>{escape(node.title)}</h1>\n"
        f"  {body_paragraphs}\n"
        "</body>\n"
        "</html>\n"
    )
    plain_len = len(node.title) + sum(len(p) for p in paragraphs)
    node.min_content_length = max(len(snippet) + 20, plain_len // 2)
    return xhtml


def render_ncx_navpoints(nodes, play_order_counter, indent="    "):
    parts = []
    for node in nodes:
        play_order = play_order_counter[0]
        play_order_counter[0] += 1
        target_leaf = first_leaf_of(node)
        href = f"ch_{target_leaf.index}.xhtml"
        parts.append(f'{indent}<navPoint id="navPoint-{node.index}" playOrder="{play_order}">')
        parts.append(f"{indent}  <navLabel><text>{escape(node.title)}</text></navLabel>")
        parts.append(f'{indent}  <content src="{href}"/>')
        if node.children:
            parts.append(render_ncx_navpoints(node.children, play_order_counter, indent + "  "))
        parts.append(f"{indent}</navPoint>")
    return "\n".join(parts)


def generate_random_ebook(rng, output_dir, work_dir, used_titles, used_people):
    title = pick_unique_title(rng, used_titles)
    author = pick_unique_person(rng, used_people)
    roots = build_random_hierarchy(rng, is_audio=False)
    flat = flatten_preorder(roots)
    leaves = [n for n in flat if n.is_leaf]

    cover_path = os.path.join(work_dir, "ebook_cover.jpg")
    generate_cover_jpeg(rng, cover_path)
    with open(cover_path, "rb") as f:
        cover_bytes = f.read()

    leaf_xhtml_map = {}
    for leaf in leaves:
        leaf_xhtml_map[f"OEBPS/ch_{leaf.index}.xhtml"] = build_leaf_xhtml(rng, leaf).encode("utf-8")

    book_uuid = str(uuid.UUID(int=rng.getrandbits(128), version=4))
    container_xml = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">\n'
        "  <rootfiles>\n"
        '    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>\n'
        "  </rootfiles>\n"
        "</container>\n"
    ).encode("utf-8")

    manifest_items = [
        '    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>',
        '    <item id="cover-image" href="cover.jpg" media-type="image/jpeg"/>',
    ]
    spine_items = []
    for leaf in leaves:
        item_id = f"ch_{leaf.index}"
        manifest_items.append(
            f'    <item id="{item_id}" href="ch_{leaf.index}.xhtml" media-type="application/xhtml+xml"/>'
        )
        spine_items.append(f'    <itemref idref="{item_id}"/>')

    content_opf = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="BookId" version="2.0">\n'
        '  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">\n'
        f"    <dc:title>{escape(title)}</dc:title>\n"
        f'    <dc:creator opf:role="aut">{escape(author)}</dc:creator>\n'
        "    <dc:language>it</dc:language>\n"
        f'    <dc:identifier id="BookId" opf:scheme="UUID">urn:uuid:{book_uuid}</dc:identifier>\n'
        '    <meta name="cover" content="cover-image"/>\n'
        "  </metadata>\n"
        "  <manifest>\n"
        + "\n".join(manifest_items)
        + "\n  </manifest>\n"
        '  <spine toc="ncx">\n'
        + "\n".join(spine_items)
        + "\n  </spine>\n"
        "</package>\n"
    ).encode("utf-8")

    nav_xml = render_ncx_navpoints(roots, [1])
    toc_ncx = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" '
        '"http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">\n'
        '<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">\n'
        "  <head>\n"
        f'    <meta name="dtb:uid" content="urn:uuid:{book_uuid}"/>\n'
        '    <meta name="dtb:depth" content="3"/>\n'
        '    <meta name="dtb:totalPageCount" content="0"/>\n'
        '    <meta name="dtb:maxPageNumber" content="0"/>\n'
        "  </head>\n"
        f"  <docTitle><text>{escape(title)}</text></docTitle>\n"
        "  <navMap>\n"
        f"{nav_xml}\n"
        "  </navMap>\n"
        "</ncx>\n"
    ).encode("utf-8")

    filename = "random_ebook.epub"
    out_epub = os.path.join(output_dir, filename)
    with zipfile.ZipFile(out_epub, "w") as zf:
        # mimetype MUST be first and stored uncompressed per EPUB specification
        zf.writestr("mimetype", b"application/epub+zip", compress_type=zipfile.ZIP_STORED)
        zf.writestr("META-INF/container.xml", container_xml, compress_type=zipfile.ZIP_DEFLATED)
        zf.writestr("OEBPS/content.opf", content_opf, compress_type=zipfile.ZIP_DEFLATED)
        zf.writestr("OEBPS/toc.ncx", toc_ncx, compress_type=zipfile.ZIP_DEFLATED)
        zf.writestr("OEBPS/cover.jpg", cover_bytes, compress_type=zipfile.ZIP_DEFLATED)
        for arcname, content in leaf_xhtml_map.items():
            zf.writestr(arcname, content, compress_type=zipfile.ZIP_DEFLATED)

    chapters_manifest = [
        {
            "index": n.index,
            "title": n.title,
            "level": n.level,
            "isLeaf": n.is_leaf,
            "expectedSnippet": n.expected_snippet,
            "minContentLength": n.min_content_length,
        }
        for n in flat
    ]

    return {
        "roots": roots,
        "manifest": {
            "filename": filename,
            "title": title,
            "author": author,
            "hasCover": True,
            "rootCount": len(roots),
            "totalNodes": len(flat),
            "leafCount": len(leaves),
            "leafIndices": [n.index for n in leaves],
            "chapters": chapters_manifest,
        },
    }


def format_timestamp_hms(ms):
    total_sec, rem_ms = divmod(max(0, int(ms)), 1000)
    hours, rem_sec = divmod(total_sec, 3600)
    mins, secs = divmod(rem_sec, 60)
    if rem_ms == 0:
        return f"{hours:02d}:{mins:02d}:{secs:02d}"
    return f"{hours:02d}:{mins:02d}:{secs:02d}.{rem_ms:03d}"


def generate_random_audiobook_metadata_json(rng, output_dir, total_duration_ms, used_titles, used_people):
    title = pick_unique_title(rng, used_titles)
    author = pick_unique_person(rng, used_people)
    narrator = pick_unique_person(rng, used_people)

    num_roots = rng.randint(2, 3)
    leaf_counts = [rng.randint(1, 3) for _ in range(num_roots)]
    total_leaves = sum(leaf_counts)
    base_dur = max(1000, total_duration_ms // total_leaves)

    chapters_json = []
    flat_leaves = []
    cursor_ms = 0
    leaf_remaining = total_leaves

    for r_idx in range(1, num_roots + 1):
        part_title = f"Sezione Custom {r_idx} — {pick_chapter_label(rng)}"
        part_start = cursor_ms
        children = []
        for c_idx in range(1, leaf_counts[r_idx - 1] + 1):
            leaf_remaining -= 1
            if leaf_remaining == 0:
                end_ms = max(cursor_ms + 1000, total_duration_ms)
            else:
                end_ms = cursor_ms + base_dur
            leaf_title = f"Capitolo Custom {r_idx}.{c_idx} — {pick_chapter_label(rng)}"
            children.append({
                "title": leaf_title,
                "start": format_timestamp_hms(cursor_ms),
                "end": format_timestamp_hms(end_ms),
            })
            flat_leaves.append(leaf_title)
            cursor_ms = end_ms

        chapters_json.append({
            "title": part_title,
            "start": format_timestamp_hms(part_start),
            "end": format_timestamp_hms(cursor_ms),
            "children": children,
        })

    payload = {
        "title": title,
        "author": author,
        "narrator": narrator,
        "totalDurationMs": total_duration_ms,
        "chapters": chapters_json,
    }

    filename = "random_audiobook_metadata.json"
    out_path = os.path.join(output_dir, filename)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, indent=2)

    total_nodes = num_roots + total_leaves
    return {
        "filename": filename,
        "title": title,
        "author": author,
        "narrator": narrator,
        "rootCount": num_roots,
        "totalNodes": total_nodes,
        "leafCount": total_leaves,
        "firstRootTitle": chapters_json[0]["title"],
        "firstLeafTitle": flat_leaves[0],
    }


def clone_ebook_tree_for_metadata(rng, src_nodes, page_cursor, pages_per_leaf, renamed_flat):
    out_json = []
    for src in src_nodes:
        new_title = f"Custom {src.title}"
        if src.is_leaf:
            start_page = page_cursor[0]
            end_page = start_page + pages_per_leaf - 1
            page_cursor[0] = end_page + 1
            entry = {
                "title": new_title,
                "startPage": start_page,
                "endPage": end_page,
            }
            renamed_flat.append({
                "index": src.index,
                "title": new_title,
                "level": src.level,
                "isLeaf": True,
                "startPage": start_page,
                "endPage": end_page,
            })
            out_json.append(entry)
        else:
            # Reserve slot in flat pre-order list before descending into children
            slot = {
                "index": src.index,
                "title": new_title,
                "level": src.level,
                "isLeaf": False,
                "startPage": 0,
                "endPage": 0,
            }
            renamed_flat.append(slot)
            children_json = clone_ebook_tree_for_metadata(
                rng, src.children, page_cursor, pages_per_leaf, renamed_flat
            )
            start_page = children_json[0]["startPage"]
            end_page = children_json[-1]["endPage"]
            slot["startPage"] = start_page
            slot["endPage"] = end_page
            out_json.append({
                "title": new_title,
                "startPage": start_page,
                "endPage": end_page,
                "children": children_json,
            })
    return out_json


def generate_random_ebook_metadata_json(rng, output_dir, ebook_roots, used_titles, used_people):
    title = pick_unique_title(rng, used_titles)
    author = pick_unique_person(rng, used_people)

    leaf_count = sum(1 for n in flatten_preorder(ebook_roots) if n.is_leaf)
    pages_per_leaf = rng.randint(5, 18)
    total_pages = max(120, leaf_count * pages_per_leaf + rng.randint(10, 60))

    renamed_flat = []
    chapters_json = clone_ebook_tree_for_metadata(
        rng, ebook_roots, [1], pages_per_leaf, renamed_flat
    )

    payload = {
        "title": title,
        "author": author,
        "totalPages": total_pages,
        "chapters": chapters_json,
    }

    filename = "random_ebook_metadata.json"
    out_path = os.path.join(output_dir, filename)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, indent=2)

    first_leaf = next(ch for ch in renamed_flat if ch["isLeaf"])
    return {
        "filename": filename,
        "title": title,
        "author": author,
        "totalPages": total_pages,
        "rootCount": len(chapters_json),
        "totalNodes": len(renamed_flat),
        "leafCount": leaf_count,
        "firstRootTitle": chapters_json[0]["title"],
        "firstLeafIndex": first_leaf["index"],
        "firstLeafTitle": first_leaf["title"],
        "firstLeafStartPage": first_leaf["startPage"],
        "firstLeafEndPage": first_leaf["endPage"],
        "chapters": renamed_flat,
    }


def write_summary_markdown(summary_path, manifest):
    ab = manifest["audiobook"]
    eb = manifest["ebook"]
    ab_json = manifest["audiobookMetadataJson"]
    eb_json = manifest["ebookMetadataJson"]
    lines = [
        "### Random Media Fixtures Generated",
        "",
        f"- **Seed**: `{manifest['seed']}`",
        "",
        "| Artifact | Title | Author / Narrator | Chapters (Roots / Total / Leaves) | Size / Duration |",
        "|---|---|---|---|---|",
        f"| `{ab['filename']}` | {ab['title']} | {ab['author']} / {ab['narrator']} | {ab['rootCount']} / {ab['totalNodes']} / {ab['leafCount']} | {ab['totalDurationMs'] / 1000.0:.1f}s |",
        f"| `{eb['filename']}` | {eb['title']} | {eb['author']} | {eb['rootCount']} / {eb['totalNodes']} / {eb['leafCount']} | {len(eb['chapters'])} TOC nodes |",
        f"| `{ab_json['filename']}` | {ab_json['title']} | {ab_json['author']} / {ab_json['narrator']} | {ab_json['rootCount']} / {ab_json['totalNodes']} / {ab_json['leafCount']} | JSON override |",
        f"| `{eb_json['filename']}` | {eb_json['title']} | {eb_json['author']} | {eb_json['rootCount']} / {eb_json['totalNodes']} / {eb_json['leafCount']} | {eb_json['totalPages']} pages |",
        "",
    ]
    parent = os.path.dirname(os.path.abspath(summary_path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    with open(summary_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))


def main():
    parser = argparse.ArgumentParser(
        description="Generate random M4B audiobook, EPUB ebook, and JSON metadata fixtures."
    )
    parser.add_argument(
        "--output-dir",
        required=True,
        help="Directory where random_audiobook.m4b, random_ebook.epub, JSONs, and manifest.json are written.",
    )
    parser.add_argument(
        "--seed",
        default=None,
        help="Optional integer RNG seed for reproducible fixtures.",
    )
    parser.add_argument(
        "--summary-md",
        default=None,
        help="Optional path to write a Markdown summary of the generated fixtures.",
    )
    args = parser.parse_args()

    if shutil.which("ffmpeg") is None:
        print("ERROR: ffmpeg binary not found on PATH.", file=sys.stderr)
        sys.exit(1)

    if args.seed is not None and str(args.seed).strip() != "":
        seed = int(str(args.seed).strip())
    else:
        seed = secrets.randbits(32)

    rng = random.Random(seed)
    output_dir = os.path.abspath(args.output_dir)
    os.makedirs(output_dir, exist_ok=True)

    used_titles = set()
    used_people = set()

    work_dir = tempfile.mkdtemp(prefix="ereader_gen_")
    try:
        audiobook_manifest = generate_random_audiobook(
            rng, output_dir, work_dir, used_titles, used_people
        )
        ebook_result = generate_random_ebook(
            rng, output_dir, work_dir, used_titles, used_people
        )
        audiobook_json_manifest = generate_random_audiobook_metadata_json(
            rng, output_dir, audiobook_manifest["totalDurationMs"], used_titles, used_people
        )
        ebook_json_manifest = generate_random_ebook_metadata_json(
            rng, output_dir, ebook_result["roots"], used_titles, used_people
        )
    finally:
        shutil.rmtree(work_dir, ignore_errors=True)

    manifest = {
        "seed": seed,
        "audiobook": audiobook_manifest,
        "ebook": ebook_result["manifest"],
        "audiobookMetadataJson": audiobook_json_manifest,
        "ebookMetadataJson": ebook_json_manifest,
    }

    manifest_path = os.path.join(output_dir, "manifest.json")
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)

    if args.summary_md:
        write_summary_markdown(args.summary_md, manifest)

    print(
        f"Generated random media fixtures (seed={seed}) in {output_dir}: "
        f"audiobook='{audiobook_manifest['title']}' ({audiobook_manifest['totalNodes']} nodes / {audiobook_manifest['leafCount']} leaves), "
        f"ebook='{ebook_result['manifest']['title']}' ({ebook_result['manifest']['totalNodes']} nodes / {ebook_result['manifest']['leafCount']} leaves)"
    )


if __name__ == "__main__":
    main()
