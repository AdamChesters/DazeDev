import { mkdir, writeFile, copyFile, readdir } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import os from 'node:os';
const win = process.platform === 'win32';
const platform = `${process.platform}-${process.arch}`;
const variants = {
  'win32-x64': [
    'win-cpu-x64.zip',
    '721df5b2148d5a9a18df313943395253a9120c9fa94ff31ecf46072d17a1678e',
    'win-x64-1.32.0.zip',
    'aaa1d04fcf86bd31e84b90bc0cbde80e632bd0720dcc5d8ba05c4fe45c09d127',
  ],
  'linux-x64': [
    'ubuntu-x64.tar.gz',
    'f4c0dab286fa2fa5a9ed515f19d518c05eaf819ff2b06a86844e71b66418a92f',
    'linux-x64-1.32.0.tgz',
    'bb169b7e374731730d2ae406fb39de7be4b315f413a9132efe896261c31bb503',
  ],
  'darwin-arm64': [
    'macos-arm64.tar.gz',
    '7895967b0e1389f6e7b00c6e1cd4104adee1824a4b7f752e89a8e90656684696',
    'osx-arm64-1.32.0.tgz',
    '8ddca23f532b9d4fbb279ba9b08dab6c0ac94fdc9aec2eb44a1db7049216c043',
  ],
  'darwin-x64': [
    'macos-x64.tar.gz',
    '76d70f028c364da649f21c49a67ac9bffae10818635f68f59404e3f4fb27602b',
    // ONNX Runtime has published no macOS x64 build since 1.23.2.
    'osx-x86_64-1.23.2.tgz',
    'd10359e16347b57d9959f7e80a225a5b4a66ed7d7e007274a15cae86836485a6',
  ],
};
const variant = variants[platform];
if (!variant) throw new Error(`Unsupported runtime platform: ${platform}`);
const onnx = variant[2].match(/(\d+\.\d+\.\d+)\.\w+$/)[1];
const runtimes = [
  {
    name: 'llama.cpp b12931',
    url:
      'https://github.com/ggml-org/llama.cpp/releases/download/b12931/llama-b12931-bin-' +
      variant[0],
    sha: variant[1],
  },
  {
    name: `ONNX Runtime ${onnx}`,
    url:
      `https://github.com/microsoft/onnxruntime/releases/download/v${onnx}/onnxruntime-` +
      variant[2],
    sha: variant[3],
  },
];
const dest = path.resolve('src-tauri/runtime');
await mkdir(dest, { recursive: true });
for (const runtime of runtimes) {
  const temp = path.join(os.tmpdir(), 'dazedev-runtime-' + runtime.sha.slice(0, 12));
  await mkdir(temp, { recursive: true });
  const response = await fetch(runtime.url);
  if (!response.ok) throw new Error(`Runtime download: ${response.status}`);
  const data = Buffer.from(await response.arrayBuffer());
  if (createHash('sha256').update(data).digest('hex') !== runtime.sha)
    throw new Error(`${runtime.name} checksum mismatch`);
  const archive = path.join(temp, path.basename(runtime.url));
  await writeFile(archive, data);
  const extract = path.join(temp, 'extract');
  await mkdir(extract, { recursive: true });
  if (win)
    execFileSync('powershell', [
      '-NoProfile',
      '-Command',
      `Expand-Archive -LiteralPath '${archive.replaceAll("'", "''")}' -DestinationPath '${extract.replaceAll("'", "''")}' -Force`,
    ]);
  else execFileSync('tar', ['-xzf', archive, '-C', extract]);
  async function collect(folder) {
    for (const ent of await readdir(folder, { withFileTypes: true })) {
      const p = path.join(folder, ent.name);
      if (ent.isDirectory()) await collect(p);
      else if (
        ent.name === 'llama-server.exe' ||
        ent.name === 'llama-server' ||
        /\.(dll|dylib|metallib|so(?:\.\d+)*)$/.test(ent.name) ||
        /license|notice/i.test(ent.name)
      ) {
        const name = /license|notice/i.test(ent.name)
          ? runtime.name.replaceAll(' ', '-') + '-' + ent.name
          : ent.name;
        await copyFile(p, path.join(dest, name));
        if (!win) execFileSync('chmod', ['+x', path.join(dest, name)]);
      }
    }
  }
  await collect(extract);
}
await writeFile(
  path.join(dest, 'runtime-version.txt'),
  runtimes.map((r) => `${r.name}\n${r.sha}\n`).join('\n'),
);
console.log('Verified and prepared bundled speech and cleanup runtimes.');
