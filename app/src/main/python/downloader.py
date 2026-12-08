# -*- coding: utf-8 -*-
"""Download entry called from MainActivity via Chaquopy.

The douyifix plugin is applied by explicit monkey-patching because yt-dlp's
plugin auto-discovery does not scan Chaquopy's app-code path entries.
"""
import json
import os
import re

import yt_dlp
from yt_dlp.extractor.tiktok import DouyinIE as _BuiltinDouyinIE
from yt_dlp_plugins.extractor.douyifix import DouyinIE as _DouyinFixIE


def _apply_douyin_patch():
    for attr in ("_SEC_SALT", "_REQUIRED_COOKIES", "_AID", "_CSRF"):
        setattr(_BuiltinDouyinIE, attr, getattr(_DouyinFixIE, attr))
    for attr in ("_get_ttwid", "check_and_get_required_cookies", "_get_uifid",
                 "_sign_query", "_get_aweme_detail", "_real_extract"):
        setattr(_BuiltinDouyinIE, attr, getattr(_DouyinFixIE, attr))


_apply_douyin_patch()

URL_RE = re.compile(r'https?://[^\s\u4e00-\u9fff\uff0c\u3002\uff1b\u3001\uff01\uff1f]+', re.IGNORECASE)


def _extract_url(text):
    m = URL_RE.search(text)
    if m:
        return m.group(0).rstrip('\uff09)]}>\uff0c\u3002')
    return text.strip()


def _safe(fn, *args):
    try:
        fn(*args)
    except Exception:
        pass


class _Logger(object):
    def __init__(self, sink):
        self.sink = sink

    def debug(self, msg):
        s = str(msg)
        if s.strip():
            _safe(self.sink.debug, s)

    def warning(self, msg):
        _safe(self.sink.warning, str(msg))

    def error(self, msg):
        _safe(self.sink.error, str(msg))


def _extract(url, sink, download):
    opts = {
        "quiet": True,
        "logger": _Logger(sink),
    }
    with yt_dlp.YoutubeDL(opts) as ydl:
        return ydl.extract_info(url, download=download)


def resolve(text, sink):
    """Parse the share text, return metadata JSON for preview."""
    url = _extract_url(str(text))
    _safe(sink.onProgress, u"解析链接: " + url)
    try:
        info = _extract(url, sink, download=False)
    except Exception as e:
        _safe(sink.onProgress, u"ERROR: " + str(e))
        return

    sizes = []
    for f in (info.get("formats") or []):
        s = f.get("filesize") or f.get("filesize_approx")
        if s:
            sizes.append(s)
    data = {
        "title": info.get("title"),
        "uploader": info.get("uploader") or info.get("channel"),
        "duration": info.get("duration"),
        "thumbnail": info.get("thumbnail"),
        "size": max(sizes) if sizes else None,
        "url": url,
    }
    _safe(sink.onResolved, json.dumps(data, ensure_ascii=False))
    _safe(sink.onProgress, u"解析完成")


def download(text, sink, out_dir):
    url = _extract_url(str(text))
    _safe(sink.onProgress, u"解析链接: " + url)

    def hook(d):
        status = d.get("status")
        if status == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            done = d.get("downloaded_bytes") or 0
            if total:
                speed = d.get("speed") or 0
                if speed:
                    _safe(sink.onProgress, u"%.1f%%  %.2f MB/s" % (done * 100.0 / total, speed / 1048576.0))
                else:
                    _safe(sink.onProgress, u"%.1f%%" % (done * 100.0 / total))
        elif status == "finished":
            _safe(sink.onProgress, u"下载完成，正在保存…")

    opts = {
        "format": "b",
        "outtmpl": os.path.join(out_dir, u"%(title).80s.%(ext)s"),
        "logger": _Logger(sink),
        "progress_hooks": [hook],
        "quiet": True,
        "noprogress": True,
    }

    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=True)
    except Exception as e:
        _safe(sink.onProgress, u"ERROR: " + str(e))
        return

    filepath = None
    for rd in (info.get("requested_downloads") or []):
        filepath = rd.get("filepath")
        if filepath:
            break

    if filepath:
        _safe(sink.onProgress, u"SAVED:" + filepath)
        _safe(sink.onProgress, u"完成: " + str(info.get("title", "")))
    else:
        _safe(sink.onProgress, u"ERROR: 未能获得下载文件")
