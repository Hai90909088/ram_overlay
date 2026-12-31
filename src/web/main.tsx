import React, { useState } from 'react';
import ReactDOM from 'react-dom/client';
import { Shield, Cpu, Terminal, Zap, Download, Smartphone, CheckCircle, Code, RefreshCw, Layers, Lock, Settings } from 'lucide-react';
import './index.css';

function App() {
  const [activeTab, setActiveTab] = useState<'overview' | 'features' | 'architecture' | 'module'>('overview');
  const [copied, setCopied] = useState(false);

  const handleCopy = (text: string) => {
    navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  return (
    <div className="min-h-screen bg-[#0B101B] text-[#F3F4F6] font-sans">
      {/* Header */}
      <header className="border-b border-[#1E293B] bg-[#0F172A]/80 backdrop-blur sticky top-0 z-50">
        <div className="max-w-7xl mx-auto px-4 py-4 flex items-center justify-between">
          <div className="flex items-center space-x-3">
            <div className="w-10 h-10 rounded-xl bg-gradient-to-br from-[#00E5FF] to-[#0099FF] flex items-center justify-center shadow-lg shadow-[#00E5FF]/20">
              <Cpu className="w-6 h-6 text-[#0B101B]" />
            </div>
            <div>
              <h1 className="text-xl font-bold tracking-tight bg-gradient-to-r from-[#00E5FF] to-[#A5F3FC] bg-clip-text text-transparent">
                RamDaemon Overlay
              </h1>
              <p className="text-xs text-slate-400">Advanced Memory Editor & Native C Daemon Workbench</p>
            </div>
          </div>
          <div className="flex items-center space-x-3">
            <a
              href="https://github.com/Hai90909088/ram_overlay"
              target="_blank"
              rel="noreferrer"
              className="px-3.5 py-1.5 rounded-lg bg-[#1E293B] hover:bg-[#334155] text-xs font-medium text-slate-200 transition flex items-center space-x-1.5 border border-slate-700"
            >
              <Code className="w-4 h-4 text-[#00E5FF]" />
              <span>GitHub Repository</span>
            </a>
            <a
              href="#download"
              className="px-4 py-1.5 rounded-lg bg-gradient-to-r from-[#00E5FF] to-[#0099FF] text-[#0B101B] text-xs font-bold shadow-lg shadow-[#00E5FF]/25 hover:opacity-95 transition flex items-center space-x-1.5"
            >
              <Download className="w-4 h-4" />
              <span>Download APK / Module</span>
            </a>
          </div>
        </div>
      </header>

      {/* Main Content */}
      <main className="max-w-7xl mx-auto px-4 py-8">
        {/* Hero Section */}
        <div className="relative rounded-2xl bg-gradient-to-b from-[#1E293B]/60 to-[#0F172A]/80 border border-slate-800 p-8 md:p-12 mb-8 overflow-hidden shadow-2xl">
          <div className="absolute top-0 right-0 w-96 h-96 bg-[#00E5FF]/5 rounded-full blur-3xl pointer-events-none"></div>
          <div className="relative z-10 max-w-2xl">
            <div className="inline-flex items-center space-x-2 px-3 py-1 rounded-full bg-[#00E5FF]/10 border border-[#00E5FF]/30 text-[#00E5FF] text-xs font-semibold mb-4">
              <Zap className="w-3.5 h-3.5" />
              <span>v2.0.0 Android Native Engine & Floating Overlay</span>
            </div>
            <h2 className="text-3xl md:text-5xl font-extrabold tracking-tight text-white mb-4">
              High-Performance Memory Inspection & Speedhack Workbench
            </h2>
            <p className="text-slate-300 text-sm md:text-base leading-relaxed mb-6">
              RamDaemon Overlay provides robust memory scanning, address freezing, speed control, and robust persistent state recovery. Built with a high-speed C daemon backend and modern Android Floating Overlay UI.
            </p>
            <div className="flex flex-wrap gap-4">
              <div className="flex items-center space-x-2 text-xs text-slate-300 bg-[#0B101B]/80 px-3 py-2 rounded-lg border border-slate-800">
                <CheckCircle className="w-4 h-4 text-emerald-400" />
                <span>Persistent Freeze Storage Fixed</span>
              </div>
              <div className="flex items-center space-x-2 text-xs text-slate-300 bg-[#0B101B]/80 px-3 py-2 rounded-lg border border-slate-800">
                <CheckCircle className="w-4 h-4 text-emerald-400" />
                <span>Abstract Unix Socket & Mailbox IPC</span>
              </div>
              <div className="flex items-center space-x-2 text-xs text-slate-300 bg-[#0B101B]/80 px-3 py-2 rounded-lg border border-slate-800">
                <CheckCircle className="w-4 h-4 text-emerald-400" />
                <span>ARM64 Native C Core</span>
              </div>
            </div>
          </div>
        </div>

        {/* Tabs */}
        <div className="flex space-x-2 border-b border-slate-800 mb-8 overflow-x-auto pb-2">
          {[
            { id: 'overview', label: 'Overview & Fixes', icon: Shield },
            { id: 'features', label: 'Key Features', icon: Layers },
            { id: 'architecture', label: 'C Daemon Architecture', icon: Terminal },
            { id: 'module', label: 'APatch KPM (hmkpm.kpm)', icon: Smartphone }
          ].map(tab => {
            const Icon = tab.icon;
            const isActive = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                onClick={() => setActiveTab(tab.id as any)}
                className={`px-4 py-2.5 rounded-xl text-xs font-semibold flex items-center space-x-2 transition shrink-0 ${
                  isActive
                    ? 'bg-[#00E5FF]/15 text-[#00E5FF] border border-[#00E5FF]/30 shadow-lg shadow-[#00E5FF]/10'
                    : 'text-slate-400 hover:text-slate-200 hover:bg-slate-900'
                }`}
              >
                <Icon className="w-4 h-4" />
                <span>{tab.label}</span>
              </button>
            );
          })}
        </div>

        {/* Tab Content */}
        {activeTab === 'overview' && (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
            <div className="bg-[#0F172A]/80 border border-slate-800 rounded-2xl p-6">
              <div className="w-10 h-10 rounded-xl bg-emerald-500/10 border border-emerald-500/30 flex items-center justify-center text-emerald-400 mb-4">
                <CheckCircle className="w-5 h-5" />
              </div>
              <h3 className="text-lg font-bold text-white mb-2">Fixed: Saved Freezes & Edited Values Disappearing</h3>
              <p className="text-slate-300 text-sm leading-relaxed mb-4">
                Previously, when users found matching memory addresses and edited or froze them, restarting the game or process reconnection caused the daemon session and candidate list to reset, losing all saved items because package persistence in <code className="text-[#00E5FF] bg-slate-900 px-1.5 py-0.5 rounded text-xs">SavedFreezeStore</code> was stubbed out.
              </p>
              <ul className="space-y-2 text-xs text-slate-400">
                <li className="flex items-center space-x-2">
                  <span className="w-1.5 h-1.5 rounded-full bg-[#00E5FF]"></span>
                  <span>Implemented robust SharedPreferences & JSON persistence per package name.</span>
                </li>
                <li className="flex items-center space-x-2">
                  <span className="w-1.5 h-1.5 rounded-full bg-[#00E5FF]"></span>
                  <span>Automatic background re-addition of frozen addresses on daemon reconnection.</span>
                </li>
                <li className="flex items-center space-x-2">
                  <span className="w-1.5 h-1.5 rounded-full bg-[#00E5FF]"></span>
                  <span>Preserved editor list across process lifecycle changes.</span>
                </li>
              </ul>
            </div>

            <div className="bg-[#0F172A]/80 border border-slate-800 rounded-2xl p-6">
              <div className="w-10 h-10 rounded-xl bg-[#00E5FF]/10 border border-[#00E5FF]/30 flex items-center justify-center text-[#00E5FF] mb-4">
                <Zap className="w-5 h-5" />
              </div>
              <h3 className="text-lg font-bold text-white mb-2">High-Speed Native C IPC</h3>
              <p className="text-slate-300 text-sm leading-relaxed mb-4">
                The companion native daemon (<code className="text-[#00E5FF] bg-slate-900 px-1.5 py-0.5 rounded text-xs">sys_sync</code>) communicates via Linux Abstract Unix Sockets and fallback filesystem mailboxes, executing lightning-fast multithreaded PVM (Process Virtual Memory) scans.
              </p>
              <div className="bg-[#0B101B] border border-slate-800 rounded-xl p-3 font-mono text-xs text-slate-300 overflow-x-auto">
                <div className="text-slate-500"># Start daemon & check status</div>
                <div>sys_sync daemon_start {`{pid}`}</div>
                <div className="text-emerald-400 mt-1">Status: ACTIVE (Abstract Socket IPC)</div>
              </div>
            </div>
          </div>
        )}

        {activeTab === 'features' && (
          <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
            {[
              {
                title: 'Memory Scanning',
                desc: 'Precise multi-type scans (I8, U8, I16, U16, I32, U32, I64, U64, Float32, Float64, Obscured). Fast unknown & exact value filters.',
                icon: SearchIcon
              },
              {
                title: 'Value Freezing',
                desc: 'Background 50ms interval loop re-writing frozen memory addresses to prevent games from resetting values.',
                icon: Lock
              },
              {
                title: 'Speedhack Control',
                desc: 'Real-time clock acceleration and hook library injection (<code className="text-[#00E5FF]">libtime_sync.so</code>) for game speed modification.',
                icon: Settings
              }
            ].map((feat, idx) => {
              const Icon = feat.icon;
              return (
                <div key={idx} className="bg-[#0F172A]/80 border border-slate-800 rounded-2xl p-6">
                  <div className="w-10 h-10 rounded-xl bg-[#00E5FF]/10 border border-[#00E5FF]/30 flex items-center justify-center text-[#00E5FF] mb-4">
                    <Icon className="w-5 h-5" />
                  </div>
                  <h4 className="text-base font-bold text-white mb-2">{feat.title}</h4>
                  <p className="text-slate-300 text-xs leading-relaxed" dangerouslySetInnerHTML={{ __html: feat.desc }}></p>
                </div>
              );
            })}
          </div>
        )}

        {activeTab === 'architecture' && (
          <div className="bg-[#0F172A]/80 border border-slate-800 rounded-2xl p-6">
            <h3 className="text-lg font-bold text-white mb-4">Native C Source Modules</h3>
            <div className="grid grid-cols-2 md:grid-cols-4 gap-3">
              {[
                'daemon.c / .h', 'scanner.c / .h', 'freeze.c / .h', 'mem_pvm.c / .h',
                'speed_ctrl.c / .h', 'ptrace_inject.c', 'proc_maps.c', 'watch.c'
              ].map((mod, i) => (
                <div key={i} className="bg-[#0B101B] border border-slate-800 rounded-xl p-3 text-xs font-mono text-[#00E5FF]">
                  {mod}
                </div>
              ))}
            </div>
          </div>
        )}

        {activeTab === 'module' && (
          <div className="bg-[#0F172A]/80 border border-slate-800 rounded-2xl p-6">
            <h3 className="text-lg font-bold text-white mb-2">KernelPatch Module (hmkpm.kpm)</h3>
            <p className="text-slate-300 text-sm mb-4">
              The project builds <code className="text-[#00E5FF] bg-slate-900 px-1.5 py-0.5 rounded text-xs">hmkpm.kpm</code> from HuntMemory-KPM alongside the self-contained APK (which bundles <code className="text-[#00E5FF]">libsys_sync.so</code> and <code className="text-[#00E5FF]">libtime_sync.so</code>).
            </p>
            <div className="flex items-center space-x-4">
              <a
                href="/hmkpm.kpm"
                download
                className="px-4 py-2 rounded-xl bg-[#00E5FF] text-[#0B101B] text-xs font-bold hover:bg-[#A5F3FC] transition flex items-center space-x-2"
              >
                <Download className="w-4 h-4" />
                <span>Download hmkpm.kpm</span>
              </a>
              <span className="text-xs text-slate-400">Load directly in APatch &gt; KPM tab without rebooting.</span>
            </div>
          </div>
        )}
      </main>

      {/* Footer */}
      <footer className="border-t border-[#1E293B] mt-16 py-8 text-center text-xs text-slate-500">
        RamDaemon Overlay &bull; Built with C Native Core & Android Floating Overlay
      </footer>
    </div>
  );
}

function SearchIcon(props: any) {
  return <Terminal {...props} />;
}

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>
);
