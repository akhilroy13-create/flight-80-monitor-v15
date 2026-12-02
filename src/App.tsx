import { useMemo, useState } from 'react';
import {
  Check,
  Copy,
  FileCode2,
  FolderOpen,
  Lock,
  Radio,
  ShieldCheck,
  Smartphone,
  Terminal,
  Wifi,
} from 'lucide-react';

const rawAndroidFiles = import.meta.glob(
  [
    '/android/**/*.kt',
    '/android/**/*.kts',
    '/android/**/*.toml',
    '/android/**/*.xml',
    '/android/**/*.properties',
    '/android/**/*.pro',
    '/android/**/*.md',
  ],
  { query: '?raw', import: 'default', eager: true },
) as Record<string, string>;

interface FileEntry {
  path: string;
  shortName: string;
  folder: string;
  content: string;
}

const PRIORITY_FILES = [
  '/android/app/src/main/java/com/flight80/monitor/ui/camera/ConnectCameraScreen.kt',
  '/android/app/src/main/java/com/flight80/monitor/ui/camera/ConnectCameraViewModel.kt',
  '/android/app/src/main/java/com/flight80/monitor/ui/calibration/CalibrationScreen.kt',
  '/android/app/src/main/java/com/flight80/monitor/ui/dashboard/MonitoringDashboardScreen.kt',
  '/android/app/src/main/java/com/flight80/monitor/vision/MonitoringPipelineCoordinator.kt',
  '/android/app/src/main/java/com/flight80/monitor/vision/ocr/OcrModels.kt',
  '/android/app/src/main/java/com/flight80/monitor/vision/ocr/MlKitOcrEngine.kt',
  '/android/app/src/main/java/com/flight80/monitor/vision/tracking/TrackingModels.kt',
  '/android/app/src/main/java/com/flight80/monitor/vision/fluid/FluidChangeDetector.kt',
  '/android/app/src/main/java/com/flight80/monitor/calibration/CalibrationModels.kt',
  '/android/app/src/main/java/com/flight80/monitor/rtsp/RtspConfig.kt',
  '/android/app/src/main/java/com/flight80/monitor/MainActivity.kt',
  '/android/app/src/main/AndroidManifest.xml',
  '/android/app/build.gradle.kts',
  '/android/gradle/libs.versions.toml',
];

const BUILD_COMMANDS = `cd android
gradle wrapper
./gradlew testDebugUnitTest
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk`;

