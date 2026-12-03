export const APP_PACKAGE = 'com.yidream.mdm';
const OFFICIAL_APK = 'https://yidreamkosher.github.io/YiDream/admin/yidream.apk';
const MAX_APK_BYTES = 64 * 1024 * 1024;

export function supportsQin(model, sdk) {
  return /^(?:qin[ _-]*)?f21[ _-]*pro$/i.test(model.trim()) &&
    /^\d{2,3}$/.test(sdk.trim()) && Number(sdk) >= 26;
}

export function includesYiDream(packageList) {
  return packageList.split(/\r?\n/).some(line => line.trim() === `package:${APP_PACKAGE}`);
}

async function download(url, maximum, signal) {
  const response = await fetch(url, { credentials: 'omit', mode: 'same-origin', redirect: 'error', signal });
  if (!response.ok || !response.body || Number(response.headers.get('Content-Length')) > maximum) {
    throw new Error('Invalid download');
  }
  const reader = response.body.getReader();
  const chunks = [];
  let size = 0;
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > maximum) {
        await reader.cancel();
        throw new Error('Download exceeds size limit');
      }
      chunks.push(value);
    }
    if (size === 0) throw new Error('Empty download');
    return new Blob(chunks);
  } finally {
    reader.releaseLock();
  }
}

export async function getOfficialApk(pageUrl, signal) {
  const manifestFile = await download(new URL('./version.json', pageUrl), 16 * 1024, signal);
  const manifest = JSON.parse(await manifestFile.text());
  if (!Number.isSafeInteger(manifest.versionCode) || manifest.versionCode < 32 ||
      manifest.apkUrl !== OFFICIAL_APK || typeof manifest.apkSha256 !== 'string' ||
      !/^[a-f0-9]{64}$/i.test(manifest.apkSha256)) {
    throw new Error('Invalid release manifest');
  }
  const apk = await download(new URL('./admin/yidream.apk', pageUrl), MAX_APK_BYTES, signal);
  const digest = await crypto.subtle.digest('SHA-256', await apk.arrayBuffer());
  const sha256 = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  if (sha256 !== manifest.apkSha256.toLowerCase()) throw new Error('APK digest mismatch');
  return apk;
}
