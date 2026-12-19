import { useEffect, useRef, useState } from "react";
import {
  Video,
  Radio,
  SlidersHorizontal,
  Settings,
  SwitchCamera,
  Grid3X3,
  Scan,
  Maximize,
  Minimize,
  Sun,
  Focus,
  Camera,
  Flashlight,
  WifiOff,
  X,
  Download,
  Lock,
  Unlock,
  Image as Picture,
  Monitor,
  ChevronRight,
  RefreshCw,
  Mountain,
  Flower2,
  ChartNoAxesColumn,
  Smartphone,
} from "lucide-react";
const metrics = ["Lens", "FPS", "Shutter", "Iris", "ISO", "WB", "Tint"];
const props = [
  "",
  "frameRate",
  "exposureTime",
  "",
  "iso",
  "colorTemperature",
  "",
  "focusDistance",
  "zoom",
  "exposureCompensation",
  "brightness",
  "contrast",
  "saturation",
  "sharpness",
];
const labels = [
  ...metrics,
  "Focus",
  "Zoom",
  "Exposure",
  "Brightness",
  "Contrast",
  "Saturation",
  "Sharpness",
];
const samples = ["24mm", "30", "1/60", "ƒ2.4", "100", "5600K", "0"];
const modes: Record<string, string> = {
  focusDistance: "focusMode",
  exposureTime: "exposureMode",
  iso: "exposureMode",
  colorTemperature: "whiteBalanceMode",
};
function Histogram({
  source,
}: {
  source: React.RefObject<HTMLVideoElement | HTMLImageElement | null>;
}) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const c = document.createElement("canvas");
    c.width = 160;
    c.height = 90;
    const ctx = c.getContext("2d", { willReadFrequently: true })!,
      o = ref.current!.getContext("2d")!;
    const tick = () => {
      if (!source.current || !source.current.clientWidth) return;
      try {
        ctx.drawImage(source.current, 0, 0, 160, 90);
      } catch {
        return;
      }
      const data = ctx.getImageData(0, 0, 160, 90).data;
      o.clearRect(0, 0, 320, 100);
      o.globalCompositeOperation = "screen";
      ["#ff5252", "#41ef99", "#419aff"].forEach((color, n) => {
        const a = Array(128).fill(0);
        for (let i = n; i < data.length; i += 4) a[data[i] >> 1]++;
        o.beginPath();
        o.moveTo(0, 100);
        a.forEach((v, i) =>
          o.lineTo(i * 2.51, 100 - Math.min(98, Math.sqrt(v) * 3.6)),
        );
        o.lineTo(320, 100);
        o.strokeStyle = color;
        o.lineWidth = 2;
        o.stroke();
        o.fillStyle = color + "80";
        o.fill();
      });
    };
    const t = setInterval(tick, 350);
    tick();
    return () => clearInterval(t);
  }, [source]);
  return <canvas ref={ref} width="320" height="100" />;
}
export default function App() {
  const [panel, P] = useState(""),
    [grid, G] = useState(true),
    [guides, H] = useState(true),
    [full, F] = useState(false),
    [hist, B] = useState(true),
    [live, L] = useState(false),
    [devices, D] = useState<MediaDeviceInfo[]>([]),
    [caps, C] = useState<any>({}),
    [values, V] = useState<any>({}),
    [msg, M] = useState(""),
    [elapsed, E] = useState(0),
    [rec, R] = useState(false),
    [point, A] = useState([50, 50]),
    [locked, K] = useState(false),
    [loading, Q] = useState(false);
  const video = useRef<HTMLVideoElement>(null),
    src = useRef<HTMLVideoElement | HTMLImageElement | null>(null),
    stream = useRef<MediaStream | null>(null),
    recorder = useRef<MediaRecorder | null>(null),
    timer = useRef<number>(0);
  const track = () => stream.current?.getVideoTracks()[0];
  function note(s: string) {
    M(s);
    clearTimeout(timer.current);
    timer.current = window.setTimeout(() => M(""), 4200);
  }
  useEffect(() => {
    const fn = () => F(!!document.fullscreenElement);
    document.addEventListener("fullscreenchange", fn);
    return () => {
      document.removeEventListener("fullscreenchange", fn);
      stream.current?.getTracks().forEach((t) => t.stop());
    };
  }, []);
  function stop() {
    if (rec) recorder.current?.stop();
    track()?.stop();
    stream.current = null;
    L(false);
    C({});
    V({});
    K(false);
    A([50, 50]);
  }
  async function connect(id?: string, record = false) {
    if (loading) return;
    Q(true);
    stop();
    try {
      const s = await navigator.mediaDevices.getUserMedia({
        video: {
          ...(id
            ? { deviceId: { exact: id } }
            : { facingMode: { ideal: "environment" } }),
          width: { ideal: 1920 },
          height: { ideal: 1080 },
        },
        audio: false,
      });
      stream.current = s;
      video.current!.srcObject = s;
      await video.current!.play();
      src.current = video.current;
      L(true);
      C(track()?.getCapabilities?.() || {});
      V(track()?.getSettings());
      D(
        (await navigator.mediaDevices.enumerateDevices()).filter(
          (d) => d.kind === "videoinput",
        ),
      );
      P("");
      if (record) start();
    } catch {
      stop();
      P("Camera");
      note(
        "Camera unavailable. Allow camera access in a secure browser or use Android.",
      );
    } finally {
      Q(false);
    }
  }
  async function apply(obj: any) {
    try {
      await track()!.applyConstraints({ advanced: [obj] });
      V(track()!.getSettings());
      if (
        Object.keys(obj).some(
          (k) =>
            typeof obj[k] === "string" &&
            (track()!.getSettings() as any)[k] !== obj[k],
        )
      )
        note("Camera did not accept this mode.");
    } catch {
      note("This camera rejected that setting.");
    }
  }
  function adjust(k: string, v: number) {
    apply({ ...(modes[k] ? { [modes[k]]: "manual" } : {}), [k]: v });
  }
  function start() {
    try {
      const r = new MediaRecorder(stream.current!),
        chunks: Blob[] = [];
      recorder.current = r;
      r.ondataavailable = (e) => chunks.push(e.data);
      const time = Date.now();
      const t = setInterval(() => E(Date.now() - time), 40);
      r.onstop = () => {
        clearInterval(t);
        R(false);
        E(0);
        const a = document.createElement("a");
        a.href = URL.createObjectURL(new Blob(chunks, { type: r.mimeType }));
        a.download =
          "Optic-" + time + (r.mimeType.includes("mp4") ? ".mp4" : ".webm");
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 30000);
      };
      r.start(1000);
      R(true);
    } catch {
      note("Video recording is unavailable in this browser.");
    }
  }
  const toggle = (s: string) => P(panel === s ? "" : s),
    fps = Math.round(values.frameRate || 30),
    time = [
      elapsed / 3600000,
      (elapsed / 60000) % 60,
      (elapsed / 1000) % 60,
      ((elapsed % 1000) * fps) / 1000,
    ]
      .map((n) => String(Math.floor(n)).padStart(2, "0"))
      .join(":"),
    focus = caps.focusDistance,
    manual = focus && caps.focusMode?.includes("manual"),
    auto = values.focusMode !== "manual",
    f = values.focusDistance ?? 0;
  function control(k: string, i: number) {
    const cap = caps[k],
      mode = modes[k],
      ok =
        cap && cap.max > cap.min && (!mode || caps[mode]?.includes("manual"));
    return (
      <section key={i}>
        <strong>{labels[i]}</strong>
        <span>{ok ? (values[k] ?? "Auto") : "Unavailable"}</span>
        {ok && (
          <>
            <input
              aria-label={labels[i]}
              type="range"
              min={cap.min}
              max={cap.max}
              step={cap.step || 0.01}
              value={values[k] ?? cap.min}
              disabled={locked && k === "focusDistance"}
              onChange={(e) => adjust(k, +e.target.value)}
            />
            {mode && caps[mode].includes("continuous") && (
              <button onClick={() => apply({ [mode]: "continuous" })}>
                Auto
              </button>
            )}
          </>
        )}
      </section>
    );
  }
  const metric = (m: string, i: number) => (
    <button key={m} onClick={() => toggle(i === 0 ? "Camera" : m)}>
      <small>{m}</small>
      {!live
        ? samples[i]
        : [
            devices.length
              ? "Cam " +
                (devices.findIndex((d) => d.deviceId === values.deviceId) + 1)
              : "Auto",
            fps,
            values.exposureTime
              ? "1/" + Math.round(10000 / values.exposureTime)
              : "Auto",
            "—",
            values.iso || "Auto",
            values.colorTemperature ? values.colorTemperature + "K" : "Auto",
            "—",
          ][i]}
    </button>
  );
  const button = (
    Icon: any,
    title: string,
    fn: () => void,
    active = false,
    disabled = false,
  ) => (
    <button
      key={title}
      title={title}
      aria-label={title}
      className={active ? "on" : ""}
      onClick={fn}
      disabled={disabled}
    >
      <Icon />
    </button>
  );
  return (
    <main>
      <div className="finder">
        <video muted playsInline ref={video} />
        {!live && (
          <img
            ref={(el) => {
              if (el) src.current = el;
            }}
            src="/scene.jpg"
            alt="Sample camera scene"
          />
        )}
        <div
          className="shade"
          onClick={(e) => {
            if (panel) {
              P("");
              return;
            }
            const r = e.currentTarget.getBoundingClientRect(),
              x = (e.clientX - r.x) / r.width,
              y = (e.clientY - r.y) / r.height;
            if (!live) {
              P("Camera");
              return;
            }
            if (
              !locked &&
              caps.pointsOfInterest &&
              caps.focusMode?.includes("single-shot")
            ) {
              A([100 * x, 100 * y]);
              apply({ pointsOfInterest: [{ x, y }], focusMode: "single-shot" });
            } else toggle("Focus");
          }}
        />
        {grid && <div className="gridlines" />}
        {guides && (
          <>
            <div className="corners">
              <i />
              <i />
              <i />
              <i />
            </div>
            <div
              className="target"
              style={{ left: point[0] + "%", top: point[1] + "%" }}
            >
              <i />
              <i />
              <i />
              <i />+
            </div>
          </>
        )}
        <header>
          <div>{metrics.slice(0, 4).map(metric)}</div>
          <b className={rec ? "recording" : ""}>{time}</b>
          <div>
            {metrics.slice(4).map((m, i) => metric(m, i + 4))}
            <button className="quality" onClick={() => toggle("Video")}>
              <strong>{values.height ? values.height + "p" : "1080p"}</strong>
              <em>
                {values.width
                  ? (values.width / values.height).toFixed(2)
                  : "16:9"}
              </em>
            </button>
          </div>
        </header>
        <button className="sample" onClick={() => toggle("Camera")}>
          <u className={live ? "green" : ""} />
          {loading ? "Connecting" : live ? "Camera live" : "Sample feed"}
        </button>
        <button className="android" onClick={() => toggle("Android")}>
          <Download /> Android
        </button>
        <div className="tools glass">
          {button(Grid3X3, "Grid", () => G(!grid), grid)}
          {button(Scan, "Frame guides", () => H(!guides), guides)}
          {button(
            Sun,
            "Exposure",
            () => toggle("Exposure"),
            panel === "Exposure",
          )}
          {button(ChartNoAxesColumn, "Histogram", () => B(!hist), hist)}
        </div>
        <footer>
          {hist ? (
            <button
              className="hist glass"
              title="Hide histogram"
              onClick={() => B(false)}
            >
              <small>RGB</small>
              <Histogram source={src} />
            </button>
          ) : (
            <div />
          )}
          <div className="focus glass">
            <div>
              <button onClick={() => toggle("Focus")}>
                <Focus /> Focus
              </button>
              <button
                className="af"
                onClick={() =>
                  manual && caps.focusMode.includes("continuous")
                    ? auto
                      ? adjust("focusDistance", f)
                      : apply({ focusMode: "continuous" })
                    : toggle("Focus")
                }
              >
                {live && !values.focusMode ? "—" : auto ? "AF" : "MF"}
              </button>
              <span>
                {auto
                  ? live
                    ? values.focusMode || "Unavailable"
                    : "Continuous"
                  : f.toFixed(2)}
              </span>
              {button(
                locked ? Lock : Unlock,
                "Lock focus",
                () => {
                  if (!locked) adjust("focusDistance", f);
                  K(!locked);
                },
                locked,
                !manual,
              )}
            </div>
            <div className="scale">
              <Mountain />
              <div
                className="marks"
                style={
                  {
                    "--pos": manual
                      ? (100 * (f - focus.min)) / (focus.max - focus.min) + "%"
                      : "50%",
                  } as React.CSSProperties
                }
              >
                <input
                  type="range"
                  aria-label="Focus distance"
                  disabled={!manual || locked}
                  min={focus?.min || 0}
                  max={focus?.max || 10}
                  step={focus?.step || 0.001}
                  value={f}
                  onChange={(e) => adjust("focusDistance", +e.target.value)}
                />
              </div>
              <Flower2 />
            </div>
          </div>
          <button className="network glass" onClick={() => toggle("Stream")}>
            <Radio />
            <div>
              <small>Stream</small>Offline
            </div>
            <ChevronRight />
          </button>
        </footer>
      </div>
      <aside>
        <div>
          {button(full ? Minimize : Maximize, "Fullscreen", async () => {
            try {
              full
                ? await document.exitFullscreen()
                : await document.documentElement.requestFullscreen();
            } catch {
              note("Fullscreen unavailable");
            }
          })}
          {button(SwitchCamera, "Switch camera", () =>
            live && devices.length > 1
              ? connect(
                  devices[
                    (devices.findIndex((d) => d.deviceId === values.deviceId) +
                      1) %
                      devices.length
                  ].deviceId,
                )
              : toggle("Camera"),
          )}
        </div>
        <button
          className={"rec " + (rec ? "running" : "")}
          title={rec ? "Stop and save recording" : "Record video"}
          onClick={() =>
            rec
              ? recorder.current?.stop()
              : live
                ? start()
                : connect(undefined, true)
          }
        >
          <i />
        </button>
        <div>
          {button(Camera, "Save photo", () => {
            if (!live) {
              P("Camera");
              return;
            }
            const c = document.createElement("canvas");
            c.width = values.width;
            c.height = values.height;
            c.getContext("2d")!.drawImage(video.current!, 0, 0);
            const a = document.createElement("a");
            a.download = "Optic.jpg";
            a.href = c.toDataURL("image/jpeg", 0.95);
            a.click();
          })}
          {button(
            Flashlight,
            "Torch",
            () => apply({ torch: !values.torch }),
            values.torch,
            !caps.torch,
          )}
        </div>
      </aside>
      <nav>
        {[Video, Radio, SlidersHorizontal, Settings].map((Icon, i) => {
          const s = ["Camera", "Stream", "Controls", "Settings"][i];
          return (
            <button
              key={s}
              className={(panel || "Camera") === s ? "selected" : ""}
              onClick={() => toggle(s)}
            >
              <Icon />
              {s}
            </button>
          );
        })}
      </nav>
      {panel && (
        <article>
          <h2>
            {panel}
            {button(X, "Close", () => P(""))}
          </h2>
          {panel === "Android" ? (
            <>
              <h3>
                <Smartphone />
                Optic for Android
              </h3>
              <a href="/Optic-debug.apk" download>
                <Download />
                Download debug APK
              </a>
              <a href="/Optic.zip" download>
                <Download />
                Android Studio project
              </a>
              <p>
                Android 12 or later. Open the downloaded APK on the phone and
                allow installation from your browser if prompted. Only install
                builds you trust.
              </p>
              <p>
                Grant camera access, open Settings, and create a username and a
                unique password. On trusted Wi-Fi, tap the red button to stream.
                Open Stream to copy the addresses.
              </p>
              <p>
                This development build is not device-tested. Windows pairing is
                experimental.
              </p>
              <button onClick={() => P("Stream")}>
                Connection guide <ChevronRight />
              </button>
            </>
          ) : panel === "Camera" ? (
            <>
              <p>
                {live
                  ? track()?.label
                  : "Sample still • Connect a camera to preview, photograph or record local video."}
              </p>
              <button
                className="primary"
                disabled={loading}
                onClick={() => connect()}
              >
                {live ? <RefreshCw /> : <Video />}
                {live ? "Restart" : "Connect"} camera
              </button>
              {devices.map((d) => (
                <button key={d.deviceId} onClick={() => connect(d.deviceId)}>
                  {d.label}
                </button>
              ))}
              {live && (
                <button onClick={stop}>
                  <Picture />
                  Return to sample
                </button>
              )}
              <button onClick={() => P("Android")}>
                <Smartphone />
                Get Android app
              </button>
            </>
          ) : panel === "Stream" ? (
            <>
              <h3>
                <WifiOff /> Servers offline
              </h3>
              <p>
                The browser can record locally but cannot host RTSP or ONVIF.
                Run the native Android project on your phone.
              </p>
              <button onClick={() => P("Android")}>
                <Download />
                Download Android app
              </button>
              <h3>
                <Monitor />
                Windows 11
              </h3>
              <p>
                Start streaming in Android on the same trusted Wi-Fi subnet. In
                Settings → Bluetooth & devices → Cameras, search for network
                cameras. Discovery and pairing are experimental, not verified.
              </p>
              <h3>OBS Studio</h3>
              <p>
                Add Media Source, uncheck Local File and enter the phone’s RTSP
                URL. Use OBS Virtual Camera for Discord, Zoom or Teams.
              </p>
            </>
          ) : panel === "Settings" ? (
            <>
              {[
                ["Grid", grid, () => G(!grid)],
                ["Frame guides", guides, () => H(!guides)],
                ["RGB histogram", hist, () => B(!hist)],
              ].map(([s, b, fn]) => (
                <button key={String(s)} onClick={fn as () => void}>
                  {String(s)}
                  <span>{b ? "On" : "Off"}</span>
                </button>
              ))}
              <p>
                Layout follows device orientation. Enable Auto rotate on your
                phone. The red button records silent video locally.
              </p>
              <a href="/Optic.zip" download>
                <Download />
                Android Studio project
              </a>
            </>
          ) : panel === "Video" ? (
            <>
              <p>
                {live
                  ? `${values.width} × ${values.height} • ${fps} FPS`
                  : "Connect a camera to select resolution."}
              </p>
              {live &&
                [720, 1080, 1440, 2160]
                  .filter((h) => caps.height?.max >= h)
                  .map((h) => (
                    <button
                      key={h}
                      onClick={() =>
                        apply({ width: Math.round((h * 16) / 9), height: h })
                      }
                    >
                      {h}p
                    </button>
                  ))}
              {control("frameRate", 1)}
            </>
          ) : (
            <>
              {!live && (
                <>
                  <p>
                    Sample feed. Hardware controls require a connected camera.
                  </p>
                  <button className="primary" onClick={() => connect()}>
                    Connect camera
                  </button>
                </>
              )}
              {panel === "Focus" && (
                <p>
                  Use the full lens range from far to near. If the closest
                  position is still blurry, move back or change lenses.
                  Fixed-focus cameras cannot adjust focus.
                </p>
              )}
              {props.map((k, i) =>
                i && (panel === "Controls" || labels[i] === panel)
                  ? control(k, i)
                  : null,
              )}
            </>
          )}
        </article>
      )}
      {msg && <output>{msg}</output>}
    </main>
  );
}
