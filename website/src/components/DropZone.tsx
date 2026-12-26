import { useLayoutEffect, useRef, useState } from "react";

interface DropZoneProps {
  label: string;
  subtitle?: string;
  accept?: string;
  multiple?: boolean;
  onFiles: (files: File[], signal: AbortSignal) => void;
}

export default function DropZone({ label, subtitle, accept, multiple, onFiles }: DropZoneProps) {
  const [isDragging, setIsDragging] = useState(false);

  const batch = useRef<AbortController | null>(null);
  useLayoutEffect(() => () => batch.current?.abort(), []);

  const startBatch = (files: FileList | null) => {
    if (!files?.length) return;
    batch.current?.abort();
    batch.current = new AbortController();
    onFiles(Array.from(files), batch.current.signal);
  };

  const handleDrop = (e: React.DragEvent) => {
    e.preventDefault();
    setIsDragging(false);
    startBatch(e.dataTransfer.files);
  };

  const handleInput = (e: React.ChangeEvent<HTMLInputElement>) => {
    startBatch(e.target.files);
    e.target.value = "";
  };

  return (
    <div
      className={`border-2 border-dashed rounded-lg p-8 text-center transition-colors ${
        isDragging ? "border-accent bg-accent/10" : "border-border hover:border-muted-foreground"
      }`}
      onDragOver={e => { e.preventDefault(); setIsDragging(true); }}
      onDragLeave={() => setIsDragging(false)}
      onDrop={handleDrop}
    >
      <p className="mb-2 text-muted-foreground">{label}</p>
      {subtitle && <p className="mb-4 text-xs text-muted-foreground whitespace-pre-line">{subtitle}</p>}
      <label className="inline-block cursor-pointer px-4 py-2 rounded bg-muted hover:bg-border transition-colors">
        <input type="file" className="hidden" onChange={handleInput} accept={accept} multiple={multiple} />
        Select Files
      </label>
    </div>
  );
}