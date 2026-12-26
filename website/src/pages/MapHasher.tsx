import { useState, useCallback } from "react";
import DropZone from "@/components/DropZone";
import FileErrorList from "@/components/FileErrorList";
import { UUID_RE, parseUUIDs, uuidsToBytes, parseImageUUIDs, mapColorsToUuid } from "@/lib/uuid";
import { parseMapDataFromDat } from "@/lib/mapDat";
import { extractMapsFromCache } from "@/lib/javaDeserialize";
import { downloadBlob, loadImageFromFile, nextFrame, readFile } from "@/lib/browser";

function getFileExtension(name: string): string {
  const dot = name.lastIndexOf(".");
  return dot >= 0 ? name.slice(dot + 1).toLowerCase() : "";
}

const dedupeUuids = (list: string[]) => [...new Set(list)];

async function processFile(file: File, signal: AbortSignal): Promise<string[]> {
  const ext = getFileExtension(file.name);
  switch (ext) {
    case "png": return parseImageUUIDs(await loadImageFromFile(file, signal));
    case "dat": {
      const map = parseMapDataFromDat(await readFile(file, signal));
      return [mapColorsToUuid(map.colors, map.locked)];
    }
    case "cache": {
      const maps = extractMapsFromCache(await readFile(file, signal));
      if (!maps.length) throw new Error("No map data found in cache file");
      return maps.map(m => mapColorsToUuid(m.colors, m.locked));
    }
    case "group": {
      const buffer = await readFile(file, signal);
      if (!buffer.byteLength) throw new Error("File is empty");
      if (buffer.byteLength % 16) throw new Error(`File length (${buffer.byteLength} bytes) is not divisible by 16 (UUID length)`);
      return parseUUIDs(buffer);
    }
    default: throw new Error(`Unsupported file type: .${ext || "(none)"}`);
  }
}

export default function MapHasher() {
  const [uuids, setUuids] = useState<string[]>([]);
  const [copied, setCopied] = useState(false);
  const [errors, setErrors] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  const [statusText, setStatusText] = useState<string | null>(null);
  const [isEditing, setIsEditing] = useState(false);
  const [editText, setEditText] = useState("");

  const handleFiles = useCallback(async (files: File[], signal: AbortSignal) => {
    setUuids([]);
    setCopied(false);
    setErrors([]);
    setIsEditing(false);
    setLoading(true);
    setStatusText(null);
    const allUuids = new Set<string>();
    const allErrors: string[] = [];

    for (const [i, file] of files.entries()) {
      setStatusText(`[${i + 1}/${files.length}] ${file.name}`);
      await nextFrame();
      try {
        for (const uuid of await processFile(file, signal)) allUuids.add(uuid);
      } catch (err) {
        allErrors.push(`${file.name}: ${err instanceof Error ? err.message : "Unknown error"}`);
      }
      if (signal.aborted) return;
    }
    setLoading(false);
    setStatusText(null);

    if (allErrors.length) setErrors(allErrors);
    else if (!allUuids.size) setErrors(["No UUIDs found in the uploaded files."]);
    setUuids([...allUuids]);
  }, []);

  const handleEdit = () => { setEditText(uuids.join("\n")); setIsEditing(true); };

  const handleSave = () => {
    const lines = editText.split("\n").map(l => l.trim()).filter(Boolean);
    const bytes = uuidsToBytes(lines);
    downloadBlob(new Blob([bytes]), "uuids.bin");
    setUuids(lines);
    setIsEditing(false);
    setErrors([]);
  };

  const copyAll = async () => {
    await navigator.clipboard.writeText(dedupeUuids(uuids).join("\n"));
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  const editLines = isEditing
    ? editText.split("\n").map(l => l.trim().toLowerCase()).filter(Boolean)
    : [];
  const invalidCount = editLines.filter(l => !UUID_RE.test(l)).length;
  const editSet = new Set(editLines);
  const origSet = new Set(uuids.map(u => u.toLowerCase()));
  const uniqueCount = (isEditing ? editSet : origSet).size;
  const saveDisabled = !isEditing || invalidCount > 0 || editSet.symmetricDifference(origSet).size === 0;

  return (
    <div>
      <p className="text-sm text-muted-foreground mb-4">
        Find map hash codes for .png images, .dat file, .cache files (from ./evmod/mapart_caches/), or .group files (from ./evmod/mapart_groups/)
      </p>

      <DropZone
        label="Drop files here"
        subtitle="Supports .png, .dat, .cache, and .group"
        accept=".png,.dat,.cache,.group"
        multiple
        onFiles={handleFiles}
      />
      {loading && <p className="mt-4 text-sm text-muted-foreground">{statusText ?? "Reading file…"}</p>}

      <FileErrorList errors={errors} />

      {uuids.length > 0 && (
        <div className="mt-6 border border-border rounded-lg p-4">
          <div className="mb-3 flex items-center justify-between">
            <span className="text-sm text-muted-foreground">
              {isEditing && invalidCount > 0
                ? <span className="text-red-500">{invalidCount} invalid UUID{invalidCount !== 1 && "s"}</span>
                : `${uniqueCount} UUID${uniqueCount !== 1 ? "s" : ""}`}
            </span>
            <div className="flex gap-2">
              <button onClick={copyAll} className="px-3 py-1 text-sm rounded hover:bg-muted transition-colors">
                {copied ? "✓ Copied" : "Copy All"}
              </button>
              {isEditing ? (
                <button
                  onClick={handleSave}
                  disabled={saveDisabled}
                  className={`px-3 py-1 text-sm rounded transition-colors ${
                    saveDisabled
                      ? "bg-muted text-muted-foreground cursor-not-allowed"
                      : "bg-accent text-accent-foreground hover:bg-accent/80"
                  }`}
                >
                  Save
                </button>
              ) : (
                <button onClick={handleEdit} className="px-3 py-1 text-sm rounded hover:bg-muted transition-colors">
                  Edit
                </button>
              )}
            </div>
          </div>
          <div className="max-h-96 overflow-auto rounded bg-muted p-4">
            {isEditing ? (
              <textarea
                value={editText}
                onChange={e => setEditText(e.target.value)}
                className="w-full h-64 font-mono text-sm bg-transparent border-none outline-none resize-none"
              />
            ) : (
              <pre className="font-mono text-sm whitespace-pre-wrap break-all">{uuids.join("\n")}</pre>
            )}
          </div>
        </div>
      )}
    </div>
  );
}