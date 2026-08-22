#!/usr/bin/env python3
"""构建 Android 运行时交易日历资产；Tushare token 仅在构建进程中使用。"""
from __future__ import annotations

import argparse
import json
import os
from datetime import datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

import tushare as ts


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_OUTPUT = ROOT / "app" / "src" / "main" / "assets" / "trade_calendar.json"


def _load_token(env_file: Path | None) -> str:
    token = os.environ.get("TUSHARE_TOKEN", "").strip()
    if token:
        return token
    if env_file and env_file.exists():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            if line.startswith("TUSHARE_TOKEN="):
                token = line.split("=", 1)[1].strip()
                if token:
                    return token
    raise SystemExit("缺少 TUSHARE_TOKEN；请设置环境变量或传 --env-file。")


def build_calendar(start_date: str, requested_end_date: str, token: str) -> dict:
    ts.set_token(token)
    frame = ts.pro_api().trade_cal(
        exchange="SSE",
        start_date=start_date,
        end_date=requested_end_date,
    )
    required = {"cal_date", "is_open"}
    if frame is None or frame.empty or not required.issubset(frame.columns):
        raise RuntimeError("Tushare trade_cal 返回为空或字段不完整。")

    frame = frame.loc[:, ["cal_date", "is_open"]].copy()
    frame["cal_date"] = frame["cal_date"].astype(str)
    frame["is_open"] = frame["is_open"].astype(int)
    frame = frame.drop_duplicates("cal_date").sort_values("cal_date")
    if not frame["cal_date"].str.fullmatch(r"\d{8}").all():
        raise RuntimeError("交易日历包含非 YYYYMMDD 日期。")
    if not set(frame["is_open"].unique()).issubset({0, 1}):
        raise RuntimeError("交易日历 is_open 包含 0/1 之外的值。")

    actual_start = frame["cal_date"].iloc[0]
    actual_end = frame["cal_date"].iloc[-1]
    open_dates = frame.loc[frame["is_open"] == 1, "cal_date"].tolist()
    if len(open_dates) < 31:
        raise RuntimeError("开市日少于 31 天，拒绝生成资产。")

    today = datetime.now(ZoneInfo("Asia/Shanghai")).date()
    coverage_end = datetime.strptime(actual_end, "%Y%m%d").date()
    if coverage_end < today + timedelta(days=365):
        raise RuntimeError(f"未来覆盖不足 12 个月：仅到 {actual_end}。")

    return {
        "schemaVersion": 1,
        "exchange": "SSE",
        "source": "Tushare trade_cal (build-time only)",
        "generatedAt": datetime.now(ZoneInfo("Asia/Shanghai")).isoformat(timespec="seconds"),
        "requestedStartDate": start_date,
        "requestedEndDate": requested_end_date,
        "startDate": actual_start,
        "endDate": actual_end,
        "openDates": open_dates,
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--start-date", default="20220101")
    parser.add_argument("--end-date", default="20301231")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--env-file", type=Path)
    parser.add_argument(
        "--no-proxy",
        action="store_true",
        help="仅本进程忽略 HTTP(S)/ALL_PROXY 环境变量。",
    )
    args = parser.parse_args()

    if args.no_proxy:
        for key in (
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "ALL_PROXY",
            "http_proxy",
            "https_proxy",
            "all_proxy",
        ):
            os.environ.pop(key, None)

    payload = build_calendar(
        start_date=args.start_date,
        requested_end_date=args.end_date,
        token=_load_token(args.env_file),
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(args.output.suffix + ".tmp")
    temporary.write_text(
        json.dumps(payload, ensure_ascii=False, separators=(",", ":")),
        encoding="utf-8",
    )
    os.replace(temporary, args.output)
    print(
        f"生成 {args.output}: {len(payload['openDates'])} 个开市日，"
        f"覆盖 {payload['startDate']}..{payload['endDate']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
