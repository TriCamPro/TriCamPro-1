import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Camera,
  Download,
  Flashlight,
  Image as ImageIcon,
  RefreshCw,
  Settings,
  Video,
  X,
} from 'lucide-react';
import {
  BRAND_META,
  BrandMode,
  CaptureMode,
  GALAXY_PRESETS,
  GridMode,
  IPHONE_PRESETS,
  LENS_OPTIONS,
  OPPO_PRESETS,
  PRESETS_BY_MODE,
  WebFilterPreset,
} from '../data/presets';

import samplePortrait from '../assets/images/sample_street_portrait_1797536627660.jpg';
import sampleNight from '../assets/images/sample_neon_night_1797536628679.jpg';
import sampleAlpine from '../assets/images/sample_alpine_landscape_1797536628446.jpg';

const SAMPLE_SCENES = [
  { id: 'portrait', label: 'Street Portrait', src: samplePortrait },
  { id: 'night', label: 'Night Lanterns', src: sampleNight },
  { id: 'alpine', label: 'Alpine Valley', src: sampleAlpine },
] as const;

const FAST_SHUTTER_OPTIONS = [
  { label: '1/250s', value: '1/250s' },
  { label: '1/500s', value: '1/500s' },
  { label: '1/1000s', value: '1/1000s' },
];

const OPPO_ISO_OPTIONS = [0, 100, 200, 400, 800, 1600, 3200];
const OPPO_SHUTTER_OPTIONS = ['AUTO', '1/4000', '1/1000', '1/500', '1/250', '1/125', '1/60', '1/30', '1/15', '1/4'];
const OPPO_EV_OPTIONS = [-2.0, -1.0, -0.5, 0.0, 0.5, 1.0, 2.0];

