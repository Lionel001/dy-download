# -*- coding: utf-8 -*-
"""Download entry called from MainActivity via Chaquopy.

The douyin 403 fix (yt-dlp PR #17826) is inlined here and applied by
monkey-patching the builtin DouyinIE class. Chaquopy's asset importer does
not expose app-source packages as importable modules for yt-dlp's plugin
system, so a separate plugin package cannot be used.
"""
import hashlib
import json
import os
import re
import time
import urllib.parse
import uuid

import yt_dlp
from yt_dlp.extractor.tiktok import DouyinIE as _BuiltinDouyinIE
from yt_dlp.utils import ExtractorError, traverse_obj


class _DouyinFixIE(_BuiltinDouyinIE):
    _SEC_SALT = 'A96D855A08C0A9707F8BEF0D9A527E4E'
    _REQUIRED_COOKIES = [
        'passport_csrf_token',  # pass anything just works
        'ttwid',
    ]
    _AID = 6383  # aweme_general
    _CSRF = uuid.uuid4().hex

    def _get_ttwid(self):
        self._request_webpage(f'{self._WEBPAGE_HOST}ttwid/register', None, data=json.dumps({
            'aid': self._AID,
            'service': 'www.douyin.com',
        }).encode(), headers={
            'content-type': 'application/json',
        })
        cookie = self._get_cookies(self._WEBPAGE_HOST).get('ttwid')
        return cookie.value if cookie else None

    def check_and_get_required_cookies(self):
        for rc in self._REQUIRED_COOKIES:
            if self._get_cookies(self._WEBPAGE_HOST).get(rc):
                continue
            if rc == 'ttwid':
                cookie = self._get_ttwid()
            else:
                cookie = self._CSRF
            if not cookie:
                raise ExtractorError('Unable to generate required cookies')
            self._set_cookie('.douyin.com', rc, cookie)

    def _get_uifid(self):
        uifid_cookie_names = (
            'uifid', 'uifid_temp', 'uifidtemp',
            'UIFID', 'UIFID_TEMP', 'UIFIDTEMP',
        )
        uifid = traverse_obj(self._get_cookies(self._WEBPAGE_HOST), (uifid_cookie_names, 'value'), get_all=False)
        if not uifid:
            urlh = self._request_webpage(self._WEBPAGE_HOST, None)
            return urlh.headers.get('x-tt-trace-host')
        return uifid

    def _sign_query(self, query):
        salt = self._SEC_SALT
        uifid = self._get_uifid()
        timestamp = str(int(time.time()))
        query = {**query, 'uifid': uifid, 'timestamp': timestamp}
        encoded_query = urllib.parse.urlencode(query)
        secsdk_signature = hashlib.md5(f'{uifid}_{timestamp}_{salt}_{encoded_query}'.encode()).hexdigest()
        return {**query, 'x-secsdk-web-signature': secsdk_signature}

    def _get_aweme_detail(self, video_id):
        return traverse_obj(self._download_json(
            'https://www.douyin.com/aweme/v1/web/aweme/detail/', video_id,
            'Downloading web detail JSON', 'Failed to download web detail JSON',
            query=self._sign_query({'aweme_id': video_id, 'aid': self._AID}), fatal=False), ('aweme_detail', {dict}))

    def _real_extract(self, url):
        video_id = self._match_id(url)

        self.check_and_get_required_cookies()
        aweme_detail = self._get_aweme_detail(video_id)
        if not aweme_detail:
            raise ExtractorError(
                'Fresh cookies (not necessarily logged in) are needed',
                expected=not self._get_cookies(self._WEBPAGE_HOST).get('s_v_web_id'))

        result = self._parse_aweme_video_app(aweme_detail)
        uri = traverse_obj(aweme_detail, ('video', 'play_addr', 'uri'))
        if uri:
            result.setdefault('formats', []).append({
                'format_id': 'ratio-default',
                'url': f'https://aweme.snssdk.com/aweme/v1/play/?video_id={uri}&ratio=default&line=0',
                'ext': 'mp4',
                'quality': 100,
                'format_note': 'original quality (ratio=default)',
            })
        return {**result, 'http_headers': {'Referer': self._WEBPAGE_HOST}}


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
