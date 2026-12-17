import { useMemo, useState } from 'react';
import { Check, Copy, Download, FileCode2, FolderOpen, Search } from 'lucide-react';
import { ANDROID_PROJECT_FILES, AndroidProjectFile } from '../data/projectLoader';

interface CodeExplorerProps {
  onDownloadZip: () => void;
}

const CATEGORIES: Array<AndroidProjectFile['category'] | 'All'> = [
  'All',
  'Gradle & Manifest',
  'CameraX & OpenGL',
  'Processing & Watermark',
  'Compose UI',
  'Resources',
];

export function CodeExplorer({ onDownloadZip }: CodeExplorerProps) {
  const [selectedCategory, setSelectedCategory] = useState<AndroidProjectFile['category'] | 'All'>('All');
  const [searchQuery, setSearchQuery] = useState('');
  const [selectedPath, setSelectedPath] = useState<string>(
    ANDROID_PROJECT_FILES.find((f) => f.name === 'CameraViewModel.kt')?.path ??
      ANDROID_PROJECT_FILES[0]?.path ??
      ''
  );
  const [copied, setCopied] = useState(false);

  const filteredFiles = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return ANDROID_PROJECT_FILES.filter((file) => {
      const catOk = selectedCategory === 'All' || file.category === selectedCategory;
      const queryOk = !q || file.path.toLowerCase().includes(q) || file.content.toLowerCase().includes(q);
      return catOk && queryOk;
    });
  }, [selectedCategory, searchQuery]);

  const activeFile = useMemo(
    () => ANDROID_PROJECT_FILES.find((f) => f.path === selectedPath) ?? filteredFiles[0] ?? null,
    [selectedPath, filteredFiles]
  );

  const totalLines = useMemo(
    () => ANDROID_PROJECT_FILES.reduce((sum, f) => sum + f.lines, 0),
    []
  );

  const handleCopy = async () => {
    if (!activeFile) return;
    await navigator.clipboard.writeText(activeFile.content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1600);
  };

  const handleDownloadSingle = () => {
    if (!activeFile) return;
    const blob = new Blob([activeFile.content], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = activeFile.name;
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <section className="mx-auto max-w-[1360px] px-4 sm:px-6 py-6">
      <div className="flex flex-col lg:flex-row lg:items-center justify-between gap-4 pb-5 border-b border-white/10">
        <div>
          <h2 className="text-xl font-semibold tracking-tight text-white">
            Native Android Studio Project
          </h2>
          <p className="mt-1 text-xs text-zinc-400 tabular-nums">
            {ANDROID_PROJECT_FILES.length} source files · {totalLines.toLocaleString()} lines · Min SDK 30 (Android 11) · Target SDK 35
          </p>
        </div>
        <button
          onClick={onDownloadZip}
          className="inline-flex items-center justify-center gap-2 rounded-lg bg-[#FF6B00] px-4 py-2.5 text-xs font-semibold text-black hover:bg-[#ff7f24] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
        >
          <Download className="w-4 h-4" />
          Download Ready-to-Build ZIP
        </button>
      </div>

      {/* Category Filters */}
      <div className="mt-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-1 rounded-lg bg-[#12141B] p-1 border border-white/10">
          {CATEGORIES.map((category) => {
            const active = selectedCategory === category;
            return (
              <button
                key={category}
                onClick={() => setSelectedCategory(category)}
                className={`px-3 py-1.5 rounded-md text-xs font-medium transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  active ? 'bg-white text-black' : 'text-zinc-400 hover:text-white'
                }`}
              >
                {category}
              </button>
            );
          })}
        </div>

        <div className="relative w-full sm:w-72">
          <Search className="w-4 h-4 text-zinc-500 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Filter by file or symbol..."
            className="w-full rounded-lg bg-[#12141B] border border-white/10 pl-9 pr-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:outline-none focus:border-[#FF6B00]"
          />
        </div>
      </div>

      {/* Master-Detail Code Layout */}
      <div className="mt-4 grid grid-cols-1 lg:grid-cols-12 gap-4">
        {/* File Tree */}
        <aside className="lg:col-span-4 rounded-xl bg-[#11131A] border border-white/10 overflow-hidden flex flex-col max-h-[680px]">
          <div className="px-4 py-3 border-b border-white/10 flex items-center gap-2 text-xs font-semibold text-zinc-300">
            <FolderOpen className="w-4 h-4 text-[#FF6B00]" />
            <span>TriCamPro/</span>
          </div>
          <div className="overflow-y-auto thin-scroll divide-y divide-white/5">
            {filteredFiles.map((file) => {
              const isSelected = activeFile?.path === file.path;
              return (
                <button
                  key={file.path}
                  onClick={() => setSelectedPath(file.path)}
                  className={`w-full text-left px-4 py-2.5 transition-colors flex items-start justify-between gap-2 cursor-pointer ${
                    isSelected ? 'bg-white/10 text-white' : 'text-zinc-400 hover:bg-white/5 hover:text-zinc-200'
                  }`}
                >
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <FileCode2 className={`w-3.5 h-3.5 shrink-0 ${isSelected ? 'text-[#FF6B00]' : 'text-zinc-500'}`} />
                      <span className="text-xs font-medium truncate">{file.name}</span>
                    </div>
                    <p className="mt-0.5 text-[11px] font-mono text-zinc-500 truncate pl-5">
                      {file.path}
                    </p>
                  </div>
                  <span className="text-[11px] font-mono text-zinc-500 tabular-nums shrink-0">
                    {file.lines}L
                  </span>
                </button>
              );
            })}
            {filteredFiles.length === 0 && (
              <div className="p-6 text-center text-xs text-zinc-500">
                No files matched &ldquo;{searchQuery}&rdquo;.
              </div>
            )}
          </div>
        </aside>

        {/* Source Viewer */}
        <div className="lg:col-span-8 rounded-xl bg-[#0D0F14] border border-white/10 overflow-hidden flex flex-col max-h-[680px]">
          {activeFile ? (
            <>
              <div className="px-4 py-3 border-b border-white/10 flex flex-wrap items-center justify-between gap-2 bg-[#12141B]">
                <div className="min-w-0">
                  <div className="text-xs font-mono font-semibold text-white truncate">
                    {activeFile.path}
                  </div>
                  <div className="text-[11px] text-zinc-400 tabular-nums">
                    {activeFile.category} · {activeFile.lines} lines
                  </div>
                </div>
                <div className="flex items-center gap-2 shrink-0">
                  <button
                    onClick={handleDownloadSingle}
                    className="inline-flex items-center gap-1.5 rounded-md border border-white/15 bg-white/5 px-2.5 py-1.5 text-xs font-medium text-zinc-200 hover:bg-white/10 transition-colors cursor-pointer"
                  >
                    <Download className="w-3.5 h-3.5" />
                    Save File
                  </button>
                  <button
                    onClick={handleCopy}
                    className="inline-flex items-center gap-1.5 rounded-md bg-white px-2.5 py-1.5 text-xs font-semibold text-black hover:bg-zinc-200 transition-colors cursor-pointer"
                  >
                    {copied ? <Check className="w-3.5 h-3.5" /> : <Copy className="w-3.5 h-3.5" />}
                    {copied ? 'Copied' : 'Copy'}
                  </button>
                </div>
              </div>
              <pre className="p-4 overflow-auto thin-scroll text-xs leading-5 font-mono text-zinc-200 flex-1">
                <code>{activeFile.content}</code>
              </pre>
            </>
          ) : null}
        </div>
      </div>
    </section>
  );
}
