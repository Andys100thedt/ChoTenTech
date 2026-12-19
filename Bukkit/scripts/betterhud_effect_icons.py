"""Draw the 16×16 tactical status pictograms and pack them as a bitmap font."""

from pathlib import Path

from PIL import Image, ImageColor, ImageDraw, ImageFilter


GLYPH_START = 0xE500
SIZE = 16
ATLAS_COLUMNS = 8

# Each path is drawn on the 16-pixel grid. Closed silhouettes use a polygon.
SHAPES = {
    "drop": ("7,2 11,7 12,10 10,13 6,13 4,11 4,8", "5,10 6,11"),
    "bone": ("2,4 3,2 5,2 6,4 10,8 12,8 13,9 13,12 11,13 9,13 8,11 8,10 4,6 2,6", "4,4 10,10"),
    "cut": ("2,11 5,7 8,7 12,3 13,5 9,9 6,9 3,13", "5,6 5,9|7,6 7,10|9,5 9,8"),
    "target": ("", "4,2 10,2 13,5 13,10 10,13 4,13 2,10 2,5 4,2|7,5 7,10|5,7 10,7"),
    "pulse": ("", "1,8 4,8 6,4 8,11 10,6 12,8 14,8"),
    "bolt": ("8,2 12,2 9,6 12,6 5,13 6,9 3,9", "7,5 5,8"),
    "arm": ("2,10 4,9 5,6 7,6 8,8 10,6 10,4 12,3 13,5 13,10 10,12 4,13", "4,10 7,10"),
    "virus": ("5,4 10,4 12,6 12,10 10,12 5,12 3,10 3,6", "7,2 7,5|7,11 7,14|1,8 4,8|11,8 14,8|5,7 5,8|9,8 9,9"),
    "wheat": ("", "3,13 11,5|5,11 3,8 3,6|7,9 5,6 5,4|9,7 8,4 8,3|7,10 10,10 12,9|9,8 12,8 13,7|10,6 11,3 13,2"),
    "eye": ("2,7 5,4 10,4 13,7 13,8 10,11 5,11 2,8", "7,6 8,6 8,9 7,9 7,6"),
    "sun": ("7,4 10,5 11,8 9,11 6,11 4,9 4,6", "7,1 7,2|7,13 7,14|1,7 2,7|13,7 14,7|3,3 4,4|11,11 12,12|3,12 4,11|11,4 12,3"),
    "spiral": ("", "2,6 4,3 9,2 12,4 13,7 11,11 7,12 4,10 4,7 6,5 9,5 10,7 9,9 7,9"),
    "ear": ("6,2 10,2 12,4 12,7 9,10 9,12 7,13 5,12 5,9 3,7 3,5", "5,6 6,4 9,4 10,5 9,7 7,8 7,10"),
    "wave": ("", "1,6 5,6 7,4 11,4 13,2|2,9 6,9 8,7 13,7|3,12 8,12 10,10 13,10"),
    "brain": ("4,3 7,3 8,4 10,3 12,4 13,7 12,10 9,11 9,13 7,13 5,11 3,10 2,8 2,5", "7,5 6,7 8,8 8,10|3,7 5,7|9,7 11,6"),
    "shield": ("3,3 7,2 12,3 12,8 10,11 7,13 4,11 3,8", "7,4 7,10|5,6 9,6"),
    "pill": ("2,8 8,2 11,2 13,4 13,7 7,13 4,13 2,11", "6,5 10,9|4,9 6,7"),
    "skull": ("4,3 11,3 13,5 13,9 10,11 10,13 5,13 5,11 2,9 2,5", "4,6 5,6 5,7 4,7|9,6 10,6 10,7 9,7|6,10 9,10"),
    "moon": ("8,2 6,5 6,8 9,10 13,9 11,12 7,13 3,11 2,7 4,3", "10,4 12,4|11,3 11,5"),
    "fin": ("2,10 5,8 6,4 10,2 9,6 12,8 13,10", "2,12 5,11 8,12 11,11 13,12"),
    "flame": ("8,2 11,5 11,7 12,6 13,9 11,13 5,13 3,11 3,8 5,5 6,7", "7,11 7,9 8,8 9,10 9,11"),
    "pick": ("", "3,4 7,2 10,3 13,6 12,7 9,5 6,5|9,4 3,12"),
    "heart": ("2,5 4,3 6,3 8,5 10,3 12,3 13,5 13,8 8,13 2,8", "4,6 5,5"),
    "medal": ("5,2 10,2 13,5 12,8 10,10 10,13 7,11 4,13 4,9 2,7 2,5", "7,4 7,8|5,6 9,6"),
    "bug": ("5,5 10,5 11,8 10,12 5,12 4,8", "3,4 5,6|12,4 10,6|1,7 4,8|11,8 14,7|1,11 4,10|11,10 14,11|7,6 7,11"),
    "ghost": ("4,4 7,2 9,2 12,5 12,12 10,11 8,13 6,11 3,12 3,6", "6,6 6,7|9,6 9,7"),
    "arrow": ("7,2 12,7 9,7 9,13 5,13 5,7 2,7", "4,7 7,4"),
    "balloon": ("5,2 10,2 12,4 12,8 9,11 6,11 3,8 3,4", "6,4 5,5|7,11 6,13 8,14"),
    "clover": ("6,5 5,3 7,2 9,3 8,5 11,4 13,6 12,8 9,8 11,10 10,12 8,12 7,9 5,12 3,11 2,9 5,7 2,7 2,5 4,4", "7,8 6,13"),
    "jelly": ("4,4 11,4 13,6 13,11 11,13 3,13 2,11 2,6", "5,7 5,8|9,7 9,8|5,11 10,11"),
    "flask": ("6,2 10,2 10,4 9,4 9,7 12,10 12,13 3,13 3,10 6,7 6,4 5,4 5,2", "5,10 10,10|7,8 7,9"),
    "flag": ("3,3 12,3 12,10 8,8 4,10 3,10", "3,2 3,13|7,5 8,5 8,6 7,6"),
    "feather": ("13,2 13,6 10,10 6,12 3,12 4,8 7,5", "2,13 10,6|6,10 9,10"),
    "shoe": ("5,4 9,4 9,7 12,9 13,9 13,12 3,12 2,10 5,8", "3,10 11,10"),
    "key": ("4,3 7,2 10,4 10,7 8,9 7,9 7,13 5,13 5,9 2,7 2,5", "5,5 7,5 7,6 5,6"),
    "bubbles": ("4,7 7,7 9,9 9,12 7,14 4,14 2,12 2,9|10,2 12,2 13,3 13,5 12,6 10,6 9,5 9,3", "4,9 4,10|10,4 11,3"),
    "web": ("", "2,2 13,13|2,13 13,2|2,7 13,7|7,2 7,13|4,4 7,3 10,4 11,7 10,10 7,11 4,10 3,7 4,4"),
    "dots": ("", "3,8 4,8|7,8 8,8|11,8 12,8"),
}

