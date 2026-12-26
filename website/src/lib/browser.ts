/**
 * Browser IO helpers.
 * Exports: `nextFrame`, `downloadUrl`, `downloadBlob`, `zipAndDownload`, `readFile`, `loadImageFromFile`.
 */
import JSZip from "jszip";

interface NamedBlob {
  name: string;
  blob: Blob;
}

export const nextFrame = () => new Promise<void>(resolve => requestAnimationFrame(() => resolve()));

export const downloadUrl = (url: string, name: string) => {
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
};

export const downloadBlob = (blob: Blob, name: string) => {
  const url = URL.createObjectURL(blob);
  downloadUrl(url, name);
  URL.revokeObjectURL(url);
};

export const zipAndDownload = async (items: NamedBlob[], zipName: string) => {
  const zip = new JSZip();
  for (const { name, blob } of items) zip.file(name, blob);
  downloadBlob(await zip.generateAsync({ type: "blob" }), zipName);
};

export const readFile = async (file: File, signal: AbortSignal) => {
  signal.throwIfAborted();
  const buffer = await file.arrayBuffer();
  signal.throwIfAborted();
  return buffer;
};

export const loadImageFromFile = async (file: File, signal: AbortSignal) => {
  signal.throwIfAborted();
  const img = new Image();
  const url = URL.createObjectURL(file);
  const cancel = () => img.removeAttribute("src");
  signal.addEventListener("abort", cancel);
  try {
    img.src = url;
    await img.decode();
    return img;
  } catch {
    throw new Error("Failed to load image");
  } finally {
    signal.removeEventListener("abort", cancel);
    URL.revokeObjectURL(url);
  }
};