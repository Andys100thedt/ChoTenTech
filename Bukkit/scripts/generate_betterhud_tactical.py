#!/usr/bin/env python3
"""Generate ChoTenTech's BetterHud resources in an installed BetterHud data folder."""
from __future__ import annotations

import argparse
from copy import deepcopy
import re
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageOps
import yaml

from betterhud_effect_icons import write_atlas

COLORS = {
    "cyan": "#00FFFF",
    "neon_green": "#39FF14",
    "yellow": "#FFFF00",
    "orange": "#FF8C00",
    "danger": "#FB6E6E",
    "red": "#FF3232",
    "white": "#FFFFFF",
    "black": "#141414",
}
DESTROYED_BAND = 0
FULL_BAND = 14
DEPLETED_BAND = 15  # zero toughness without destruction
HEALTH_BANDS = 16
HEAT = {"safe": "cyan", "warm": "neon_green", "danger": "danger", "fault": "red"}
FONT = "jpdz9x9_font"
BORDER_WIDTH = 2
HEAT_FILL_SCALE = 2
HUD_BASELINE_CORRECTION = 54  # BetterHud offsets the packed glyphs upward from the layout coordinates.
RIGHT_MARGIN = 6
BOTTOM_MARGIN = 6
HEAT_SIZE = (124, 27)
NOTICE_SIZE = (HEAT_SIZE[0], 30)
NOTICE_GAP = 5
STA_WIDTH = 144
STA_HEIGHT = 4
STA_CENTER_X = 5
STA_LEFT_NUDGE = 3
STA_BARS = ("stamina", "handstamina")
BODY_SCALE = 1.7
BODY_X = 4
PART_GAP = 2
BODY_LEFT_OFFSETS = {0: 0, 1: -15, 2: -36, 3: -55}
# The anatomy leaves before the original information starts entering.
INFO_TOP_OFFSETS = {4: -244, 5: -171, 6: -95, 7: -39, 8: 0}
LEGACY_INFO = {
    "level": ("levelinfo-layout.yml", "level_info"),
    "xpbar": ("default-layout.yml", "xpbar"),
    "money": ("default-layout.yml", "money"),
    "gems": ("default-layout.yml", "gems"),
    "coords": ("default-layout.yml", "coords"),
    "top": ("default-layout.yml", "top"),
    "name": ("default-layout.yml", "name"),
    "ping": ("default-layout.yml", "ping"),
    "playerhead": ("default-layout.yml", "playerhead"),
}

# The existing 32×64 sprites share one canvas; seven overlaid parts form one silhouette.
# The body and stomach use non-overlapping crops from the stock torso sprite.
PARTS = {
    "head": {"asset": "bodyhealth_full_head.png"},
    "body": {"asset": "bodyhealth_full_body.png", "crop": (16, 28), "height_multiplier": 1.6},
    "stomach": {"asset": "bodyhealth_full_body.png", "crop": (28, 40)},
    "left_arm": {"asset": "bodyhealth_full_arm_left.png", "height_multiplier": 1.25},
    "right_arm": {"asset": "bodyhealth_full_arm_right.png", "height_multiplier": 1.25},
    "left_leg": {"asset": "bodyhealth_full_leg_left.png", "foot": "bodyhealth_full_foot_left.png"},
    "right_leg": {"asset": "bodyhealth_full_leg_right.png", "foot": "bodyhealth_full_foot_right.png"},
}


def rgba(value: str, alpha: int = 255) -> tuple[int, int, int, int]:
    value = value.removeprefix("#")
    return int(value[:2], 16), int(value[2:4], 16), int(value[4:6], 16), alpha


def panel(path: Path, size: tuple[int, int], border: str, fill: tuple[int, int, int, int],
          *, temperature: bool = False) -> None:
    width, height = size
    image = Image.new("RGBA", size)
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 0, image.width - 1, image.height - 1),
                   fill=fill, outline=rgba(border), width=1)
    if temperature:
        center = width // 2
        draw.line((center, 5, center, 14), fill=rgba(border, 108), width=1)
        draw.rectangle((7, 18, width - 8, 22),
                       fill=(0, 0, 0, 255))
    image.save(path)


def solid(path: Path, width: int, height: int, color: str) -> None:
    Image.new("RGBA", (width, height), rgba(color)).save(path)