DETAILS = {
    "bolt": "9,4 6,8 9,8 6,11",
    "crack": "9,5 6,7 9,8 6,10",
    "double": "10,5 13,8 13,11 11,12",
    "down": "11,9 11,13|9,11 11,13 13,11",
    "plus": "11,8 11,13|9,10 13,10",
    "pulse": "4,8 6,8 7,6 8,10 9,8 11,8",
    "rings": "2,3 2,5|13,10 13,12",
    "slash": "3,12 12,3",
}


def paths(value: str):
    for path in filter(None, value.split("|")):
        yield [tuple(3 + round((int(axis) - 1) * 9 / 13) for axis in point.split(","))
               for point in path.split()]


def draw_icon(color: str, shape: str, detail: str) -> Image.Image:
    fills, strokes = SHAPES[shape]
    tint = ImageColor.getrgb(color)
    pigment = tuple(round(channel * 0.81) for channel in tint)
    accent = "#bfaa91" if detail in ("plus", "double", "bolt", "pulse", "rings") else "#332029"
    plate = Image.new("RGBA", (SIZE, SIZE), "#100f10")
    plate_draw = ImageDraw.Draw(plate)
    plate_draw.rectangle((1, 1, 14, 14), fill="#352d2a")
    for y in range(2, 14):
        light = (14 - y) / 12
        shade = tuple(round(12 + (0.04 + 0.16 * light) * channel) for channel in tint)
        plate_draw.line((2, y, 13, y), fill=shade)
    plate_draw.line((1, 1, 14, 1), fill="#61564d")
    plate_draw.line((1, 2, 1, 14), fill="#4a4039")
    plate_draw.line((2, 14, 14, 14), fill="#201a19")
    plate_draw.line((14, 2, 14, 13), fill="#211a19")

    foreground = Image.new("RGBA", (SIZE, SIZE))
    draw = ImageDraw.Draw(foreground)
    for path in paths(fills):
        draw.polygon(path, fill=pigment)
    for path in paths(strokes):
        draw.line(path, fill="#392935" if fills else pigment, width=1)
    for path in paths(DETAILS.get(detail, "")):
        draw.line(path, fill=accent, width=1)
    outline = Image.new("RGBA", foreground.size, "#171213")
    outline.putalpha(foreground.getchannel("A").filter(ImageFilter.MaxFilter(3)))
    return Image.alpha_composite(Image.alpha_composite(plate, outline), foreground)


def write_atlas(directory: Path) -> list[str]:
    manifest = Path(__file__).resolve().parents[1] / "src/main/resources/tactical-effect-icons.txt"
    rows = [line.split() for line in manifest.read_text(encoding="utf-8").splitlines()]
    directory.mkdir(parents=True, exist_ok=True)
    atlas_rows = (len(rows) + ATLAS_COLUMNS - 1) // ATLAS_COLUMNS
    atlas = Image.new("RGBA", (ATLAS_COLUMNS * SIZE, atlas_rows * SIZE))
    codepoints = []
    for start in range(0, atlas_rows * ATLAS_COLUMNS, ATLAS_COLUMNS):
        codepoints.append("".join(chr(GLYPH_START + index) for index in range(start, start + ATLAS_COLUMNS)))
    for index, (name, color, shape, *details) in enumerate(rows):
        icon = draw_icon("#" + color, shape, details[0] if details else "")
        icon.save(directory / (name.replace(":", "_") + ".png"))
        atlas.paste(icon, (index % ATLAS_COLUMNS * SIZE, index // ATLAS_COLUMNS * SIZE))
    atlas.save(directory / "atlas.png")
    return codepoints
