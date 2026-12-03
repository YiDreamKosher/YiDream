import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { getOfficialApk, includesYiDream, supportsQin } from '../src/qin-public-release.js';

const base = 'https://yidreamkosher.github.io/YiDream/';
const apkUrl = new URL('admin/yidream.apk', base).href;
const bytes = new Uint8Array([80, 75, 3, 4]);
const manifest = {
  versionCode: 32,
  apkUrl,
  apkSha256: createHash('sha256').update(bytes).digest('hex')
};

test('USB transfer targets only the Qin F21 Pro on supported Android versions', () => {
  assert.equal(supportsQin('Qin F21 Pro', '30'), true);
  assert.equal(supportsQin(' F21pro ', '26'), true);
  for (const [model, sdk] of [['F22 Pro','30'], ['F21 Pro Demo','30'], ['F21 Pro','25'], ['F21 Pro','30 bad']]) {
    assert.equal(supportsQin(model, sdk), false);
  }
});

test('the package check requires the exact YiDream package name', () => {
  assert.ok(includesYiDream('package:com.example.app\r\npackage:com.yidream.mdm\r\n'));
  assert.ok(!includesYiDream('package:com.yidream.mdm.debug\n'));
});

test('the public installer verifies the same-origin APK before returning it', async t => {
  const requests = [];
  const signal = new AbortController().signal;
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push(url.href);
    assert.equal(options.mode, 'same-origin');
    assert.equal(options.redirect, 'error');
    assert.equal(options.credentials, 'omit');
    assert.equal(options.signal, signal);
    return url.href === apkUrl ? new Response(bytes) : Response.json(manifest);
  });
  const apk = await getOfficialApk(new URL('installer.html', base), signal);
  assert.deepEqual(new Uint8Array(await apk.arrayBuffer()), bytes);
  assert.deepEqual(requests, [new URL('version.json', base).href, apkUrl]);
});

test('an unverified package and an off-site manifest URL both fail closed', async t => {
  let metadata = { ...manifest, apkUrl: 'https://example.com/yidream.apk' };
  const network = t.mock.method(globalThis, 'fetch', async url =>
    url.href === apkUrl ? new Response(Uint8Array.of(0)) : Response.json(metadata)
  );
  await assert.rejects(getOfficialApk(new URL('installer.html', base)), /Invalid release manifest/);
  assert.equal(network.mock.callCount(), 1);
  metadata = manifest;
  await assert.rejects(getOfficialApk(new URL('installer.html', base)), /APK digest mismatch/);
});