def stamina_bar(source: Path, path: Path, *, green: bool, mirrored: bool) -> None:
    """Reuse the original XP artwork and replace only its cyan hue for ordinary stamina."""
    with Image.open(source) as original:
        image = original.convert("RGBA").resize((STA_WIDTH, STA_HEIGHT), Image.Resampling.NEAREST)
    if green:
        hsv = image.convert("HSV")
        hue, saturation, value = hsv.split()
        cyan = hue.point(lambda channel: 255 if 107 <= channel <= 145 else 0)
        hue = hue.point(lambda channel: 85 if 107 <= channel <= 145 else channel)
        tinted = Image.merge("HSV", (hue, saturation, value)).convert("RGBA")
        tinted.putalpha(image.getchannel("A"))
        image = Image.composite(tinted, image, cyan)
    if mirrored:
        image = ImageOps.mirror(image)
    image.save(path)


def hide_vanilla_exp(root: Path) -> None:
    overlay = root / "vanilla-overlay" / "assets/minecraft/textures/gui/sprites/hud"
    overlay.mkdir(parents=True, exist_ok=True)
    for part in ("background", "progress"):
        Image.new("RGBA", (182, 5)).save(overlay / f"experience_bar_{part}.png")

    config = root / "config.yml"
    source = config.read_text(encoding="utf-8")
    parsed = yaml.safe_load(source)
    entry = f"{root.name}/vanilla-overlay"
    if entry in (parsed.get("merge-other-folders") or []):
        return
    lines = source.splitlines(keepends=True)
    index = next(i for i, line in enumerate(lines) if line.startswith("merge-other-folders:"))
    if parsed.get("merge-other-folders"):
        lines.insert(index + 1, f"- {entry}\n")
    else:
        lines[index:index + 1] = ["merge-other-folders:\n", f"- {entry}\n"]
    config.write_text("".join(lines), encoding="utf-8", newline="")


def yaml_dump(path: Path, value: dict) -> None:
    path.write_text(yaml.safe_dump(value, allow_unicode=True, sort_keys=False, width=120), encoding="utf-8")


def number_condition(key: str, operation: str, value: int) -> dict:
    return {"first": f"(number)papi:chotentech_tacticalhud_{key}", "second": value, "operation": operation}


def string_condition(key: str, operation: str, value: str) -> dict:
    return {"first": f"papi:chotentech_tacticalhud_{key}", "second": f"'{value}'", "operation": operation}


def health_color(band: int) -> tuple[tuple[int, int, int, int], tuple[int, int, int, int]]:
    """Return contour/fill colors for one of the 16 part-health states."""
    if band == DESTROYED_BAND:
        return rgba(COLORS["black"]), rgba(COLORS["black"], 156)
    if band == DEPLETED_BAND:
        return rgba("#8B0000"), rgba("#4B0000", 190)
    if band == FULL_BAND:
        return rgba(COLORS["cyan"]), (165, 178, 183, 156)
    stops = [(1, COLORS["red"]), (6, COLORS["orange"]), (9, COLORS["yellow"]),
             (13, COLORS["neon_green"])]
    for (low, start), (high, end) in zip(stops, stops[1:]):
        if low <= band <= high:
            t = (band - low) / (high - low)
            a, b = rgba(start), rgba(end)
            rgb = tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))
            saturated = tuple(round(channel * 0.9) if channel < 255 else 255 for channel in rgb)
            dark = tuple(round(channel * 0.43) for channel in saturated)
            return (*saturated, 255), (*dark, 156)
    raise ValueError(f"Invalid health band: {band}")


