import React, { useState } from 'react';
import { Cpu, Zap, Shield, Layers } from 'lucide-react';
import { createInitialApps } from './engine/ramDaemonEngine';

const SPEED_PRESETS = [0.1, 1, 3, 5, 10, 50, 500] as const;

export default function App() {
  const [apps] = useState(() => createInitialApps());
  const [selectedPid, setSelectedPid] = useState<number>(apps[0]?.pid ?? 0);
  const [speedRate, setSpeedRate] = useState<number>(1);
  const [kpmActive, setKpmActive] = useState<boolean>(true);

  const selectedApp = apps.find((a) => a.pid === selectedPid) ?? apps[0];

  return (
    <div className="min-h-screen bg-[#0b101b] text-slate-100 p-6">
      <div className="max-w-4xl mx-auto space-y-6">
        <header className="flex items-center justify-between border border-slate-800 bg-[#101828] rounded-xl p-4">
          <div className="flex items-center gap-3">
            <div className="w-10 h-10 rounded-lg bg-cyan-500/15 border border-cyan-400/40 flex items-center justify-center">
              <Cpu className="w-5 h-5 text-cyan-400" />
            </div>
            <div>
              <h1 className="text-lg font-bold tracking-tight">RamDaemon Overlay</h1>
              <p className="text-xs text-slate-400">
                Native Android C Memory Engine &amp; Floating Overlay (v2.8)
              </p>
            </div>
          </div>
          <span className="text-xs font-mono px-2.5 py-1 rounded bg-emerald-500/15 text-emerald-300 border border-emerald-500/30">
            {speedRate}x
          </span>
        </header>

        <section className="grid gap-4 md:grid-cols-2">
          <div className="border border-slate-800 bg-[#101828] rounded-xl p-4 space-y-3">
            <div className="flex items-center gap-2 text-sm font-semibold text-cyan-300">
              <Layers className="w-4 h-4" />
              <span>Target Process</span>
            </div>
            <div className="space-y-2">
              {apps.map((app) => (
                <button
                  key={app.pid}
                  type="button"
                  onClick={() => setSelectedPid(app.pid)}
                  className={`w-full text-left p-2.5 rounded-lg border text-xs transition ${
                    selectedApp?.pid === app.pid
                      ? 'border-cyan-400/70 bg-cyan-500/10'
                      : 'border-slate-800 bg-[#0d1422] hover:border-slate-700'
                  }`}
                >
                  <div className="font-semibold text-slate-100">{app.appName}</div>
                  <div className="font-mono text-slate-400">
                    {app.packageName} · PID {app.pid}
                  </div>
                </button>
              ))}
            </div>
          </div>

          <div className="space-y-4">
            <div className="border border-slate-800 bg-[#101828] rounded-xl p-4 space-y-3">
              <div className="flex items-center gap-2 text-sm font-semibold text-amber-300">
                <Zap className="w-4 h-4" />
                <span>Speed Presets</span>
              </div>
              <div className="grid grid-cols-4 gap-2">
                {SPEED_PRESETS.map((rate) => (
                  <button
                    key={rate}
                    type="button"
                    onClick={() => setSpeedRate(rate)}
                    className={`py-2 rounded-lg font-mono text-xs font-bold border transition ${
                      speedRate === rate
                        ? rate >= 100
                          ? 'bg-red-600 border-yellow-300 text-white'
                          : 'bg-cyan-400 border-cyan-200 text-slate-950'
                        : 'bg-[#0d1422] border-slate-700 text-slate-200 hover:border-slate-500'
                    }`}
                  >
                    {rate}x
                  </button>
                ))}
              </div>
            </div>

            <div className="border border-emerald-500/30 bg-[#101828] rounded-xl p-4 space-y-3">
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-2 text-sm font-semibold text-emerald-400">
                  <Shield className="w-4 h-4" />
                  <span>APatch Kernel Bridge (KPM)</span>
                </div>
                <button
                  type="button"
                  onClick={() => setKpmActive(!kpmActive)}
                  className={`text-[10px] font-mono px-2 py-0.5 rounded border transition cursor-pointer ${
                    kpmActive
                      ? 'bg-emerald-500/20 text-emerald-300 border-emerald-500/40 hover:bg-emerald-500/30'
                      : 'bg-amber-500/20 text-amber-300 border-amber-500/40 hover:bg-amber-500/30'
                  }`}
                >
                  {kpmActive ? '● KPM Active (Kernel)' : '○ PVM Fallback (User)'}
                </button>
              </div>
              <p className="text-xs text-slate-300 leading-relaxed">
                {kpmActive ? (
                  <>Kernel mode active via <code className="text-emerald-300">ramdaemon_kpm.kpm</code> (<code className="text-slate-200">prctl 0x52444B50</code>). Zero overhead, direct <code className="text-slate-200">access_remote_vm</code>.</>
                ) : (
                  <>Running in user-space fallback mode via <code className="text-amber-300">process_vm_readv</code>. Install KPM for kernel speed.</>
                )}
              </p>
              <div className="flex items-center justify-between text-xs pt-1 font-mono text-slate-400 border-t border-slate-800">
                <span>Status: {kpmActive ? 'Connected [0ms]' : 'Fallback Mode'}</span>
                <span className="text-cyan-300">{kpmActive ? 'Kernel Space' : 'User Space'}</span>
              </div>
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
