import contextlib
import hashlib
import io
import json
import os
import runpy
import tempfile
import unittest
import urllib.error
import urllib.parse
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).with_name('publish-android-release.py').resolve()
TAG = 'android-v0.5.16'

class Response:
    def __init__(self, obj): self.obj = obj
    def __enter__(self): return self
    def __exit__(self, *args): pass
    def read(self): return json.dumps(self.obj).encode()

class GitHub:
    def __init__(self, fail_upload=False):
        self.release = None
        self.calls = []
        self.fail_upload = fail_upload
    def urlopen(self, req, timeout):
        method, url = req.get_method(), req.full_url
        self.calls.append((method, url))
        if method == 'GET' and '/releases/tags/' in url:
            if self.release is None or self.release.get('draft'): raise urllib.error.HTTPError(url, 404, 'Not Found', {}, io.BytesIO(b'{}'))
            return Response(self.release)
        if method == 'GET' and '/releases?per_page=' in url:
            return Response([self.release] if self.release else [])
        if method == 'GET' and url.endswith('/releases/123'):
            return Response(self.release)
        if method == 'POST' and url.endswith('/releases'):
            body = json.loads(req.data); assert body['draft'] is True
            self.release = dict(body, id=123, assets=[], upload_url='https://uploads.example/upload{?name,label}', html_url='https://github.example/release')
            return Response(self.release)
        if method == 'POST' and 'uploads.example' in url:
            name = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)['name'][0]
            if self.fail_upload and name.endswith('armv7.apk'):
                raise urllib.error.HTTPError(url, 500, 'Injected', {}, io.BytesIO(b'failure'))
            self.release['assets'].append({'name': name, 'digest': 'sha256:' + hashlib.sha256(req.data).hexdigest()})
            return Response({})
        if method == 'PATCH' and url.endswith('/releases/123'):
            self.release.update(json.loads(req.data)); return Response(self.release)
        raise AssertionError((method, url))

class PublisherTests(unittest.TestCase):
    def run_script(self, github, abis=('arm64','armv7')):
        with tempfile.TemporaryDirectory() as directory:
            old = os.getcwd()
            try:
                os.chdir(directory); Path('artifacts').mkdir(); Path('docs').mkdir(); Path('docs/android-release-notes.md').write_text('test notes')
                for abi in abis: Path(f'artifacts/cordn-coordinator-{TAG}-android-{abi}.apk').write_bytes(abi.encode())
                with patch.dict(os.environ, {'GITHUB_REPOSITORY':'owner/repo', 'GITHUB_REF_NAME':TAG, 'GH_TOKEN':'fake'}), patch('urllib.request.urlopen', github.urlopen), contextlib.redirect_stdout(io.StringIO()):
                    runpy.run_path(str(SCRIPT), run_name='__main__')
            finally: os.chdir(old)
    def test_requires_both_abis_before_creating_release(self):
        gh = GitHub()
        with self.assertRaises(SystemExit): self.run_script(gh, ('arm64',))
        self.assertIsNone(gh.release); self.assertEqual([], gh.calls)
    def test_publish_after_both_apks_and_checksums_uploaded(self):
        gh = GitHub(); self.run_script(gh)
        self.assertFalse(gh.release['draft'])
        self.assertEqual({f'cordn-coordinator-{TAG}-android-arm64.apk', f'cordn-coordinator-{TAG}-android-armv7.apk', 'SHA256SUMS.txt'}, {a['name'] for a in gh.release['assets']})
        self.assertEqual('PATCH', gh.calls[-1][0])
    def test_existing_mismatched_asset_never_publishes(self):
        gh = GitHub()
        gh.release = {'id': 123, 'tag_name': TAG, 'draft': True, 'assets': [{'name': f'cordn-coordinator-{TAG}-android-arm64.apk', 'digest': 'sha256:wrong'}], 'upload_url': 'https://uploads.example/upload{?name,label}', 'html_url': 'https://github.example/release'}
        with self.assertRaises(SystemExit): self.run_script(gh)
        self.assertTrue(gh.release['draft']); self.assertFalse(any(method == 'PATCH' for method, _ in gh.calls))
    def test_retry_finds_hidden_draft_and_finishes_uploads(self):
        gh = GitHub(fail_upload=True)
        with self.assertRaises(urllib.error.HTTPError): self.run_script(gh)
        self.assertTrue(gh.release['draft'])
        gh.fail_upload = False
        self.run_script(gh)
        self.assertFalse(gh.release['draft'])
        self.assertEqual(3, len(gh.release['assets']))
        self.assertEqual(1, sum(method == 'POST' and url.endswith('/releases') for method, url in gh.calls))
    def test_upload_failure_leaves_draft(self):
        gh = GitHub(fail_upload=True)
        with self.assertRaises(urllib.error.HTTPError): self.run_script(gh)
        self.assertTrue(gh.release['draft']); self.assertFalse(any(method == 'PATCH' for method, _ in gh.calls))

if __name__ == '__main__': unittest.main()