def recolor_silhouette(source_path: Path, output_path: Path, band: int,
                       crop: tuple[int, int] | None = None, foot: Path | None = None,
                       height_multiplier: float = 1) -> tuple[int, int]:
    """Scale and trim the sprite before painting its two-pixel outline."""
    source = Image.open(source_path).convert("RGBA")
    if foot is not None:
        source.alpha_composite(Image.open(foot).convert("RGBA"))
    if crop is not None:
        top, bottom = crop
        cropped = source.crop((0, top, source.width, bottom))
        aligned = Image.new("RGBA", source.size, (0, 0, 0, 0))
        aligned.alpha_composite(cropped, (0, top))
        source = aligned

    contour, fill = health_color(band)
    size = (round(source.width * BODY_SCALE), round(source.height * BODY_SCALE))
    silhouette = source.getchannel("A").resize(size, Image.Resampling.NEAREST)
    silhouette = silhouette.point(lambda alpha: 255 if alpha else 0)
    bounds = silhouette.getbbox()
    if bounds is None:
        raise ValueError(f"No visible pixels in {source_path}")
    silhouette = silhouette.crop(bounds)
    size = (silhouette.width, round(silhouette.height * height_multiplier))
    silhouette = silhouette.resize(size, Image.Resampling.NEAREST)
    padded = ImageOps.expand(silhouette, border=BORDER_WIDTH, fill=0)
    interior = padded.filter(ImageFilter.MinFilter(BORDER_WIDTH * 2 + 1)).crop(
        (BORDER_WIDTH, BORDER_WIDTH, size[0] + BORDER_WIDTH, size[1] + BORDER_WIDTH))
    output = Image.new("RGBA", size, (0, 0, 0, 0))
    output.paste(contour, mask=silhouette)
    output.paste(fill, mask=interior)
    output.save(output_path)
    return size


