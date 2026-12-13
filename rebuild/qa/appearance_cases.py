"""Emit a blank, per-device manual test sheet. Does not run an app."""
import argparse
import csv
from itertools import product
from pathlib import Path


# Android resource, iOS resource, English label, Chinese label, seed (not rendered tint).
COLORS = (
    ("pine_mist", "palette.pine", "Pine Mist", "松雾", "54765F"),
    ("deep_tide", "palette.tide", "Deep Tide", "深海", "356D8C"),
    ("amber_room", "palette.amber", "Amber Room", "琥珀", "A56B3D"),
    ("dusk_iris", "palette.iris", "Dusk Iris", "暮紫", "795F9D"),
    ("palette_graphite", "palette.graphite", "Graphite", "石墨", "59616B"),
    ("palette_coral", "palette.coral", "Coral", "珊瑚", "AA514B"),
)
STYLES = (
    ("style_mist", "style.mist", "Mist", "轻雾"),
    ("style_record_room", "style.recordRoom", "Record Room", "唱片室"),
    ("style_minimal", "style.minimal", "Minimal", "极简"),
)
MODES = ("浅色", "深色")
FIELDS = ("编号", "平台", "配色", "风格", "模式", "操作", "预期",
          "设备与系统", "构建标识", "实测结果", "证据", "状态")


def cases(platform):
    for index, (color, style, mode) in enumerate(product(COLORS, STYLES, MODES), 1):
        yield (f"V{index:02}", platform, color[3], style[3], mode,
               "玻璃开，磨砂 60%，高光 45%；浏览播放页、资料库及外观设置",
               "色彩、风格与选择一致，文字和进度可辨，操作可达，切页不丢选择")
    # Start each case independently. Keep a disposable track in the library.
    controls = [
        ("F01", "高光固定 45%；磨砂从 0% 逐档到 100% 再返回",
         "21 档、每档 5%；不越界，高光不变，端点可读"),
        ("F02", "磨砂固定 60%；高光从 100% 逐档到 0% 再返回",
         "21 档、每档 5%；不越界，磨砂不变，端点可读"),
        ("F03", "磨砂/高光依次设为 0/0、0/100、100/0、100/100，分别重启",
         "两值独立保留，仍能看清按钮、进度条和文件名"),
        ("F04", "设为 20/85，关闭玻璃，切页重启，再开启",
         "关闭时面板不透，重启不自行开启；开启后值仍为 20/85"),
        ("F05", "切英文，播放测试曲；设 10/95，关闭玻璃，再重置玻璃",
         "仅玻璃恢复开启、60/45；配色、风格、语言、曲目和播放进度不重置"),
        ("F06", "中文→英文→跟随系统；各重启，再切系统语言",
         "配色、风格、两条滑杆及重置文案随应用语言更新，设置值不丢失"),
        ("F07", "开启大字号，旋转屏幕、分屏；用读屏操作两条滑杆",
         "名称、百分比与选中状态可分辨，可达两端，无遮挡或误操作"),
    ]
    if platform == "iOS":
        controls.append(("F08", "玻璃开，切换系统降低透明度；期间尝试开启或重置玻璃",
                         "系统限制优先，面板不透；解除限制后遵循应用设置"))
    for code, step, expected in controls:
        yield (code, platform, "珊瑚", "唱片室", "深色", step, expected)


def write_sheet(path, platform):
    # Never replace a completed sheet or append results to a different build.
    with path.open("x", encoding="utf-8-sig", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(FIELDS)
        for row in cases(platform):
            writer.writerow((*row, "", "", "", "", "待测"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=("Android", "iOS"))
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        write_sheet(args.output, args.platform)
    except OSError as exc:
        parser.error(str(exc))
    print(f"Created {args.output}. Device tests: NOT RUN.")
