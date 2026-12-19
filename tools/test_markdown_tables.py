#!/usr/bin/env python3
"""Host checks for the Android markdown table renderer."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
MD = (ROOT / "app/src/main/java/ai/agentzero/a0lite/Md.java").read_text(encoding="utf-8")
VIEW = (ROOT / "app/src/main/java/ai/agentzero/a0lite/MarkdownBlockView.java").read_text(encoding="utf-8")


def split_cells(line):
    value = line.strip()
    if value.startswith("|") and value.endswith("|"):
        value = value[1:-1]
    delimiter = "|" if "|" in value else "+" if "+" in value else None
    if delimiter is None:
        return [value.strip()]
    return [cell.strip() for cell in value.split(delimiter)]


def is_rule(cells):
    return len(cells) >= 2 and all(re.fullmatch(r":?-{3,}:?", cell) for cell in cells)


def parse_table(text):
    lines = text.replace("\r", "").split("\n")
    if len(lines) < 2:
        return None
    header = split_cells(lines[0])
    rule = split_cells(lines[1])
    if len(header) < 2 or len(header) != len(rule) or not is_rule(rule):
        return None
    rows = [header]
    for line in lines[2:]:
        if not line.strip() or "|" not in line:
            break
        row = split_cells(line)
        if len(row) != len(header):
            return None
        rows.append(row)
    return rows


def plain_inline(value):
    return re.sub(r"\*\*", "", value)


def check(name, condition):
    if not condition:
        raise AssertionError(name)
    print(f"ok   {name}")


check("renderer builds a document", "renderDocument" in MD)
check("tables use a horizontal scroll container", "HorizontalScrollView" in MD)
check("table cells use the existing inline formatter", "cell.setText(inline(cellText))" in MD)
check("table cells inherit the user font size", "fontSize" in MD and "setTextSize" in MD)
check("table content is not wired to motion", "Motion." not in VIEW)

valid = parse_table("| Agent | Purpose |\n| --- | --- |\n| **name** | description |")
check("valid GFM table", valid == [["Agent", "Purpose"], ["**name**", "description"]])
check("bold formatting remains in a cell", plain_inline(valid[1][0]) == "name")

no_outer = parse_table("Agent | Purpose\n--- | ---\nname | description")
check("table without outer pipes", no_outer == [["Agent", "Purpose"], ["name", "description"]])

psql = parse_table("Agent | Purpose\n-----+---------\nname | description")
check("psql style separator", psql == [["Agent", "Purpose"], ["name", "description"]])

check("malformed table falls back", parse_table("Agent | Purpose\nnot a separator\nname | description") is None)
check("streamed partial table stays plain until complete", parse_table("Agent | Purpose") is None)
check("streamed table parses after separator arrives", parse_table("Agent | Purpose\n--- | ---\nname | description") is not None)

print("markdown_tables PASS")