def limb_positions(sizes: dict[str, tuple[int, int]]) -> dict[str, tuple[int, int]]:
    body_width, body_height = sizes["body"]
    body_x = sizes["left_arm"][0] + PART_GAP
    body_y = sizes["head"][1] + PART_GAP
    stomach_y = body_y + body_height + PART_GAP
    legs_y = stomach_y + sizes["stomach"][1] + PART_GAP
    legs_width = sizes["left_leg"][0] + PART_GAP + sizes["right_leg"][0]
    legs_x = body_x + (body_width - legs_width) // 2
    return {
        "head": (body_x + (body_width - sizes["head"][0]) // 2, 0),
        "body": (body_x, body_y),
        "stomach": (body_x + (body_width - sizes["stomach"][0]) // 2, stomach_y),
        "left_arm": (0, body_y),
        "right_arm": (body_x + body_width + PART_GAP, body_y),
        "left_leg": (legs_x, legs_y),
        "right_leg": (legs_x + sizes["left_leg"][0] + PART_GAP, legs_y),
    }


def slide_existing_info(root: Path) -> None:
    """Slide the existing layouts vertically into their original positions."""
    legacy_layouts = {
        filename: yaml.safe_load((root / "layouts" / filename).read_text(encoding="utf-8"))
        for filename in {filename for filename, _ in LEGACY_INFO.values()}
    }
    frames = {}
    for hud_name, (filename, layout_name) in LEGACY_INFO.items():
        original = legacy_layouts[filename][layout_name]
        hud_file = "player_head" if hud_name == "playerhead" else hud_name
        hud_path = root / "huds" / f"{hud_file}.yml"
        document = yaml.safe_load(hud_path.read_text(encoding="utf-8"))
        bindings = {}
        for number, offset in INFO_TOP_OFFSETS.items():
            name = f"{layout_name}_look_down_{number}"
            frame = deepcopy(original)
            frame["y"] = original.get("y", 0) + offset
            conditions = frame.setdefault("conditions", {})
            condition_id = next(index for index in range(1, len(conditions) + 2)
                                if index not in conditions and str(index) not in conditions)
            conditions[condition_id] = number_condition("frame", "==", number)
            frames[name] = frame
            bindings[number] = {"name": name, "x": 0, "y": 0}
        document[hud_name]["layouts"] = bindings
        yaml_dump(hud_path, document)
    yaml_dump(root / "layouts" / "ctt_look_down.yml", frames)


def patch_default_hud(config_path: Path) -> None:
    """Keep the existing HUDs active and register the body and weapon HUD."""
    if not config_path.exists():
        return
    text = config_path.read_text(encoding="utf-8")
    match = re.search(r"(?m)^default-hud:[ \t]*\r?\n(?P<body>(?:^[ \t]*-[^\r\n]*\r?\n)*)", text)
    if not match:
        raise ValueError(f"default-hud list not found in {config_path}")

    entries = match.group("body").splitlines(keepends=True)
    names = [line.partition("-")[2].partition("#")[0].strip() for line in entries]
    for anchor, huds in (("ping", ("xpbar", "coords")), ("compass", ("money", "gems")),
                         ("noclip", ("level",)), ("quest", ("ctt_tactical",))):
        index = names.index(anchor) + 1 if anchor in names else len(names)
        for name in huds:
            if name not in names:
                entries.insert(index, f"- {name}\n")
                names.insert(index, name)
            index = names.index(name) + 1

    patched = text[:match.start("body")] + "".join(entries) + text[match.end("body"):]
    if patched != text:
        config_path.write_text(patched, encoding="utf-8", newline="")


def generate_effect_hud(root: Path) -> None:
    tactical_assets = root / "assets" / "chotentech" / "tactical"
    sizes = {}
    for part in PARTS:
        with Image.open(tactical_assets / f"{part}_14.png") as image:
            sizes[part] = image.size
    positions = limb_positions(sizes)
    x = BODY_X + max(positions[part][0] + sizes[part][0] for part in sizes) + 5
    asset_path = Path("chotentech/effects")
    glyph_rows = write_atlas(root / "assets" / asset_path)
    yaml_dump(root / "texts" / "ctt_effect_icons.yml", {
        "ctt_effect_icon_font": {"type": "bitmap", "chars": {
            1: {"file": (asset_path / "atlas.png").as_posix(), "codepoints": glyph_rows},
        }},
    })
    layouts = {}
    bindings = {}
    for frame, offset in BODY_LEFT_OFFSETS.items():
        texts = {}
        for slot in range(10):
            y = slot * 23
            texts[slot * 2 + 1] = {
                "name": "ctt_effect_icon_font", "pattern": f"[papi:chotentech_tacticalhud_effecticon_{slot}]",
                "x": 0, "y": y + 6, "layer": 2, "disable-number-format": True,
            }
            texts[slot * 2 + 2] = {
                "name": FONT, "pattern": f"[papi:chotentech_tacticalhud_effectcount_{slot}]",
                "align": "right", "x": 14, "y": y + 7, "scale": 0.45, "layer": 3,
                "outline": True, "disable-number-format": True,
            }
        name = f"ctt_effect_icons_{frame}"
        layouts[name] = {
            "x": x + offset, "y": HUD_BASELINE_CORRECTION + 2, "offset": "left",
            "conditions": {1: number_condition("frame", "==", frame)}, "texts": texts,
        }
        bindings[frame + 1] = {"name": name, "x": 0, "y": 0}
    yaml_dump(root / "layouts" / "ctt_effect_icons.yml", layouts)
    hud_path = root / "huds" / "effect.yml"
    hud = yaml.safe_load(hud_path.read_text(encoding="utf-8"))
    hud["effect"]["layouts"] = bindings
    yaml_dump(hud_path, hud)


def generate(root: Path) -> None:
    assets = root / "assets" / "chotentech" / "tactical"
    assets.mkdir(parents=True, exist_ok=True)
    for folder in ("huds", "layouts", "images", "texts"):
        (root / folder).mkdir(exist_ok=True)

    stock_parts = root / "assets" / "bodyhealth"
    sizes = {}
    for part, metadata in PARTS.items():
        source = stock_parts / metadata["asset"]
        if not source.is_file():
            raise FileNotFoundError(f"Missing existing body-part silhouette: {source}")
        foot = stock_parts / metadata["foot"] if "foot" in metadata else None
        for band in range(HEALTH_BANDS):
            sizes[part] = recolor_silhouette(source, assets / f"{part}_{band:02d}.png", band,
                                            metadata.get("crop"), foot, metadata.get("height_multiplier", 1))

    (assets / "info_panel.png").unlink(missing_ok=True)
    heat_interiors = {"safe": (9, 26, 32, 188), "warm": (15, 34, 12, 188),
                      "danger": (38, 12, 12, 188), "fault": (42, 9, 9, 188)}
    heat_bar_width = HEAT_SIZE[0] - 16
    heat_segments = heat_bar_width * HEAT_FILL_SCALE
    for state, color in HEAT.items():
        border = {"danger": "#FF5151", "fault": "#FF2424"}.get(state, COLORS[color])
        panel(assets / f"heat_{state}.png", HEAT_SIZE, border, heat_interiors[state], temperature=True)
        solid(assets / f"heat_fill_{state}.png", heat_segments, 3 * HEAT_FILL_SCALE, COLORS[color])
    panel(assets / "notice_normal.png", NOTICE_SIZE, COLORS["cyan"], (9, 26, 32, 188))
    panel(assets / "notice_fault.png", NOTICE_SIZE, "#FF2424", (42, 9, 9, 188))

    images = {
        "ctt_notice_normal": {"type": "single", "file": "chotentech/tactical/notice_normal.png"},
        "ctt_notice_fault": {"type": "single", "file": "chotentech/tactical/notice_fault.png"},
    }
    for part in PARTS:
        for band in range(HEALTH_BANDS):
            images[f"ctt_part_{part}_{band:02d}"] = {
                "type": "single", "file": f"chotentech/tactical/{part}_{band:02d}.png"}
    for state in HEAT:
        images[f"ctt_heat_{state}"] = {"type": "single", "file": f"chotentech/tactical/heat_{state}.png"}
        images[f"ctt_heat_fill_{state}"] = {
            "type": "listener", "file": f"chotentech/tactical/heat_fill_{state}.png", "split": heat_segments, "split-type": "left",
            "setting": {"listener": {"class": "placeholder", "value": "(number)papi:chotentech_tacticalhud_heat", "max": "(number)100"}},
        }
    stamina_source = root / "assets" / "chotentech" / "stamina-source"
    for stamina in STA_BARS:
        green = stamina == "stamina"
        mirrored = stamina == "handstamina"
        stamina_bar(stamina_source / "experience_bar_background.png", assets / f"{stamina}_track.png",
                    green=green, mirrored=mirrored)
        stamina_bar(stamina_source / "experience_bar_progress.png", assets / f"{stamina}_fill.png",
                    green=green, mirrored=mirrored)
        images[f"ctt_{stamina}_track"] = {"type": "single", "file": f"chotentech/tactical/{stamina}_track.png"}
        images[f"ctt_{stamina}_fill"] = {
            "type": "listener", "file": f"chotentech/tactical/{stamina}_fill.png",
            "split": STA_WIDTH, "split-type": "right" if mirrored else "left",
            "setting": {"listener": {"class": "placeholder",
                                     "value": f"(number)papi:chotentech_tacticalhud_{stamina}", "max": "(number)100"}},
        }
    yaml_dump(root / "images" / "ctt_tactical.yml", images)

    # Each anatomy layer has 16 mutually exclusive states; no labels, numbers, cards, or meters.
    health_images = {}
    image_index = 1
    for part, (x, y) in limb_positions(sizes).items():
        for band in range(HEALTH_BANDS):
            health_images[str(image_index)] = {
                "name": f"ctt_part_{part}_{band:02d}", "x": x, "y": y, "layer": 1,
                "conditions": {"1": number_condition(f"limbvisual_{part}", "==", band)},
            }
            image_index += 1

    layouts = {}
    huds = {}
    for frame, offset in BODY_LEFT_OFFSETS.items():
        name = f"ctt_tactical_health_{frame}"
        layouts[name] = {
            "x": BODY_X + offset, "y": HUD_BASELINE_CORRECTION + 6, "offset": "left",
            "conditions": {"1": number_condition("frame", "==", frame)},
            "images": deepcopy(health_images),
        }
        huds[str(frame + 1)] = {"name": name, "x": 0, "y": 0}
    heat_width, heat_height = HEAT_SIZE
    heat_x, heat_y = -heat_width - RIGHT_MARGIN, -heat_height - BOTTOM_MARGIN
    notice_width, notice_height = NOTICE_SIZE
    notice_x, notice_y = -notice_width - RIGHT_MARGIN, heat_y - notice_height - NOTICE_GAP
    heat = {"offset": "left", "y": HUD_BASELINE_CORRECTION,
            "conditions": {"1": string_condition("heatstate", "!=", "hidden")}, "images": {}, "texts": {}}
    for i, (state, color) in enumerate(HEAT.items(), 1):
        heat["images"][str(i)] = {"name": f"ctt_heat_{state}", "x": heat_x, "y": heat_y, "layer": 3,
                                  "conditions": {"1": string_condition("heatstate", "==", state)}}
        heat["images"][str(i + 4)] = {"name": f"ctt_heat_fill_{state}", "x": heat_x + 8, "y": heat_y + 19, "layer": 4,
                                      "scale": 1 / HEAT_FILL_SCALE,
                                      "conditions": {"1": string_condition("heatstate", "==", state),
                                                     "2": number_condition("heat", ">", 0)}}
        heat["texts"][str(i + 4)] = {
            "name": FONT, "pattern": f"<{COLORS[color]}>[papi:chotentech_tacticalhud_heatlabel]</{COLORS[color]}>",
            "x": heat_x + 3 * heat_width // 4, "y": heat_y + 5, "align": "center", "layer": 5,
            "conditions": {"1": string_condition("heatstate", "==", state)},
        }
    heat["texts"]["1"] = {"name": FONT, "pattern": "<white>枪械温度</white>",
                            "x": heat_x + heat_width // 4, "y": heat_y + 5, "align": "center", "layer": 5}
    layouts["ctt_tactical_heat"] = heat
    layouts["ctt_tactical_notice"] = {
        "offset": "left", "y": HUD_BASELINE_CORRECTION,
        "conditions": {"1": string_condition("notice", "!=", "hidden")},
        "images": {
            "1": {"name": "ctt_notice_normal", "x": notice_x, "y": notice_y, "layer": 3,
                  "conditions": {"1": string_condition("notice", "!=", "fault")}},
            "2": {"name": "ctt_notice_fault", "x": notice_x, "y": notice_y, "layer": 3,
                  "conditions": {"1": string_condition("notice", "==", "fault")}},
        },
        "texts": {
            "1": {"name": FONT, "pattern": "<white>[papi:chotentech_tacticalhud_noticefirst]</white>",
                  "x": notice_x + 6, "y": notice_y + 4, "scale": 0.75, "layer": 5},
            "2": {"name": FONT, "pattern": "<gray>[papi:chotentech_tacticalhud_noticesecond]</gray>",
                  "x": notice_x + 6, "y": notice_y + 14, "scale": 1.2, "layer": 5,
                  "conditions": {"1": string_condition("notice", "!=", "mode")}},
            "3": {"name": FONT, "pattern": "<white>[papi:chotentech_tacticalhud_noticesecond]</white>",
                  "x": notice_x + 6, "y": notice_y + 9, "scale": 1.2, "layer": 5,
                  "conditions": {"1": string_condition("notice", "==", "mode")}},
        },
    }
    huds["5"] = {"name": "ctt_tactical_heat", "x": 100, "y": 100}
    huds["6"] = {"name": "ctt_tactical_notice", "x": 100, "y": 100}
    stamina_layers = {}
    stamina_positions = (STA_CENTER_X - STA_WIDTH - STA_LEFT_NUDGE, STA_CENTER_X)
    for index, (stamina, x) in enumerate(zip(STA_BARS, stamina_positions), 1):
        stamina_layers[index] = {"name": f"ctt_{stamina}_track", "x": x, "y": 27, "layer": 0}
        stamina_layers[index + 2] = {"name": f"ctt_{stamina}_fill", "x": x, "y": 27, "layer": 1,
                                    "conditions": {"1": number_condition(stamina, ">", 0)}}
    layouts["ctt_tactical_stamina"] = {
        "offset": "left",
        "conditions": {i: {"first": "papi:player_gamemode", "second": f"'{mode}'", "operation": "!="}
                       for i, mode in enumerate(("CREATIVE", "SPECTATOR"), 1)},
        "images": stamina_layers,
    }
    huds["7"] = {"name": "ctt_tactical_stamina", "x": 50, "y": 100}
    yaml_dump(root / "layouts" / "ctt_tactical.yml", layouts)
    yaml_dump(root / "huds" / "ctt_tactical.yml", {"ctt_tactical": {"layouts": huds}})
    generate_effect_hud(root)
    slide_existing_info(root)
    patch_default_hud(root / "config.yml")
    hide_vanilla_exp(root)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("betterhud_dir", type=Path)
    parser.add_argument("--effects-only", action="store_true", help="update the effect HUD using the installed limb sprites")
    options = parser.parse_args()
    generator = generate_effect_hud if options.effects_only else generate
    generator(options.betterhud_dir.resolve())


if __name__ == "__main__":
    main()
