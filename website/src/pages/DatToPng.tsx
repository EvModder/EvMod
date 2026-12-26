import { useState, useCallback } from "react";
import DropZone from "@/components/DropZone";
import FileErrorList from "@/components/FileErrorList";
import MapImageGallery from "@/components/MapImageGallery";
import { readFile } from "@/lib/browser";
import { parseMapDataFromDat } from "@/lib/mapDat";
import { buildMapImages, type MapImage } from "@/lib/mapPng";

export default function DatToPng() {
  const [images, setImages] = useState<MapImage[]>([]);
  const [errors, setErrors] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);

  const handleFiles = useCallback(async (files: File[], signal: AbortSignal) => {
    setErrors([]);
    setImages([]);
    setLoading(true);
    const result = await buildMapImages({
      files,
      signal,
      parseMaps: async file => [parseMapDataFromDat(await readFile(file, signal))],
      buildStem: file => file.name.replace(/\.dat$/i, ""),
    });
    if (!result) return;
    setImages(result.images);
    setErrors(result.errors);
    setLoading(false);
  }, []);

  return (
    <div>
      <p className="text-sm text-muted-foreground mb-4">
        Convert Minecraft map .dat files to PNG images
      </p>

      <DropZone
        label="Drop .dat files here"
        subtitle="GZip-compressed NBT map files from your world's ./data/ folder"
        accept=".dat"
        multiple
        onFiles={handleFiles}
      />

      {loading && <p className="mt-4 text-muted-foreground text-sm">Processing…</p>}
      <FileErrorList errors={errors} />

      {images.length > 0 && <MapImageGallery images={images} zipName="maps.zip" />}
    </div>
  );
}