export default function App() {
  const files = useMemo<FileEntry[]>(() => {
    const entries = Object.entries(rawAndroidFiles).map(([fullPath, content]) => {
      const normalized = fullPath.replace(/^\/android\//, '');
      const lastSlash = normalized.lastIndexOf('/');
      return {
        path: fullPath,
        shortName: lastSlash >= 0 ? normalized.slice(lastSlash + 1) : normalized,
        folder: lastSlash >= 0 ? normalized.slice(0, lastSlash) : 'android',
        content,
      };
    });

    return entries.sort((a, b) => {
      const idxA = PRIORITY_FILES.indexOf(a.path);
      const idxB = PRIORITY_FILES.indexOf(b.path);
      if (idxA !== -1 && idxB !== -1) return idxA - idxB;
      if (idxA !== -1) return -1;
      if (idxB !== -1) return 1;
      return a.path.localeCompare(b.path);
    });
  }, []);

  const [selectedPath, setSelectedPath] = useState<string>(
    () => PRIORITY_FILES.find((p) => rawAndroidFiles[p]) ?? files[0]?.path ?? '',
  );
  const [copiedKey, setCopiedKey] = useState<string | null>(null);

  const selectedFile = files.find((f) => f.path === selectedPath) ?? files[0];

  const handleCopy = async (key: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value);
      setCopiedKey(key);
      window.setTimeout(() => setCopiedKey(null), 1800);
    } catch {
      // Clipboard API unavailable in restricted iframe
    }
  };

  return (
    <div className="min-h-screen bg-[#0B0F14] text-slate-200 antialiased">
      <header className="border-b border-slate-800/80 bg-[#0E141B]">
        <div className="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-4 px-5 py-4">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl border border-sky-500/30 bg-sky-500/10 text-sky-400">
              <Smartphone className="h-5 w-5" />
            </div>
            <div>
              <h1 className="text-lg font-semibold tracking-tight text-slate-100">
                Flight-80 Monitor
              </h1>
              <p className="text-xs text-slate-400">
                Native Android Project • Kotlin + Jetpack Compose + Media3 RTSP (API 36 / Android 16)
              </p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs">
            <span className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800/80 px-2.5 py-1.5 text-slate-300">
              <Radio className="h-3.5 w-3.5 text-sky-400" />
              media3-exoplayer-rtsp:1.11.1
            </span>
            <span className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800/80 px-2.5 py-1.5 text-slate-300">
              <Wifi className="h-3.5 w-3.5 text-emerald-400" />
              Port 554 • Substream (1) / Main (0)
            </span>
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-7xl space-y-6 px-5 py-6">
        <section className="grid gap-4 md:grid-cols-3">
          <div className="rounded-xl border border-slate-800 bg-[#131A22] p-4">
            <div className="mb-2 flex items-center gap-2 text-sm font-medium text-slate-100">
              <Wifi className="h-4 w-4 text-sky-400" />
              Imou RTSP Target
            </div>
            <p className="font-mono text-xs text-sky-300">
              /cam/realmonitor?channel=1&amp;subtype=1 (default) | subtype=0
            </p>
            <p className="mt-2 text-xs leading-relaxed text-slate-400">
              Uses Media3 <code className="text-slate-300">RtspMediaSource.Factory</code> with{' '}
              <code className="text-slate-300">setForceUseRtpTcp(true)</code> and supports switching between Substream and Main Stream without re-entering credentials.
            </p>
          </div>

          <div className="rounded-xl border border-slate-800 bg-[#131A22] p-4">
            <div className="mb-2 flex items-center gap-2 text-sm font-medium text-slate-100">
              <ShieldCheck className="h-4 w-4 text-emerald-400" />
              Credential &amp; Privacy Guardrails
            </div>
            <p className="text-xs leading-relaxed text-slate-400">
              No hardcoded credentials. Passwords are masked with <code className="text-slate-300">PasswordVisualTransformation</code>, RFC 3986 percent-encoded in memory only, never logged, and scrubbed from error strings via <code className="text-slate-300">CredentialRedactor</code>.
            </p>
          </div>

          <div className="rounded-xl border border-slate-800 bg-[#131A22] p-4">
            <div className="mb-2 flex items-center gap-2 text-sm font-medium text-slate-100">
              <Lock className="h-4 w-4 text-amber-400" />
              Native Execution Note
            </div>
            <p className="text-xs leading-relaxed text-slate-400">
              Live RTSP video runs natively on Android via <code className="text-slate-300">ExoPlayer</code> + <code className="text-slate-300">PlayerView</code>. No simulated or fake video is rendered in this web workspace; build <code className="text-slate-300">/android</code> in Android Studio or via Gradle to install on a phone.
            </p>
          </div>
        </section>

        <section className="rounded-xl border border-slate-800 bg-[#131A22] p-4">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-sm font-medium text-slate-100">
              <Terminal className="h-4 w-4 text-sky-400" />
              Build &amp; Install on a Physical Phone
            </div>
            <button
              type="button"
              onClick={() => handleCopy('commands', BUILD_COMMANDS)}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 transition hover:border-sky-500/50 hover:text-sky-300"
            >
              {copiedKey === 'commands' ? (
                <>
                  <Check className="h-3.5 w-3.5 text-emerald-400" />
                  Copied
                </>
              ) : (
                <>
                  <Copy className="h-3.5 w-3.5" />
                  Copy commands
                </>
              )}
            </button>
          </div>
          <pre className="overflow-x-auto rounded-lg border border-slate-800 bg-[#080B0F] p-3 font-mono text-xs leading-relaxed text-slate-300">
            {BUILD_COMMANDS}
          </pre>
          <p className="mt-2 text-xs text-slate-400">
            Or open the <code className="text-slate-300">android/</code> directory directly in Android Studio (SDK 36 / JDK 17) and click Run with USB or Wireless Debugging enabled.
          </p>
        </section>

        <section className="grid overflow-hidden rounded-xl border border-slate-800 bg-[#131A22] lg:grid-cols-[300px_1fr]">
          <aside className="border-b border-slate-800 bg-[#0F151C] lg:border-r lg:border-b-0">
            <div className="flex items-center gap-2 border-b border-slate-800 px-4 py-3 text-xs font-semibold tracking-wider text-slate-400 uppercase">
              <FolderOpen className="h-4 w-4 text-sky-400" />
              Android Project ({files.length} files)
            </div>
            <div className="max-h-[540px] divide-y divide-slate-800/40 overflow-y-auto p-2">
              {files.map((file) => {
                const isActive = file.path === selectedFile?.path;
                return (
                  <button
                    key={file.path}
                    type="button"
                    onClick={() => setSelectedPath(file.path)}
                    className={`flex w-full flex-col rounded-lg px-3 py-2 text-left transition ${
                      isActive
                        ? 'bg-sky-500/15 text-sky-300'
                        : 'text-slate-300 hover:bg-slate-800/60'
                    }`}
                  >
                    <span className="flex items-center gap-2 text-xs font-medium">
                      <FileCode2 className="h-3.5 w-3.5 shrink-0 opacity-80" />
                      <span className="truncate">{file.shortName}</span>
                    </span>
                    <span className="mt-0.5 truncate pl-5 font-mono text-[11px] text-slate-500">
                      {file.folder}
                    </span>
                  </button>
                );
              })}
            </div>
          </aside>

          <div className="flex min-w-0 flex-col bg-[#080B0F]">
            <div className="flex items-center justify-between gap-3 border-b border-slate-800 bg-[#131A22] px-4 py-2.5">
              <span className="truncate font-mono text-xs text-slate-300">
                {selectedFile?.path.replace(/^\//, '')}
              </span>
              {selectedFile && (
                <button
                  type="button"
                  onClick={() => handleCopy(selectedFile.path, selectedFile.content)}
                  className="inline-flex shrink-0 items-center gap-1.5 rounded-md border border-slate-700 bg-slate-800 px-2.5 py-1 text-xs text-slate-200 transition hover:border-sky-500/50 hover:text-sky-300"
                >
                  {copiedKey === selectedFile.path ? (
                    <>
                      <Check className="h-3.5 w-3.5 text-emerald-400" />
                      Copied
                    </>
                  ) : (
                    <>
                      <Copy className="h-3.5 w-3.5" />
                      Copy file
                    </>
                  )}
                </button>
              )}
            </div>
            <pre className="max-h-[540px] flex-1 overflow-auto p-4 font-mono text-xs leading-relaxed text-slate-200">
              {selectedFile?.content ?? 'No Android source files found.'}
            </pre>
          </div>
        </section>
      </main>
    </div>
  );
}
