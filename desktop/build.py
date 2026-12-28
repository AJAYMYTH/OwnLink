#!/usr/bin/env python3
"""Stage the GTK launcher and render the Android icon kit as symbolic GTK SVGs."""
from argparse import ArgumentParser
from pathlib import Path
import shutil
from xml.etree import ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"


def svg_parts(element, target, symbolic):
    for child in element:
        if child.tag == "group":
            x = child.get(ANDROID + "translateX", "0")
            y = child.get(ANDROID + "translateY", "0")
            group = ET.SubElement(target, "g", {"transform": f"translate({x} {y})"})
            svg_parts(child, group, symbolic)
        elif child.tag == "path":
            values = {"d": child.attrib[ANDROID + "pathData"]}
            if child.get(ANDROID + "fillColor") == "#00000000":
                values["fill"] = "none"
            stroke = child.get(ANDROID + "strokeColor")
            if stroke:
                values["stroke"] = "#000000" if symbolic else stroke
                for attr, prop in (("Width", "width"), ("LineCap", "linecap"), ("LineJoin", "linejoin")):
                    if ANDROID + "stroke" + attr in child.attrib:
                        values["stroke-" + prop] = child.attrib[ANDROID + "stroke" + attr]
            ET.SubElement(target, "path", values)


def svg_image(size, view_box):
    return ET.Element("svg", {"xmlns": "http://www.w3.org/2000/svg", "width": size, "height": size,
                              "viewBox": view_box})


root = Path(__file__).resolve().parents[1]
parser = ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path, nargs="?", default=root / "dist")
dist = parser.parse_args().output
drawables = root / "android/res/drawable"
theme = dist / "ownlink-icons/hicolor/scalable"
icons = theme / "actions"
icons.mkdir(parents=True, exist_ok=True)
shutil.copy2(root / "desktop/ownlink-desktop", dist / "ownlink-desktop")
shutil.copy2(root / "android/assets/Material-NOTICES.txt", dist / "ownlink-icons/NOTICE.txt")
for source in (root / "desktop/icons").glob("*.svg"):
    shutil.copy2(source, icons / f"ownlink-ic-{source.stem}-symbolic.svg")

for source in sorted((*drawables.glob("nav_*.xml"), *drawables.glob("ic_*.xml"))):
    shape = ET.parse(source).getroot()
    width = shape.attrib[ANDROID + "viewportWidth"]
    height = shape.attrib[ANDROID + "viewportHeight"]
    name = source.stem.replace("_", "-")
    svg = svg_image("24", f"0 0 {width} {height}")
    svg_parts(shape, svg, symbolic=True)
    ET.ElementTree(svg).write(icons / f"ownlink-{name}-symbolic.svg", encoding="utf-8")

colors = ET.parse(root / "android/res/values/colors.xml")
blue = colors.find("./color[@name='own_launcher_blue']").text
mark = ET.parse(drawables / "ownlink_launcher_mark.xml").getroot()
app_icon = svg_image("96", "14 14 80 80")
ET.SubElement(app_icon, "rect", {"x": "14", "y": "14", "width": "80", "height": "80", "rx": "23", "fill": blue})
svg_parts(mark, app_icon, symbolic=False)
(theme / "apps").mkdir(exist_ok=True)
ET.ElementTree(app_icon).write(theme / "apps/ownlink.svg", encoding="utf-8")
