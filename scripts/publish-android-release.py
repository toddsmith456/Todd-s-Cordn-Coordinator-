import hashlib, json, os, sys, urllib.request, urllib.error, urllib.parse
from pathlib import Path

repo = os.environ['GITHUB_REPOSITORY']
api = 'https://api.github.com/repos/' + repo
tag = os.environ.get('ANDROID_RELEASE_TAG') or os.environ['GITHUB_REF_NAME']
headers = {
    'Authorization': 'Bearer ' + os.environ['GH_TOKEN'],
    'Accept': 'application/vnd.github+json',
    'User-Agent': 'Todd-Cordn-release',
    'X-GitHub-Api-Version': '2022-11-28',
}

def request(url, data=None, content_type='application/json', method=None, allow_not_found=False):
    h = dict(headers)
    h['Content-Type'] = content_type
    req = urllib.request.Request(url, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=120) as response:
            body = response.read()
            if not body:
                return {}
            return json.loads(body)
    except urllib.error.HTTPError as e:
        if allow_not_found and e.code == 404:
            return None
        message = e.read().decode(errors='replace')
        print('::error::GitHub API HTTP ' + str(e.code) + ' ' + url + ': ' + message.replace('\n', ' ').replace('\r', ' '))
        raise

folder = Path('artifacts')
apks = sorted(folder.rglob('*.apk'))
print('Found APKs:')
for apk in apks:
    print(f'  {apk} ({apk.stat().st_size} bytes)')
expected = {f'cordn-coordinator-{tag}-android-{abi}.apk' for abi in ('arm64', 'armv7')}
if len(apks) != 2 or {p.name for p in apks} != expected:
    raise SystemExit(f'Expected exactly the verified arm64 and armv7 APKs: {sorted(expected)}')
checksums = folder / 'SHA256SUMS.txt'
checksums.write_text(''.join(f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n' for p in apks))
assets = apks + [checksums]

# The tag lookup endpoint does not return drafts, even to authenticated callers.
# Search the authenticated releases listing after a 404, so an interrupted
# upload can safely resume against the same draft instead of creating another.
release = request(api + '/releases/tags/' + urllib.parse.quote(tag, safe=''), allow_not_found=True)
if release is None:
    page = 1
    while True:
        releases = request(api + f'/releases?per_page=100&page={page}')
        matches = [item for item in releases if item.get('tag_name') == tag]
        if len(matches) > 1:
            raise SystemExit('Multiple releases for tag: ' + tag)
        if matches:
            release = matches[0]
            break
        if len(releases) < 100:
            break
        page += 1
if release is None:
    notes_path = Path('docs/android-release-notes.md')
    body = notes_path.read_text() if notes_path.exists() else f'Android release {tag}'
    release = request(api + '/releases', json.dumps({
        'tag_name': tag,
        'name': "Todd's Coordinator " + tag.removeprefix('android-v'),
        'body': body,
        'draft': True,
        'prerelease': '-' in tag.removeprefix('android-v'),
    }).encode())
    print('Created draft release', release.get('html_url'))
else:
    print('Found existing release for tag', tag)

# refresh assets list
release = request(api + '/releases/' + str(release['id']))
uploaded = {a['name']: a for a in release.get('assets', [])}
upload_base = release['upload_url'].split('{')[0]

for path in assets:
    if path.name in uploaded:
        digest = 'sha256:' + hashlib.sha256(path.read_bytes()).hexdigest()
        if uploaded[path.name].get('digest') != digest:
            raise SystemExit('Existing release asset differs or has no verified digest: ' + path.name)
        print('Already uploaded and verified:', path.name)
        continue
    upload = upload_base + '?name=' + urllib.parse.quote(path.name)
    print('Uploading', path.name)
    content_type = 'application/vnd.android.package-archive' if path.suffix == '.apk' else 'text/plain'
    request(upload, path.read_bytes(), content_type)
    print('Uploaded', path.name)

release = request(api + '/releases/' + str(release['id']))
actual_assets = {a['name']: a for a in release.get('assets', [])}
if set(actual_assets) != {path.name for path in assets}:
    raise SystemExit('Release contains unexpected or missing assets')
for path in assets:
    expected_digest = 'sha256:' + hashlib.sha256(path.read_bytes()).hexdigest()
    if actual_assets.get(path.name, {}).get('digest') != expected_digest:
        raise SystemExit('Release asset is missing or its digest does not match: ' + path.name)
if release.get('draft'):
    release = request(api + '/releases/' + str(release['id']), json.dumps({'draft': False}).encode(), method='PATCH')
print('Published:', release.get('html_url'))