export function CameraSimulator() {
  // Persisted Settings
  const [watermarkEnabled, setWatermarkEnabled] = useState<boolean>(() => {
    const saved = localStorage.getItem('tricam_watermark');
    return saved === null ? true : saved === 'true';
  });
  const [gridMode, setGridMode] = useState<GridMode>(() => {
    return (localStorage.getItem('tricam_grid') as GridMode) || 'RULE_OF_THIRDS';
  });
  const [shutterSound, setShutterSound] = useState<boolean>(true);

  // Core Camera State
  const [brandMode, setBrandMode] = useState<BrandMode>('IPHONE');
  const [captureMode, setCaptureMode] = useState<CaptureMode>('PHOTO');
  const [activeLensTag, setActiveLensTag] = useState<string>('1x');
  const [flashMode, setFlashMode] = useState<'OFF' | 'AUTO' | 'ON'>('OFF');
  const [sceneId, setSceneId] = useState<string>('portrait');
  const [useLiveWebcam, setUseLiveWebcam] = useState<boolean>(false);
  const [webcamError, setWebcamError] = useState<string | null>(null);

  // Brand-Specific Controls
  const [iphoneAperture, setIphoneAperture] = useState<number>(1.48);
  const [iphoneStyleId, setIphoneStyleId] = useState<string>(IPHONE_PRESETS[0].id);
  const [iphoneVideoStab, setIphoneVideoStab] = useState<boolean>(true);

  const [galaxyFilterId, setGalaxyFilterId] = useState<string>(GALAXY_PRESETS[0].id);
  const [fastShutterEnabled, setFastShutterEnabled] = useState<boolean>(false);
  const [fastShutterSpeed, setFastShutterSpeed] = useState<string>('1/500s');
  const [horizonLockEnabled, setHorizonLockEnabled] = useState<boolean>(true);
  const [simulatedRollDeg, setSimulatedRollDeg] = useState<number>(-2.4);

  const [oppoFilterId, setOppoFilterId] = useState<string>(OPPO_PRESETS[0].id);
  const [oppoIso, setOppoIso] = useState<number>(0);
  const [oppoShutter, setOppoShutter] = useState<string>('AUTO');
  const [oppoEv, setOppoEv] = useState<number>(0.0);

  // Viewfinder interactions & Capture output
  const [focusPoint, setFocusPoint] = useState<{ x: number; y: number }>({ x: 0.5, y: 0.45 });
  const [showFocusBox, setShowFocusBox] = useState<boolean>(false);
  const [isRecording, setIsRecording] = useState<boolean>(false);
  const [recordingSeconds, setRecordingSeconds] = useState<number>(0);
  const [isCapturing, setIsCapturing] = useState<boolean>(false);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);

  const [showSettings, setShowSettings] = useState<boolean>(false);
  const [capturedPhotos, setCapturedPhotos] = useState<Array<{ url: string; label: string; timestamp: string }>>([]);
  const [showGalleryModal, setShowGalleryModal] = useState<boolean>(false);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);

  useEffect(() => {
    localStorage.setItem('tricam_watermark', String(watermarkEnabled));
  }, [watermarkEnabled]);

  useEffect(() => {
    localStorage.setItem('tricam_grid', gridMode);
  }, [gridMode]);

  useEffect(() => {
    if (!isRecording) {
      setRecordingSeconds(0);
      return;
    }
    const id = window.setInterval(() => {
      setRecordingSeconds((prev) => prev + 1);
    }, 1000);
    return () => window.clearInterval(id);
  }, [isRecording]);

  useEffect(() => {
    if (!useLiveWebcam) {
      streamRef.current?.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
      return;
    }

    let cancelled = false;
    navigator.mediaDevices
      ?.getUserMedia({ video: { facingMode: 'environment' }, audio: false })
      .then((stream) => {
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        streamRef.current = stream;
        if (videoRef.current) {
          videoRef.current.srcObject = stream;
        }
        setWebcamError(null);
      })
      .catch(() => {
        setWebcamError('Camera permission unavailable in browser — showing studio scene.');
        setUseLiveWebcam(false);
      });

    return () => {
      cancelled = true;
      streamRef.current?.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    };
  }, [useLiveWebcam]);

  const activePreset: WebFilterPreset = useMemo(() => {
    const list = PRESETS_BY_MODE[brandMode];
    const id =
      brandMode === 'IPHONE'
        ? iphoneStyleId
        : brandMode === 'GALAXY'
          ? galaxyFilterId
          : oppoFilterId;
    return list.find((p) => p.id === id) ?? list[0];
  }, [brandMode, iphoneStyleId, galaxyFilterId, oppoFilterId]);

  const activeLens = useMemo(
    () => LENS_OPTIONS.find((l) => l.tag === activeLensTag) ?? LENS_OPTIONS[1],
    [activeLensTag]
  );

  const brandMeta = BRAND_META[brandMode];

  const activeScene = useMemo(
    () => SAMPLE_SCENES.find((s) => s.id === sceneId) ?? SAMPLE_SCENES[0],
    [sceneId]
  );

  const dofBlurPx =
    brandMode === 'IPHONE' && captureMode !== 'VIDEO'
      ? Math.max(0, ((4.0 - iphoneAperture) / (4.0 - 1.48)) * 7.5)
      : 0;

  const zoomScale = activeLens.zoom === 0.5 ? 0.92 : Math.min(2.6, 1 + (activeLens.zoom - 1) * 0.24);

  const handleViewfinderTap = (e: React.MouseEvent<HTMLDivElement>) => {
    const rect = e.currentTarget.getBoundingClientRect();
    const x = Math.min(0.92, Math.max(0.08, (e.clientX - rect.left) / rect.width));
    const y = Math.min(0.92, Math.max(0.08, (e.clientY - rect.top) / rect.height));
    setFocusPoint({ x, y });
    setShowFocusBox(true);
    window.setTimeout(() => setShowFocusBox(false), 1600);
  };

  const renderWatermarkedCanvas = async () => {
    setIsCapturing(true);
    setStatusMessage(
      captureMode === 'NIGHT'
        ? brandMode === 'OPPO'
          ? 'Fusing 3-frame bracket (preserving deep shadows)...'
          : 'Fusing 3-frame Night Mode bracket (-EV / 0 / +EV)...'
        : null
    );

    if (captureMode === 'NIGHT') {
      await new Promise((r) => setTimeout(r, 420));
    }

    try {
      const sourceEl: HTMLImageElement | HTMLVideoElement = await new Promise((resolve, reject) => {
        if (useLiveWebcam && videoRef.current && videoRef.current.readyState >= 2) {
          resolve(videoRef.current);
          return;
        }
        const img = new Image();
        img.crossOrigin = 'anonymous';
        img.onload = () => resolve(img);
        img.onerror = reject;
        img.src = activeScene.src;
      });

      const rawW = sourceEl instanceof HTMLVideoElement ? sourceEl.videoWidth : sourceEl.naturalWidth;
      const rawH = sourceEl instanceof HTMLVideoElement ? sourceEl.videoHeight : sourceEl.naturalHeight;

      const cropRatio = activeLens.zoom > 1 ? 1 / Math.min(activeLens.zoom, 4) : 1;
      const sw = Math.round(rawW * cropRatio);
      const sh = Math.round(rawH * cropRatio);
      const sx = Math.round((rawW - sw) / 2);
      const sy = Math.round((rawH - sh) / 2);

      let outW = 1080;
      let outH = Math.round((sh / sw) * outW);

      if (brandMode === 'OPPO' && activePreset.isXpan) {
        outH = Math.round(outW / (65 / 24));
      }

      const photoCanvas = document.createElement('canvas');
      photoCanvas.width = outW;
      photoCanvas.height = outH;
      const pctx = photoCanvas.getContext('2d');
      if (!pctx) return;

      pctx.filter = activePreset.cssFilter;
      if (brandMode === 'OPPO' && activePreset.isXpan) {
        const xpanSourceH = Math.round(sw / (65 / 24));
        const xpanSy = Math.max(0, sy + Math.round((sh - xpanSourceH) / 2));
        pctx.drawImage(sourceEl, sx, xpanSy, sw, Math.min(xpanSourceH, rawH - xpanSy), 0, 0, outW, outH);
      } else {
        pctx.drawImage(sourceEl, sx, sy, sw, sh, 0, 0, outW, outH);
      }
      pctx.filter = 'none';

      // Optional optical vignette
      if (activePreset.vignette > 0.01) {
        const grad = pctx.createRadialGradient(
          outW / 2,
          outH / 2,
          outW * 0.25,
          outW / 2,
          outH / 2,
          Math.max(outW, outH) * 0.72
        );
        grad.addColorStop(0, 'rgba(0,0,0,0)');
        grad.addColorStop(1, `rgba(0,0,0,${(activePreset.vignette * 0.75).toFixed(2)})`);
        pctx.fillStyle = grad;
        pctx.fillRect(0, 0, outW, outH);
      }

      const footerH = watermarkEnabled ? 132 : 0;
      const finalCanvas = document.createElement('canvas');
      finalCanvas.width = outW;
      finalCanvas.height = outH + footerH;
      const ctx = finalCanvas.getContext('2d');
      if (!ctx) return;

      ctx.drawImage(photoCanvas, 0, 0);

      if (watermarkEnabled) {
        const now = new Date();
        const dateText = `${now.getFullYear()}.${String(now.getMonth() + 1).padStart(2, '0')}.${String(now.getDate()).padStart(2, '0')}  ${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
        const shutterText =
          brandMode === 'GALAXY' && fastShutterEnabled
            ? fastShutterSpeed
            : brandMode === 'OPPO' && oppoShutter !== 'AUTO'
              ? `${oppoShutter}s`
              : captureMode === 'NIGHT'
                ? '1/15s'
                : '1/120s';
        const isoText =
          brandMode === 'OPPO' && oppoIso > 0
            ? oppoIso
            : captureMode === 'NIGHT'
              ? 800
              : brandMode === 'GALAXY' && fastShutterEnabled
                ? 400
                : 100;
        const fStopText =
          brandMode === 'IPHONE'
            ? `f/${iphoneAperture.toFixed(2)}`
            : activeLens.tag === '0.5x'
              ? 'f/2.2'
              : 'f/1.7';

        if (brandMode === 'IPHONE') {
          ctx.fillStyle = '#FAFAFA';
          ctx.fillRect(0, outH, outW, footerH);
          ctx.fillStyle = '#E5E5EA';
          ctx.fillRect(0, outH, outW, 2);

          ctx.fillStyle = '#111111';
          ctx.font = '700 28px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('Shot on iPhone 18 Pro Max', 48, outH + 58);

          ctx.fillStyle = '#6E6E73';
          ctx.font = '500 20px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('Triple-Camera System', 48, outH + 92);

          ctx.textAlign = 'right';
          ctx.fillStyle = '#1C1C1E';
          ctx.font = '700 22px "JetBrains Mono", monospace';
          ctx.fillText(`${activeLens.focalMm}mm  ${fStopText}  ${shutterText}`, outW - 48, outH + 58);
          ctx.fillStyle = '#8E8E93';
          ctx.font = '400 18px "Plus Jakarta Sans", sans-serif';
          ctx.fillText(dateText, outW - 48, outH + 92);
        } else if (brandMode === 'GALAXY') {
          ctx.fillStyle = '#0E1117';
          ctx.fillRect(0, outH, outW, footerH);
          ctx.fillStyle = '#38BDF8';
          ctx.fillRect(44, outH + 32, 6, 68);

          ctx.fillStyle = '#FFFFFF';
          ctx.font = '700 27px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('Samsung Galaxy S26 Ultra', 68, outH + 58);

          ctx.fillStyle = '#94A3B8';
          ctx.font = '500 19px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('200MP Pro Grade Camera', 68, outH + 92);

          ctx.textAlign = 'right';
          ctx.fillStyle = '#E2E8F0';
          ctx.font = '700 21px "JetBrains Mono", monospace';
          ctx.fillText(`${activeLens.focalMm}mm  ${shutterText}  ISO ${isoText}`, outW - 48, outH + 58);
          ctx.fillStyle = '#64748B';
          ctx.font = '400 18px "Plus Jakarta Sans", sans-serif';
          ctx.fillText(dateText, outW - 48, outH + 92);
        } else {
          ctx.fillStyle = '#FFFFFF';
          ctx.fillRect(0, outH, outW, footerH);

          ctx.fillStyle = '#FF6B00';
          ctx.beginPath();
          ctx.roundRect(44, outH + 36, 60, 60, 12);
          ctx.fill();

          ctx.fillStyle = '#FFFFFF';
          ctx.textAlign = 'center';
          ctx.font = '700 36px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('H', 74, outH + 78);

          ctx.textAlign = 'left';
          ctx.fillStyle = '#111827';
          ctx.font = '700 26px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('OPPO Find X10 Pro Max', 124, outH + 58);

          ctx.fillStyle = '#FF6B00';
          ctx.font = '700 19px "Plus Jakarta Sans", sans-serif';
          ctx.fillText('Co-Engineered with Hasselblad', 124, outH + 92);

          ctx.textAlign = 'right';
          ctx.fillStyle = '#1F2937';
          ctx.font = '700 20px "JetBrains Mono", monospace';
          ctx.fillText(`${activeLens.focalMm}mm  ${fStopText}  ${shutterText}  ISO ${isoText}`, outW - 44, outH + 58);
          ctx.fillStyle = '#6B7280';
          ctx.font = '400 18px "Plus Jakarta Sans", sans-serif';
          ctx.fillText(dateText, outW - 44, outH + 92);
        }
      }

      const dataUrl = finalCanvas.toDataURL('image/jpeg', 0.94);
      setCapturedPhotos((prev) => [
        {
          url: dataUrl,
          label: `${brandMeta.displayTitle} · ${activePreset.name}`,
          timestamp: new Date().toLocaleTimeString(),
        },
        ...prev,
      ]);
      setStatusMessage(
        watermarkEnabled ? `Captured with ${brandMeta.shortLabel} watermark` : 'Captured clean full-res frame'
      );
    } finally {
      setIsCapturing(false);
    }
  };

  const handleShutter = () => {
    if (captureMode === 'VIDEO') {
      setIsRecording((prev) => !prev);
      return;
    }
    void renderWatermarkedCanvas();
  };

  return (
    <section className="mx-auto max-w-[1360px] px-4 sm:px-6 py-6">
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-start">
        {/* Left Column: Interactive Device Camera Mockup */}
        <div className="lg:col-span-6 flex justify-center">
          <div className="w-full max-w-[420px] rounded-[28px] bg-[#06070A] border border-white/15 overflow-hidden shadow-2xl">
            {/* Top Mode Toggle Bar (Matches Android TopModeSwitcherBar) */}
            <div className="bg-black/85 px-3 pt-3 pb-2.5 space-y-2.5 border-b border-white/10">
              <div className="flex items-center justify-between">
                <button
                  onClick={() =>
                    setFlashMode((m) => (m === 'OFF' ? 'AUTO' : m === 'AUTO' ? 'ON' : 'OFF'))
                  }
                  aria-label="Toggle flash mode"
                  className="h-9 w-9 flex items-center justify-center rounded-full hover:bg-white/10 transition-colors cursor-pointer"
                >
                  <Flashlight
                    className={`w-4 h-4 ${
                      flashMode === 'ON'
                        ? 'text-[#FFD60A]'
                        : flashMode === 'AUTO'
                          ? 'text-sky-400'
                          : 'text-zinc-300'
                    }`}
                  />
                </button>

                {isRecording ? (
                  <div className="inline-flex items-center gap-2 rounded-full bg-red-500/20 px-3 py-1 text-xs font-mono font-bold text-white tabular-nums">
                    <span className="w-2 h-2 rounded-full bg-red-500 animate-pulse" />
                    {String(Math.floor(recordingSeconds / 60)).padStart(2, '0')}:
                    {String(recordingSeconds % 60).padStart(2, '0')}
                  </div>
                ) : (
                  <div className="text-center">
                    <div className="text-xs font-semibold text-white">{brandMeta.displayTitle}</div>
                    <div className="text-[10px] text-zinc-400">
                      {brandMeta.subtitle} · {watermarkEnabled ? 'Stamp ON' : 'Clean Save'}
                    </div>
                  </div>
                )}

                <button
                  onClick={() => setShowSettings(true)}
                  aria-label="Open camera settings"
                  className="h-9 w-9 flex items-center justify-center rounded-full hover:bg-white/10 transition-colors cursor-pointer"
                >
                  <Settings className="w-4 h-4 text-zinc-200" />
                </button>
              </div>

              {/* 3-Way Flagship Mode Switcher */}
              <div className="grid grid-cols-3 gap-1 rounded-xl bg-[#14171F] border border-white/10 p-1">
                {(['IPHONE', 'GALAXY', 'OPPO'] as BrandMode[]).map((mode) => {
                  const selected = brandMode === mode;
                  const meta = BRAND_META[mode];
                  return (
                    <button
                      key={mode}
                      onClick={() => {
                        setBrandMode(mode);
                        setStatusMessage(null);
                      }}
                      style={{
                        backgroundColor: selected ? meta.accent : 'transparent',
                        color: selected ? '#000000' : '#9CA3AF',
                      }}
                      className="rounded-lg py-1.5 text-xs font-semibold transition-colors whitespace-nowrap shrink-0 cursor-pointer"
                    >
                      {meta.shortLabel}
                    </button>
                  );
                })}
              </div>
            </div>

            {/* Live Viewfinder Area */}
            <div
              onClick={handleViewfinderTap}
              className="relative aspect-[3/4] w-full bg-black overflow-hidden select-none cursor-crosshair"
            >
              {useLiveWebcam ? (
                <video
                  ref={videoRef}
                  autoPlay
                  playsInline
                  muted
                  style={{
                    filter: activePreset.cssFilter,
                    transform: `scale(${zoomScale})`,
                  }}
                  className="w-full h-full object-cover transition-transform duration-200"
                />
              ) : (
                <img
                  src={activeScene.src}
                  alt={activeScene.label}
                  referrerPolicy="no-referrer"
                  style={{
                    filter: activePreset.cssFilter,
                    transform: `scale(${zoomScale})`,
                  }}
                  className="w-full h-full object-cover transition-transform duration-200"
                />
              )}

              {/* Simulated Variable Aperture DOF Blur Overlay (iPhone Mode) */}
              {dofBlurPx > 0.2 && (
                <div
                  style={{
                    backdropFilter: `blur(${dofBlurPx.toFixed(1)}px)`,
                    WebkitBackdropFilter: `blur(${dofBlurPx.toFixed(1)}px)`,
                    maskImage: `radial-gradient(circle at ${focusPoint.x * 100}% ${focusPoint.y * 100}%, transparent 18%, black 60%)`,
                    WebkitMaskImage: `radial-gradient(circle at ${focusPoint.x * 100}% ${focusPoint.y * 100}%, transparent 18%, black 60%)`,
                  }}
                  className="absolute inset-0 pointer-events-none"
                />
              )}

              {/* Optical Vignette */}
              {activePreset.vignette > 0.01 && (
                <div
                  style={{
                    background: `radial-gradient(circle, transparent 48%, rgba(0,0,0,${activePreset.vignette}) 100%)`,
                  }}
                  className="absolute inset-0 pointer-events-none"
                />
              )}

              {/* Composition Grid */}
              {gridMode !== 'OFF' && (
                <div className="absolute inset-0 pointer-events-none">
                  {(gridMode === 'RULE_OF_THIRDS' ? [33.33, 66.66] : [38.2, 61.8]).map((pct) => (
                    <div key={pct}>
                      <div
                        style={{ left: `${pct}%` }}
                        className="absolute top-0 bottom-0 w-px bg-white/25"
                      />
                      <div
                        style={{ top: `${pct}%` }}
                        className="absolute left-0 right-0 h-px bg-white/25"
                      />
                    </div>
                  ))}
                </div>
              )}

              {/* XPAN 65:24 Panoramic Mask */}
              {brandMode === 'OPPO' && activePreset.isXpan && (
                <div className="absolute inset-0 pointer-events-none flex flex-col justify-between">
                  <div className="h-[26%] bg-black/75 border-b border-[#FF6B00]/70" />
                  <div className="h-[26%] bg-black/75 border-t border-[#FF6B00]/70" />
                </div>
              )}

              {/* Galaxy Video Horizon Lock Indicator */}
              {brandMode === 'GALAXY' && captureMode === 'VIDEO' && horizonLockEnabled && (
                <div className="absolute inset-0 flex items-center justify-center pointer-events-none">
                  <div
                    style={{ transform: `rotate(${-simulatedRollDeg}deg)` }}
                    className="flex items-center gap-4 transition-transform duration-150"
                  >
                    <div
                      className={`w-12 h-0.5 ${Math.abs(simulatedRollDeg) < 1.8 ? 'bg-[#38BDF8]' : 'bg-white/85'}`}
                    />
                    <div
                      className={`w-1.5 h-1.5 rounded-full ${Math.abs(simulatedRollDeg) < 1.8 ? 'bg-[#38BDF8]' : 'bg-white'}`}
                    />
                    <div
                      className={`w-12 h-0.5 ${Math.abs(simulatedRollDeg) < 1.8 ? 'bg-[#38BDF8]' : 'bg-white/85'}`}
                    />
                  </div>
                </div>
              )}

              {/* Tap-to-Focus Reticle */}
              {showFocusBox && (
                <div
                  style={{
                    left: `${focusPoint.x * 100}%`,
                    top: `${focusPoint.y * 100}%`,
                    borderColor: brandMeta.accent,
                  }}
                  className="absolute -translate-x-1/2 -translate-y-1/2 w-14 h-14 rounded-lg border-2 pointer-events-none"
                />
              )}

              {/* Status Banner */}
              {statusMessage && (
                <div className="absolute top-3 left-1/2 -translate-x-1/2 rounded-lg bg-black/75 border border-white/15 px-3 py-1 text-[11px] font-mono text-white whitespace-nowrap">
                  {statusMessage}
                </div>
              )}
            </div>

            {/* Mode-Specific Control Deck */}
            <div className="bg-black/85 px-3 py-2.5 space-y-2 border-t border-white/10">
              {/* Filter / Style Swatches */}
              <div className="flex items-center gap-2.5 overflow-x-auto thin-scroll pb-1">
                {PRESETS_BY_MODE[brandMode].map((preset) => {
                  const selected = preset.id === activePreset.id;
                  return (
                    <button
                      key={preset.id}
                      onClick={() => {
                        if (brandMode === 'IPHONE') setIphoneStyleId(preset.id);
                        else if (brandMode === 'GALAXY') setGalaxyFilterId(preset.id);
                        else setOppoFilterId(preset.id);
                      }}
                      className="flex flex-col items-center gap-1 shrink-0 cursor-pointer"
                    >
                      <span
                        style={{
                          background: `linear-gradient(135deg, ${preset.swatchPrimary}, ${preset.swatchSecondary})`,
                          borderColor: selected ? brandMeta.accent : 'rgba(255,255,255,0.25)',
                        }}
                        className="w-7 h-7 rounded-full border-2 block"
                      />
                      <span
                        style={{ color: selected ? brandMeta.accent : '#9CA3AF' }}
                        className="text-[10px] font-medium whitespace-nowrap"
                      >
                        {preset.shortName}
                      </span>
                    </button>
                  );
                })}
              </div>

              {/* Brand Secondary Controls */}
              {brandMode === 'IPHONE' && captureMode !== 'VIDEO' && (
                <div className="flex items-center gap-3 px-1">
                  <span className="text-xs font-mono font-bold text-[#FFD60A] w-12 tabular-nums">
                    f/{iphoneAperture.toFixed(2)}
                  </span>
                  <input
                    type="range"
                    min={1.48}
                    max={4.0}
                    step={0.04}
                    value={iphoneAperture}
                    onChange={(e) => setIphoneAperture(parseFloat(e.target.value))}
                    className="flex-1 accent-[#FFD60A] cursor-pointer"
                  />
                  <span className="text-[10px] text-zinc-400 font-medium">DOF</span>
                </div>
              )}

              {brandMode === 'IPHONE' && captureMode === 'VIDEO' && (
                <div className="flex items-center justify-between px-1">
                  <span className="text-xs text-zinc-300">Action Stabilization</span>
                  <button
                    onClick={() => setIphoneVideoStab((v) => !v)}
                    className={`rounded-md px-2.5 py-1 text-[11px] font-bold cursor-pointer ${
                      iphoneVideoStab ? 'bg-[#FFD60A] text-black' : 'bg-[#1F2430] text-zinc-300'
                    }`}
                  >
                    {iphoneVideoStab ? 'SMOOTH ON' : 'OFF'}
                  </button>
                </div>
              )}

              {brandMode === 'GALAXY' && captureMode !== 'VIDEO' && (
                <div className="flex items-center justify-between gap-2 px-1">
                  <button
                    onClick={() => setFastShutterEnabled((v) => !v)}
                    className={`rounded-md px-2.5 py-1 text-[11px] font-bold whitespace-nowrap cursor-pointer ${
                      fastShutterEnabled ? 'bg-[#38BDF8] text-black' : 'bg-[#1F2430] text-zinc-200'
                    }`}
                  >
                    {fastShutterEnabled ? 'FAST SHUTTER' : 'AUTO SHUTTER'}
                  </button>
                  <div className="flex items-center gap-1">
                    {FAST_SHUTTER_OPTIONS.map((opt) => {
                      const active = fastShutterEnabled && fastShutterSpeed === opt.value;
                      return (
                        <button
                          key={opt.value}
                          onClick={() => {
                            setFastShutterEnabled(true);
                            setFastShutterSpeed(opt.value);
                          }}
                          className={`rounded-md px-2 py-1 text-[11px] font-mono font-semibold cursor-pointer ${
                            active ? 'bg-[#38BDF8] text-black' : 'bg-[#1F2430] text-zinc-400'
                          }`}
                        >
                          {opt.label}
                        </button>
                      );
                    })}
                  </div>
                </div>
              )}

              {brandMode === 'GALAXY' && captureMode === 'VIDEO' && (
                <div className="flex items-center justify-between gap-3 px-1">
                  <span className="text-[11px] font-mono text-zinc-300 tabular-nums whitespace-nowrap">
                    Tilt {simulatedRollDeg >= 0 ? '+' : ''}
                    {simulatedRollDeg.toFixed(1)}°
                  </span>
                  <input
                    type="range"
                    min={-15}
                    max={15}
                    step={0.3}
                    value={simulatedRollDeg}
                    onChange={(e) => setSimulatedRollDeg(parseFloat(e.target.value))}
                    className="flex-1 accent-[#38BDF8] cursor-pointer"
                  />
                  <button
                    onClick={() => setHorizonLockEnabled((v) => !v)}
                    className={`rounded-md px-2 py-1 text-[11px] font-bold cursor-pointer ${
                      horizonLockEnabled ? 'bg-[#38BDF8] text-black' : 'bg-[#1F2430] text-zinc-400'
                    }`}
                  >
                    {horizonLockEnabled ? 'LOCKED' : 'OFF'}
                  </button>
                </div>
              )}

              {brandMode === 'OPPO' && (
                <div className="flex items-center gap-1.5 overflow-x-auto thin-scroll pb-0.5 text-[10px] font-mono">
                  <span className="text-[#FF6B00] font-bold shrink-0">ISO</span>
                  {OPPO_ISO_OPTIONS.map((iso) => (
                    <button
                      key={iso}
                      onClick={() => setOppoIso(iso)}
                      className={`rounded px-2 py-1 font-semibold shrink-0 cursor-pointer ${
                        oppoIso === iso ? 'bg-[#FF6B00] text-black' : 'bg-[#1A1D24] text-zinc-300'
                      }`}
                    >
                      {iso === 0 ? 'AUTO' : iso}
                    </button>
                  ))}
                  <span className="text-[#FF6B00] font-bold ml-1 shrink-0">S</span>
                  {OPPO_SHUTTER_OPTIONS.map((s) => (
                    <button
                      key={s}
                      onClick={() => setOppoShutter(s)}
                      className={`rounded px-2 py-1 font-semibold shrink-0 cursor-pointer ${
                        oppoShutter === s ? 'bg-[#FF6B00] text-black' : 'bg-[#1A1D24] text-zinc-300'
                      }`}
                    >
                      {s}
                    </button>
                  ))}
                  <span className="text-[#FF6B00] font-bold ml-1 shrink-0">EV</span>
                  {OPPO_EV_OPTIONS.map((ev) => (
                    <button
                      key={ev}
                      onClick={() => setOppoEv(ev)}
                      className={`rounded px-2 py-1 font-semibold shrink-0 cursor-pointer ${
                        oppoEv === ev ? 'bg-[#FF6B00] text-black' : 'bg-[#1A1D24] text-zinc-300'
                      }`}
                    >
                      {ev === 0 ? '0.0' : ev > 0 ? `+${ev.toFixed(1)}` : ev.toFixed(1)}
                    </button>
                  ))}
                </div>
              )}
            </div>

            {/* Bottom Lens Switcher & Shutter Bar */}
            <div className="bg-black px-5 pt-2.5 pb-4 flex flex-col items-center gap-3">
              <div className="flex items-center gap-1.5 rounded-full bg-[#14171F] px-2 py-1">
                {LENS_OPTIONS.map((lens) => {
                  const active = activeLensTag === lens.tag;
                  return (
                    <button
                      key={lens.tag}
                      onClick={() => setActiveLensTag(lens.tag)}
                      style={{
                        backgroundColor: active ? brandMeta.accent : 'transparent',
                        color: active ? '#000000' : '#E5E7EB',
                      }}
                      className="w-8 h-8 rounded-full text-[11px] font-mono font-bold transition-colors cursor-pointer"
                    >
                      {lens.tag}
                    </button>
                  );
                })}
              </div>

              <div className="flex items-center gap-6">
                {(['PHOTO', 'NIGHT', 'VIDEO'] as CaptureMode[]).map((mode) => {
                  const active = captureMode === mode;
                  return (
                    <button
                      key={mode}
                      onClick={() => {
                        if (!isRecording) setCaptureMode(mode);
                      }}
                      style={{ color: active ? brandMeta.accent : '#9CA3AF' }}
                      className="text-xs font-bold tracking-wider cursor-pointer"
                    >
                      {mode}
                    </button>
                  );
                })}
              </div>

              <div className="w-full flex items-center justify-between px-2">
                {/* Thumbnail Preview Button */}
                <button
                  onClick={() => {
                    if (capturedPhotos.length > 0) setShowGalleryModal(true);
                  }}
                  aria-label="Open last captured photo"
                  className="w-12 h-12 rounded-xl bg-[#1C2029] border border-white/15 overflow-hidden flex items-center justify-center cursor-pointer"
                >
                  {capturedPhotos[0] ? (
                    <img
                      src={capturedPhotos[0].url}
                      alt="Latest capture"
                      className="w-full h-full object-cover"
                    />
                  ) : (
                    <ImageIcon className="w-5 h-5 text-zinc-500" />
                  )}
                </button>

                {/* Brand-Styled Shutter Button */}
                <button
                  onClick={handleShutter}
                  disabled={isCapturing}
                  aria-label="Capture photo or toggle video"
                  style={{ borderColor: brandMode === 'IPHONE' ? '#FFFFFF' : brandMeta.accent }}
                  className="w-[70px] h-[70px] rounded-full border-[3px] flex items-center justify-center cursor-pointer disabled:opacity-60"
                >
                  {isRecording ? (
                    <span className="w-6 h-6 rounded-md bg-red-500 block" />
                  ) : (
                    <span
                      style={{
                        backgroundColor:
                          captureMode === 'VIDEO'
                            ? '#EF4444'
                            : brandMode === 'OPPO'
                              ? '#FF6B00'
                              : '#FFFFFF',
                      }}
                      className="w-14 h-14 rounded-full block transition-transform active:scale-95"
                    />
                  )}
                </button>

                {/* Switch Scene / Webcam Button */}
                <button
                  onClick={() => setUseLiveWebcam((w) => !w)}
                  title={useLiveWebcam ? 'Switch to studio scenes' : 'Use live device camera'}
                  className="w-12 h-12 rounded-full bg-[#1C2029] flex items-center justify-center text-zinc-200 hover:bg-[#262B37] transition-colors cursor-pointer"
                >
                  {useLiveWebcam ? <Camera className="w-5 h-5" /> : <RefreshCw className="w-5 h-5" />}
                </button>
              </div>
            </div>
          </div>
        </div>

        {/* Right Column: Interactive Scene Picker, Live Watermark Spec & Galaxy A30 Hardware Architecture */}
        <div className="lg:col-span-6 space-y-6">
          <div>
            <h1 className="text-2xl sm:text-3xl font-bold tracking-tight text-white">
              Tri-Flagship Native CameraX Studio for Samsung Galaxy A30
            </h1>
            <p className="mt-2 text-sm text-zinc-400 leading-relaxed">
              Test all three flagship camera interfaces, real-time filter pipelines, and custom bottom watermark stamps live on the left—or open the Source tab to inspect and export the complete Kotlin, Jetpack Compose, CameraX, and OpenGL ES 2.0 Android Studio project.
            </p>
          </div>

          {/* Studio Sample Scene / Live Webcam Switcher */}
          <div className="rounded-xl bg-[#11131A] border border-white/10 p-4 space-y-3">
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-zinc-200">Viewfinder Input Source</span>
              <button
                onClick={() => setUseLiveWebcam((v) => !v)}
                className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-xs font-semibold cursor-pointer transition-colors ${
                  useLiveWebcam
                    ? 'bg-[#FF6B00] text-black'
                    : 'bg-white/10 text-zinc-200 hover:bg-white/15'
                }`}
              >
                <Video className="w-3.5 h-3.5" />
                {useLiveWebcam ? 'Live Webcam Active' : 'Enable Live Webcam'}
              </button>
            </div>
            {webcamError && <p className="text-xs text-amber-400">{webcamError}</p>}

            <div className="grid grid-cols-3 gap-2.5">
              {SAMPLE_SCENES.map((scene) => {
                const active = !useLiveWebcam && sceneId === scene.id;
                return (
                  <button
                    key={scene.id}
                    onClick={() => {
                      setUseLiveWebcam(false);
                      setSceneId(scene.id);
                    }}
                    className={`group rounded-lg overflow-hidden border text-left transition-colors cursor-pointer ${
                      active ? 'border-[#FF6B00]' : 'border-white/10 hover:border-white/25'
                    }`}
                  >
                    <div className="aspect-[4/3] overflow-hidden bg-black">
                      <img
                        src={scene.src}
                        alt={scene.label}
                        referrerPolicy="no-referrer"
                        className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-200"
                      />
                    </div>
                    <div className="px-2.5 py-1.5 text-[11px] font-medium text-zinc-200 bg-[#151821]">
                      {scene.label}
                    </div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Live Watermark Output Preview */}
          <div className="rounded-xl bg-[#11131A] border border-white/10 p-4 space-y-3">
            <div className="flex items-center justify-between">
              <div>
                <h3 className="text-sm font-semibold text-white">Camera Watermark Frame</h3>
                <p className="text-xs text-zinc-400">
                  Persisted via Jetpack DataStore · Toggle in Settings Gear or below
                </p>
              </div>
              <button
                onClick={() => setWatermarkEnabled((w) => !w)}
                className={`rounded-md px-3 py-1.5 text-xs font-semibold cursor-pointer ${
                  watermarkEnabled ? 'bg-white text-black' : 'bg-white/10 text-zinc-300'
                }`}
              >
                {watermarkEnabled ? 'Watermark ON' : 'Watermark OFF'}
              </button>
            </div>

            {watermarkEnabled ? (
              <div className="rounded-lg overflow-hidden border border-white/10">
                {brandMode === 'IPHONE' && (
                  <div className="bg-[#FAFAFA] text-[#111111] px-4 py-3 flex items-center justify-between">
                    <div>
                      <div className="text-xs font-bold">Shot on iPhone 18 Pro Max</div>
                      <div className="text-[11px] text-[#6E6E73]">Triple-Camera System</div>
                    </div>
                    <div className="text-right font-mono text-[11px] text-[#1C1C1E] tabular-nums">
                      <div className="font-bold">
                        {activeLens.focalMm}mm · f/{iphoneAperture.toFixed(2)}
                      </div>
                      <div className="text-[10px] text-[#8E8E93]">Live Stamp Preview</div>
                    </div>
                  </div>
                )}

                {brandMode === 'GALAXY' && (
                  <div className="bg-[#0E1117] text-white px-4 py-3 flex items-center justify-between">
                    <div className="flex items-center gap-2.5">
                      <span className="w-1 h-7 bg-[#38BDF8] rounded-full block" />
                      <div>
                        <div className="text-xs font-bold">Samsung Galaxy S26 Ultra</div>
                        <div className="text-[11px] text-slate-400">200MP Pro Grade Camera</div>
                      </div>
                    </div>
                    <div className="text-right font-mono text-[11px] text-slate-200 tabular-nums">
                      <div className="font-bold">
                        {activeLens.focalMm}mm · {fastShutterEnabled ? fastShutterSpeed : '1/120s'} · ISO{' '}
                        {fastShutterEnabled ? 400 : 100}
                      </div>
                      <div className="text-[10px] text-slate-500">One UI Stamp Preview</div>
                    </div>
                  </div>
                )}

                {brandMode === 'OPPO' && (
                  <div className="bg-white text-[#111827] px-4 py-3 flex items-center justify-between">
                    <div className="flex items-center gap-2.5">
                      <span className="w-8 h-8 rounded-md bg-[#FF6B00] text-white font-bold text-sm flex items-center justify-center shrink-0">
                        H
                      </span>
                      <div>
                        <div className="text-xs font-bold">OPPO Find X10 Pro Max</div>
                        <div className="text-[11px] font-semibold text-[#FF6B00]">
                          Co-Engineered with Hasselblad
                        </div>
                      </div>
                    </div>
                    <div className="text-right font-mono text-[11px] text-zinc-800 tabular-nums">
                      <div className="font-bold">
                        {activeLens.focalMm}mm · f/1.7 · ISO {oppoIso === 0 ? 100 : oppoIso}
                      </div>
                      <div className="text-[10px] text-zinc-500">{activePreset.shortName}</div>
                    </div>
                  </div>
                )}
              </div>
            ) : (
              <div className="rounded-lg border border-dashed border-white/15 px-4 py-3 text-xs text-zinc-400">
                Clean full-resolution export active — saved photos contain zero border or text overlay.
              </div>
            )}
          </div>

          {/* Samsung Galaxy A30 Exynos 7904 Optimization Matrix */}
          <div className="rounded-xl bg-[#11131A] border border-white/10 p-4">
            <h3 className="text-sm font-semibold text-white mb-3">
              Samsung Galaxy A30 (Exynos 7904) Optimization Matrix
            </h3>
            <div className="divide-y divide-white/10 text-xs">
              <div className="py-2 flex items-center justify-between gap-4">
                <span className="text-zinc-400">Main & Ultrawide Sensors</span>
                <span className="font-mono text-zinc-200 text-right">16MP f/1.7 + 5MP 0.5x (+ wide fallback)</span>
              </div>
              <div className="py-2 flex items-center justify-between gap-4">
                <span className="text-zinc-400">Camera2 Manual Fallback</span>
                <span className="font-mono text-zinc-200 text-right">MANUAL_SENSOR probe → AE + FPS floor</span>
              </div>
              <div className="py-2 flex items-center justify-between gap-4">
                <span className="text-zinc-400">Night Mode Fusion</span>
                <span className="font-mono text-zinc-200 text-right">3-frame EV bracket · 128px strip blend</span>
              </div>
              <div className="py-2 flex items-center justify-between gap-4">
                <span className="text-zinc-400">Live Shader Pipeline</span>
                <span className="font-mono text-zinc-200 text-right">OpenGL ES 2.0 (Mali-G71 MP2)</span>
              </div>
              <div className="py-2 flex items-center justify-between gap-4">
                <span className="text-zinc-400">Storage & Video</span>
                <span className="font-mono text-zinc-200 text-right">MediaStore DCIM/TriCamPro · 1080p 30fps</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      {/* Settings Modal (Mirrors SettingsBottomSheet.kt) */}
      {showSettings && (
        <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-sm flex items-end sm:items-center justify-center p-4">
          <div className="w-full max-w-md rounded-2xl bg-[#13151B] border border-white/15 p-5 space-y-5">
            <div className="flex items-center justify-between">
              <h3 className="text-base font-bold text-white">Camera Settings</h3>
              <button
                onClick={() => setShowSettings(false)}
                className="p-1.5 rounded-lg hover:bg-white/10 text-zinc-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="flex items-center justify-between gap-4">
              <div>
                <div className="text-sm font-semibold text-white">Camera Watermark</div>
                <div className="text-xs text-zinc-400">
                  Burn {brandMeta.displayTitle} bottom frame onto saved photos.
                </div>
              </div>
              <button
                onClick={() => setWatermarkEnabled((v) => !v)}
                style={{ backgroundColor: watermarkEnabled ? brandMeta.accent : '#27272A' }}
                className={`px-3 py-1.5 rounded-lg text-xs font-bold cursor-pointer ${
                  watermarkEnabled ? 'text-black' : 'text-zinc-300'
                }`}
              >
                {watermarkEnabled ? 'ON' : 'OFF'}
              </button>
            </div>

            <div className="space-y-2">
              <div className="text-xs font-semibold text-zinc-300">Composition Grid</div>
              <div className="grid grid-cols-3 gap-2">
                {(
                  [
                    { id: 'OFF', label: 'Off' },
                    { id: 'RULE_OF_THIRDS', label: '3×3 Grid' },
                    { id: 'GOLDEN_RATIO', label: 'Golden Ratio' },
                  ] as const
                ).map((g) => {
                  const active = gridMode === g.id;
                  return (
                    <button
                      key={g.id}
                      onClick={() => setGridMode(g.id)}
                      style={{
                        backgroundColor: active ? brandMeta.accent : '#1C2029',
                        color: active ? '#000000' : '#E4E4E7',
                      }}
                      className="rounded-lg py-2 text-xs font-semibold cursor-pointer"
                    >
                      {g.label}
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="flex items-center justify-between">
              <div>
                <div className="text-sm font-semibold text-white">Shutter Sound</div>
                <div className="text-xs text-zinc-400">Play shutter feedback on capture</div>
              </div>
              <button
                onClick={() => setShutterSound((s) => !s)}
                style={{ backgroundColor: shutterSound ? brandMeta.accent : '#27272A' }}
                className={`px-3 py-1.5 rounded-lg text-xs font-bold cursor-pointer ${
                  shutterSound ? 'text-black' : 'text-zinc-300'
                }`}
              >
                {shutterSound ? 'ON' : 'OFF'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Quick Media Preview Modal (Mirrors QuickMediaPreviewDialog.kt) */}
      {showGalleryModal && capturedPhotos[0] && (
        <div className="fixed inset-0 z-50 bg-black/85 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-lg rounded-2xl bg-[#11131A] border border-white/15 p-4 space-y-4">
            <div className="flex items-center justify-between">
              <div>
                <div className="text-sm font-semibold text-white">{capturedPhotos[0].label}</div>
                <div className="text-xs text-zinc-400 tabular-nums">
                  DCIM/TriCamPro · {capturedPhotos[0].timestamp}
                </div>
              </div>
              <button
                onClick={() => setShowGalleryModal(false)}
                className="p-1.5 rounded-lg hover:bg-white/10 text-zinc-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="rounded-xl overflow-hidden bg-black max-h-[65vh] flex items-center justify-center">
              <img
                src={capturedPhotos[0].url}
                alt="Captured output"
                className="max-h-[65vh] w-auto object-contain"
              />
            </div>

            <a
              href={capturedPhotos[0].url}
              download={`TriCamPro_${brandMode.toLowerCase()}.jpg`}
              style={{ backgroundColor: brandMeta.accent }}
              className="w-full inline-flex items-center justify-center gap-2 rounded-xl py-2.5 text-xs font-bold text-black"
            >
              <Download className="w-4 h-4" />
              Download Watermarked JPEG
            </a>
          </div>
        </div>
      )}
    </section>
  );
}
