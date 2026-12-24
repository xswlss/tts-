import { gzipSync, gunzipSync } from "node:zlib";

export async function gzip(input: string | ArrayBuffer | Uint8Array): Promise<ArrayBuffer> {
  const buf =
    typeof input === "string"
      ? Buffer.from(input, "utf-8")
      : input instanceof Uint8Array
        ? Buffer.from(input.buffer, input.byteOffset, input.byteLength)
        : Buffer.from(input);
  const out = gzipSync(buf);
  return out.buffer.slice(out.byteOffset, out.byteOffset + out.byteLength);
}

export async function gunzip(input: ArrayBuffer | Uint8Array): Promise<ArrayBuffer> {
  const buf =
    input instanceof Uint8Array
      ? Buffer.from(input.buffer, input.byteOffset, input.byteLength)
      : Buffer.from(input);
  const out = gunzipSync(buf);
  return out.buffer.slice(out.byteOffset, out.byteOffset + out.byteLength);
}

export function concatArrayBuffers(...buffers: ArrayBuffer[]): ArrayBuffer {
  const total = buffers.reduce((sum, b) => sum + b.byteLength, 0);
  const out = new Uint8Array(total);
  let offset = 0;
  for (const b of buffers) {
    out.set(new Uint8Array(b), offset);
    offset += b.byteLength;
  }
  return out.buffer;
}

export function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
