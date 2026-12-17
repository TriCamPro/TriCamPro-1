import { useState } from 'react';
import { Download } from 'lucide-react';
import { CameraSimulator } from './components/CameraSimulator';
import { CodeExplorer } from './components/CodeExplorer';
import { ANDROID_PROJECT_FILES } from './data/projectLoader';
import { createZipBlob } from './utils/zipExporter';

type ActiveTab = 'simulator' | 'source' | 'architecture';

export default function App() {
  const [activeTab, setActiveTab] = useState<ActiveTab>('simulator');

  const handleDownloadZip = () => {
    const blob = createZipBlob(
      ANDROID_PROJECT_FILES.map((file) => ({
        path: `TriCamPro/${file.path}`,
        content: file.content,
      }))
    );
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'TriCamPro-GalaxyA30-Android.zip';
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="min-h-screen bg-[#090A0F] text-[#F5F5F7] flex flex-col">
      {/* 3-Zone Top Bar Contract */}
      <header className="sticky top-0 z-30 border-b border-white/10 bg-[#090A0F]/90 backdrop-blur-md">
        <div className="mx-auto max-w-[1360px] px-4 sm:px-6 h-16 flex items-center justify-between gap-8">
          <a
            href="#top"
            onClick={(e) => {
              e.preventDefault();
              setActiveTab('simulator');
            }}
            className="text-lg font-bold tracking-tight text-white whitespace-nowrap shrink-0"
          >
            TriCam Pro
          </a>

          <nav className="flex items-center gap-6 text-sm font-medium">
            <button
              onClick={() => setActiveTab('simulator')}
              className={`whitespace-nowrap shrink-0 transition-colors cursor-pointer ${
                activeTab === 'simulator'
                  ? 'text-white underline underline-offset-8 decoration-[#FF6B00] decoration-2'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              Interactive Preview
            </button>
            <button
              onClick={() => setActiveTab('source')}
              className={`whitespace-nowrap shrink-0 transition-colors cursor-pointer ${
                activeTab === 'source'
                  ? 'text-white underline underline-offset-8 decoration-[#FF6B00] decoration-2'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              Kotlin Source
            </button>
            <button
              onClick={() => setActiveTab('architecture')}
              className={`whitespace-nowrap shrink-0 transition-colors cursor-pointer ${
                activeTab === 'architecture'
                  ? 'text-white underline underline-offset-8 decoration-[#FF6B00] decoration-2'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              APK Build Guide
            </button>
          </nav>

          <button
            onClick={handleDownloadZip}
            className="inline-flex items-center gap-2 rounded-lg bg-[#FF6B00] px-4 py-2 text-xs font-bold text-black hover:bg-[#ff7f24] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Download className="w-3.5 h-3.5" />
            Export Android ZIP
          </button>
        </div>
      </header>

      <main className="flex-1">
        {activeTab === 'simulator' && <CameraSimulator />}
        {activeTab === 'source' && <CodeExplorer onDownloadZip={handleDownloadZip} />}
        {activeTab === 'architecture' && (
          <section className="mx-auto max-w-[1000px] px-4 sm:px-6 py-8 space-y-8">
            <div>
              <h1 className="text-2xl font-bold text-white">
                Building the Native APK for Samsung Galaxy A30
              </h1>
              <p className="mt-2 text-sm text-zinc-400 leading-relaxed">
                Every Gradle script, AndroidManifest permission, OpenGL ES 2.0 shader, and Jetpack Compose screen is included in the exported Android Studio project.
              </p>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="rounded-xl bg-[#11131A] border border-white/10 p-5 space-y-3">
                <h2 className="text-base font-semibold text-white">1. Compile into an APK</h2>
                <ol className="space-y-2 text-xs text-zinc-300 leading-relaxed list-decimal list-inside">
                  <li>Click <strong>Export Android ZIP</strong> in the top bar and extract <code className="text-[#FF6B00]">TriCamPro/</code>.</li>
                  <li>Open the folder in Android Studio (JDK 17, AGP 8.7.3, Gradle 8.9+).</li>
                  <li>Connect your Samsung Galaxy A30 (Android 11 / API 30+) via ADB or run <code className="text-[#FF6B00]">./gradlew assembleRelease</code>.</li>
                  <li>Grant Camera, Microphone, and Gallery permissions on first launch to save to <code className="text-[#FF6B00]">DCIM/TriCamPro</code>.</li>
                </ol>
              </div>

              <div className="rounded-xl bg-[#11131A] border border-white/10 p-5 space-y-3">
                <h2 className="text-base font-semibold text-white">2. Exynos 7904 Hardware Adaptations</h2>
                <ul className="space-y-2 text-xs text-zinc-300 leading-relaxed">
                  <li><strong>LensManager.kt</strong> probes physical Camera2 IDs for the 5MP 0.5x ultrawide sensor and seamlessly falls back to wide FOV optical projection when Samsung restricts secondary IDs.</li>
                  <li><strong>Camera2ProControls.kt</strong> checks <code className="text-[#38BDF8]">MANUAL_SENSOR</code> support before setting <code className="text-[#38BDF8]">SENSOR_EXPOSURE_TIME</code> and ISO, falling back cleanly to AE + FPS floor locking on LIMITED HALs.</li>
                  <li><strong>PhotoPostProcessor.kt</strong> caps working bitmaps to 4608px, processes Night Mode 3-frame EV fusion in 128-row memory strips, and computes DOF bokeh at quarter scale.</li>
                </ul>
              </div>
            </div>
          </section>
        )}
      </main>
    </div>
  );
}
