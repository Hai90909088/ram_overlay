export type ValueType =
  | 'i8'
  | 'i16'
  | 'i32'
  | 'i64'
  | 'f32'
  | 'f64'
  | 'FLOAT16'
  | 'BIGDOUBLE'
  | 'OBSCURED_INT'
  | 'OBSCURED_FLOAT';

export type ScanOp = '=' | '!=' | '==' | '>' | '<' | '?';

export type MemoryRegionId =
  | 'anon'
  | 'cpp_alloc'
  | 'cpp_bss'
  | 'cpp_data'
  | 'java_heap'
  | 'stack'
  | 'ashmem'
  | 'native_libs'
  | 'files';

export interface MemoryRegionInfo {
  id: MemoryRegionId;
  bit: number;
  label: string;
  sizeBytes: number;
  startAddr: string;
  endAddr: string;
  perms: string;
  path: string;
}

export interface MemoryCell {
  addr: string;
  region: MemoryRegionId;
  type: ValueType;
  value: number;
  label: string;
  aobHex?: string;
}

export interface SimulatedApp {
  packageName: string;
  appName: string;
  pid: number;
  isSystem: boolean;
  badgeColor: string;
  shortCode: string;
  speedAddr: string;
  regions: MemoryRegionInfo[];
  memory: MemoryCell[];
}

export interface ScanCandidate {
  addr: string;
  type: ValueType;
  lastValue: number;
  currentValue: number;
  region: MemoryRegionId;
  label: string;
}

export interface FreezeEntry {
  addr: string;
  type: ValueType;
  value: number;
  enabled: boolean;
  label: string;
}

export const ALL_VALUE_TYPES: { id: ValueType; label: string; bytes: number }[] = [
  { id: 'i32', label: 'INT (i32)', bytes: 4 },
  { id: 'f32', label: 'FLOAT (f32)', bytes: 4 },
  { id: 'f64', label: 'DOUBLE (f64)', bytes: 8 },
  { id: 'i64', label: 'QWORD (i64)', bytes: 8 },
  { id: 'i16', label: 'WORD (i16)', bytes: 2 },
  { id: 'i8', label: 'BYTE (i8)', bytes: 1 },
  { id: 'FLOAT16', label: 'FLOAT16', bytes: 2 },
  { id: 'BIGDOUBLE', label: 'BIGDOUBLE', bytes: 8 },
  { id: 'OBSCURED_INT', label: 'OBSCURED_INT', bytes: 8 },
  { id: 'OBSCURED_FLOAT', label: 'OBSCURED_FLOAT', bytes: 8 },
];

export const SPEED_STEPS = [0.1, 0.5, 1, 1.5, 2, 3, 4, 5] as const;

export const REGION_DEFS: { id: MemoryRegionId; bit: number; label: string }[] = [
  { id: 'anon', bit: 1 << 0, label: 'Anonymous (A)' },
  { id: 'cpp_alloc', bit: 1 << 1, label: 'C++ Alloc (Ca)' },
  { id: 'cpp_bss', bit: 1 << 2, label: 'C++ .bss (Cb)' },
  { id: 'cpp_data', bit: 1 << 3, label: 'C++ .data (Cd)' },
  { id: 'java_heap', bit: 1 << 4, label: 'Java Heap (Jh)' },
  { id: 'stack', bit: 1 << 5, label: 'Stack (S)' },
  { id: 'ashmem', bit: 1 << 6, label: 'Ashmem (As)' },
  { id: 'native_libs', bit: 1 << 7, label: 'Native Libs (Xa)' },
  { id: 'files', bit: 1 << 8, label: 'Mapped Files (O)' },
];

export const DEFAULT_REGION_MASK =
  (1 << 0) | (1 << 1) | (1 << 2) | (1 << 3) | (1 << 4);

export const BUILTIN_SIG_PRESET = {
  name: '@sigs/fflpattern.txt',
  pattern: '3F 80 00 00 ?? ?? 00 00 42 C8 00 00',
  description: 'Preset AOB signature loaded from internal assets/sigs/fflpattern.txt',
};

export function generateAuthToken(): string {
  const chars = '0123456789abcdef';
  let out = '';
  for (let i = 0; i < 32; i++) {
    out += chars[Math.floor(Math.random() * chars.length)];
  }
  return out;
}

export function createInitialApps(): SimulatedApp[] {
  return [
    {
      packageName: 'com.dts.freefireth',
      appName: 'Sandbox Arena Shooter',
      pid: 18420,
      isSystem: false,
      badgeColor: '#00E5FF',
      shortCode: 'SA',
      speedAddr: '0x72a4108010',
      regions: [
        { id: 'anon', bit: 1 << 0, label: 'Anonymous (A)', sizeBytes: 148 * 1024 * 1024, startAddr: '0x72a4000000', endAddr: '0x72ad400000', perms: 'rw-p', path: '[anon:libc_malloc]' },
        { id: 'cpp_alloc', bit: 1 << 1, label: 'C++ Alloc (Ca)', sizeBytes: 64 * 1024 * 1024, startAddr: '0x7310000000', endAddr: '0x7314000000', perms: 'rw-p', path: '[anon:scudo:primary]' },
        { id: 'cpp_bss', bit: 1 << 2, label: 'C++ .bss (Cb)', sizeBytes: 12 * 1024 * 1024, startAddr: '0x7408200000', endAddr: '0x7408e00000', perms: 'rw-p', path: '[anon:.bss]' },
        { id: 'cpp_data', bit: 1 << 3, label: 'C++ .data (Cd)', sizeBytes: 8 * 1024 * 1024, startAddr: '0x7407a00000', endAddr: '0x7408200000', perms: 'rw-p', path: '/data/app/libil2cpp.so' },
        { id: 'java_heap', bit: 1 << 4, label: 'Java Heap (Jh)', sizeBytes: 42 * 1024 * 1024, startAddr: '0x12c00000', endAddr: '0x15600000', perms: 'rw-p', path: '[anon:dalvik-main space]' },
        { id: 'stack', bit: 1 << 5, label: 'Stack (S)', sizeBytes: 8 * 1024 * 1024, startAddr: '0x7fe2100000', endAddr: '0x7fe2900000', perms: 'rw-p', path: '[stack]' },
        { id: 'ashmem', bit: 1 << 6, label: 'Ashmem (As)', sizeBytes: 16 * 1024 * 1024, startAddr: '0x7100000000', endAddr: '0x7101000000', perms: 'rw-s', path: '/dev/ashmem' },
        { id: 'native_libs', bit: 1 << 7, label: 'Native Libs (Xa)', sizeBytes: 94 * 1024 * 1024, startAddr: '0x7401000000', endAddr: '0x7406e00000', perms: 'r-xp', path: '/data/app/libil2cpp.so' },
        { id: 'files', bit: 1 << 8, label: 'Mapped Files (O)', sizeBytes: 22 * 1024 * 1024, startAddr: '0x7050000000', endAddr: '0x7051600000', perms: 'r--p', path: '/data/app/base.apk' },
      ],
      memory: [
        { addr: '0x72a4108010', region: 'anon', type: 'f32', value: 1.0, label: 'TimeScale / Speed', aobHex: '3F 80 00 00 00 00 00 00 42 C8 00 00' },
        { addr: '0x72a4108024', region: 'anon', type: 'i32', value: 200, label: 'Player HP' },
        { addr: '0x72a4108028', region: 'anon', type: 'i32', value: 200, label: 'Player Max HP' },
        { addr: '0x72a4108030', region: 'anon', type: 'i32', value: 30, label: 'Primary Ammo' },
        { addr: '0x72a4108038', region: 'anon', type: 'i32', value: 1250, label: 'Coins' },
        { addr: '0x72a4108044', region: 'anon', type: 'OBSCURED_INT', value: 500, label: 'Obscured Diamonds' },
        { addr: '0x731004a110', region: 'cpp_alloc', type: 'f32', value: 100.0, label: 'Shield Energy', aobHex: '3F 80 00 00 1A 02 00 00 42 C8 00 00' },
        { addr: '0x731004a118', region: 'cpp_alloc', type: 'f32', value: 5.5, label: 'Move Speed' },
        { addr: '0x7408212008', region: 'cpp_bss', type: 'i32', value: 30, label: 'HUD Ammo Mirror' },
        { addr: '0x7407a04100', region: 'cpp_data', type: 'f64', value: 1.0, label: 'Physics Tick Rate' },
        { addr: '0x12c84020', region: 'java_heap', type: 'i32', value: 1250, label: 'UI Gold Display' },
      ],
    },
    {
      packageName: 'com.demo.rpgquest',
      appName: 'Chrono RPG Sandbox',
      pid: 21904,
      isSystem: false,
      badgeColor: '#10B981',
      shortCode: 'CR',
      speedAddr: '0x75b2001000',
      regions: [
        { id: 'anon', bit: 1 << 0, label: 'Anonymous (A)', sizeBytes: 96 * 1024 * 1024, startAddr: '0x75b2000000', endAddr: '0x75b8000000', perms: 'rw-p', path: '[anon:libc_malloc]' },
        { id: 'cpp_alloc', bit: 1 << 1, label: 'C++ Alloc (Ca)', sizeBytes: 48 * 1024 * 1024, startAddr: '0x7600000000', endAddr: '0x7603000000', perms: 'rw-p', path: '[anon:scudo:primary]' },
        { id: 'cpp_bss', bit: 1 << 2, label: 'C++ .bss (Cb)', sizeBytes: 6 * 1024 * 1024, startAddr: '0x7650000000', endAddr: '0x7650600000', perms: 'rw-p', path: '[anon:.bss]' },
        { id: 'cpp_data', bit: 1 << 3, label: 'C++ .data (Cd)', sizeBytes: 4 * 1024 * 1024, startAddr: '0x764fc00000', endAddr: '0x7650000000', perms: 'rw-p', path: '/data/app/libgame.so' },
        { id: 'java_heap', bit: 1 << 4, label: 'Java Heap (Jh)', sizeBytes: 32 * 1024 * 1024, startAddr: '0x13000000', endAddr: '0x15000000', perms: 'rw-p', path: '[anon:dalvik-main space]' },
        { id: 'stack', bit: 1 << 5, label: 'Stack (S)', sizeBytes: 4 * 1024 * 1024, startAddr: '0x7fe1000000', endAddr: '0x7fe1400000', perms: 'rw-p', path: '[stack]' },
        { id: 'ashmem', bit: 1 << 6, label: 'Ashmem (As)', sizeBytes: 8 * 1024 * 1024, startAddr: '0x7150000000', endAddr: '0x7150800000', perms: 'rw-s', path: '/dev/ashmem' },
        { id: 'native_libs', bit: 1 << 7, label: 'Native Libs (Xa)', sizeBytes: 58 * 1024 * 1024, startAddr: '0x764c000000', endAddr: '0x764fa00000', perms: 'r-xp', path: '/data/app/libgame.so' },
        { id: 'files', bit: 1 << 8, label: 'Mapped Files (O)', sizeBytes: 14 * 1024 * 1024, startAddr: '0x7060000000', endAddr: '0x7060e00000', perms: 'r--p', path: '/data/app/assets.pak' },
      ],
      memory: [
        { addr: '0x75b2001000', region: 'anon', type: 'f32', value: 1.0, label: 'Game Speed', aobHex: '3F 80 00 00 04 00 00 00 42 C8 00 00' },
        { addr: '0x75b2001020', region: 'anon', type: 'i32', value: 850, label: 'Hero HP' },
        { addr: '0x75b2001024', region: 'anon', type: 'i32', value: 320, label: 'Hero MP' },
        { addr: '0x75b2001030', region: 'anon', type: 'i32', value: 9400, label: 'Gold Pouch' },
        { addr: '0x7600011200', region: 'cpp_alloc', type: 'OBSCURED_FLOAT', value: 45.5, label: 'Attack Power (Obscured)' },
        { addr: '0x7650002400', region: 'cpp_bss', type: 'i64', value: 120500, label: 'Total XP' },
      ],
    },
    {
      packageName: 'com.demo.speedracer',
      appName: 'Nitro Drift Lab',
      pid: 24112,
      isSystem: false,
      badgeColor: '#F59E0B',
      shortCode: 'ND',
      speedAddr: '0x78a1004000',
      regions: [
        { id: 'anon', bit: 1 << 0, label: 'Anonymous (A)', sizeBytes: 112 * 1024 * 1024, startAddr: '0x78a1000000', endAddr: '0x78a8000000', perms: 'rw-p', path: '[anon:libc_malloc]' },
        { id: 'cpp_alloc', bit: 1 << 1, label: 'C++ Alloc (Ca)', sizeBytes: 52 * 1024 * 1024, startAddr: '0x78b0000000', endAddr: '0x78b3400000', perms: 'rw-p', path: '[anon:scudo:primary]' },
        { id: 'cpp_bss', bit: 1 << 2, label: 'C++ .bss (Cb)', sizeBytes: 9 * 1024 * 1024, startAddr: '0x78c0000000', endAddr: '0x78c0900000', perms: 'rw-p', path: '[anon:.bss]' },
        { id: 'cpp_data', bit: 1 << 3, label: 'C++ .data (Cd)', sizeBytes: 5 * 1024 * 1024, startAddr: '0x78bfb00000', endAddr: '0x78c0000000', perms: 'rw-p', path: '/data/app/libunity.so' },
        { id: 'java_heap', bit: 1 << 4, label: 'Java Heap (Jh)', sizeBytes: 24 * 1024 * 1024, startAddr: '0x14000000', endAddr: '0x15800000', perms: 'rw-p', path: '[anon:dalvik-main space]' },
        { id: 'stack', bit: 1 << 5, label: 'Stack (S)', sizeBytes: 4 * 1024 * 1024, startAddr: '0x7fe3000000', endAddr: '0x7fe3400000', perms: 'rw-p', path: '[stack]' },
        { id: 'ashmem', bit: 1 << 6, label: 'Ashmem (As)', sizeBytes: 12 * 1024 * 1024, startAddr: '0x7160000000', endAddr: '0x7160c00000', perms: 'rw-s', path: '/dev/ashmem' },
        { id: 'native_libs', bit: 1 << 7, label: 'Native Libs (Xa)', sizeBytes: 76 * 1024 * 1024, startAddr: '0x78ba000000', endAddr: '0x78bec00000', perms: 'r-xp', path: '/data/app/libunity.so' },
        { id: 'files', bit: 1 << 8, label: 'Mapped Files (O)', sizeBytes: 18 * 1024 * 1024, startAddr: '0x7070000000', endAddr: '0x7071200000', perms: 'r--p', path: '/data/app/track.obb' },
      ],
      memory: [
        { addr: '0x78a1004000', region: 'anon', type: 'f32', value: 1.0, label: 'Simulation Speed', aobHex: '3F 80 00 00 77 12 00 00 42 C8 00 00' },
        { addr: '0x78a1004018', region: 'anon', type: 'f32', value: 100.0, label: 'Nitro Gauge' },
        { addr: '0x78a1004020', region: 'anon', type: 'i32', value: 25000, label: 'Garage Credits' },
        { addr: '0x78b0022100', region: 'cpp_alloc', type: 'f32', value: 218.5, label: 'Top Speed (km/h)' },
      ],
    },
    {
      packageName: 'com.android.systemui',
      appName: 'Android System UI',
      pid: 2841,
      isSystem: true,
      badgeColor: '#64748B',
      shortCode: 'SY',
      speedAddr: '0x7010002000',
      regions: [
        { id: 'anon', bit: 1 << 0, label: 'Anonymous (A)', sizeBytes: 34 * 1024 * 1024, startAddr: '0x7010000000', endAddr: '0x7012200000', perms: 'rw-p', path: '[anon:libc_malloc]' },
        { id: 'java_heap', bit: 1 << 4, label: 'Java Heap (Jh)', sizeBytes: 28 * 1024 * 1024, startAddr: '0x12000000', endAddr: '0x13c00000', perms: 'rw-p', path: '[anon:dalvik-main space]' },
      ],
      memory: [
        { addr: '0x7010002000', region: 'anon', type: 'f32', value: 1.0, label: 'Animator Scale' },
        { addr: '0x12004210', region: 'java_heap', type: 'i32', value: 60, label: 'Refresh Rate Hz' },
      ],
    },
  ];
}

export function isRegionEnabled(mask: number, regionId: MemoryRegionId): boolean {
  const def = REGION_DEFS.find((r) => r.id === regionId);
  if (!def) return true;
  return (mask & def.bit) !== 0;
}

export function formatBytesMB(bytes: number): string {
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function formatValue(val: number, type: ValueType): string {
  if (
    type === 'f32' ||
    type === 'f64' ||
    type === 'FLOAT16' ||
    type === 'BIGDOUBLE' ||
    type === 'OBSCURED_FLOAT'
  ) {
    return Number.isInteger(val) ? val.toFixed(1) : Number(val.toFixed(3)).toString();
  }
  return Math.round(val).toString();
}

export function valuesMatch(a: number, b: number, type: ValueType): boolean {
  if (
    type === 'f32' ||
    type === 'f64' ||
    type === 'FLOAT16' ||
    type === 'BIGDOUBLE' ||
    type === 'OBSCURED_FLOAT'
  ) {
    return Math.abs(a - b) < 0.01;
  }
  return Math.round(a) === Math.round(b);
}

export function scanFirst(
  app: SimulatedApp,
  selectedTypes: ValueType[],
  regionMask: number,
  op: ScanOp,
  rawInput: string
): { candidates: ScanCandidate[]; message: string } {
  const activeTypes = selectedTypes.length > 0 ? selectedTypes : (['i32'] as ValueType[]);
  const targetNum = Number(rawInput);

  if (op === '?') {
    const cands: ScanCandidate[] = app.memory
      .filter((c) => isRegionEnabled(regionMask, c.region) && activeTypes.includes(c.type))
      .map((c) => ({
        addr: c.addr,
        type: c.type,
        lastValue: c.value,
        currentValue: c.value,
        region: c.region,
        label: c.label,
      }));
    const totalBytes = app.regions
      .filter((r) => isRegionEnabled(regionMask, r.id))
      .reduce((acc, r) => acc + r.sizeBytes, 0);
    return {
      candidates: cands,
      message: `Snapshot captured: ${formatBytesMB(totalBytes)} (${cands.length} tracked cells). Change values then run Next.`,
    };
  }

  if (rawInput.trim() === '' || Number.isNaN(targetNum)) {
    return { candidates: [], message: 'Enter a valid numeric value to scan.' };
  }

  const cands: ScanCandidate[] = app.memory
    .filter(
      (c) =>
        isRegionEnabled(regionMask, c.region) &&
        activeTypes.includes(c.type) &&
        valuesMatch(c.value, targetNum, c.type)
    )
    .map((c) => ({
      addr: c.addr,
      type: c.type,
      lastValue: c.value,
      currentValue: c.value,
      region: c.region,
      label: c.label,
    }));

  return {
    candidates: cands,
    message: `Found ${cands.length} match${cands.length === 1 ? '' : 'es'} across selected regions.`,
  };
}

export function scanNext(
  app: SimulatedApp,
  previous: ScanCandidate[],
  op: ScanOp,
  rawInput: string
): { candidates: ScanCandidate[]; message: string } {
  if (previous.length === 0) {
    return { candidates: [], message: 'No active scan candidates. Run New Scan first.' };
  }
  const targetNum = Number(rawInput);
  const memMap = new Map(app.memory.map((c) => [c.addr, c]));
  const next: ScanCandidate[] = [];

  for (const prev of previous) {
    const cell = memMap.get(prev.addr);
    if (!cell) continue;
    const cur = cell.value;
    let keep = false;
    switch (op) {
      case '=':
        if (rawInput.trim() === '' || Number.isNaN(targetNum)) {
          return { candidates: previous, message: 'Enter a numeric value for exact Next filter.' };
        }
        keep = valuesMatch(cur, targetNum, prev.type);
        break;
      case '!=':
        keep = !valuesMatch(cur, prev.lastValue, prev.type);
        break;
      case '==':
        keep = valuesMatch(cur, prev.lastValue, prev.type);
        break;
      case '>':
        keep = cur > prev.lastValue + 0.0001;
        break;
      case '<':
        keep = cur < prev.lastValue - 0.0001;
        break;
      case '?':
        keep = true;
        break;
    }
    if (keep) {
      next.push({
        ...prev,
        lastValue: cur,
        currentValue: cur,
      });
    }
  }

  return {
    candidates: next,
    message: `${next.length} candidate${next.length === 1 ? '' : 's'} remaining.`,
  };
}

export function scanAobPattern(
  app: SimulatedApp,
  pattern: string
): { addr: string; region: MemoryRegionId; bytes: string; label: string }[] {
  const tokens = pattern
    .trim()
    .toUpperCase()
    .split(/\s+/)
    .filter(Boolean);
  if (tokens.length === 0) return [];

  const matches: { addr: string; region: MemoryRegionId; bytes: string; label: string }[] = [];
  for (const cell of app.memory) {
    if (!cell.aobHex) continue;
    const cellBytes = cell.aobHex.toUpperCase().split(/\s+/);
    let ok = tokens.length <= cellBytes.length;
    for (let i = 0; i < tokens.length && ok; i++) {
      if (tokens[i] === '??' || tokens[i] === '?') continue;
      if (cellBytes[i] !== tokens[i]) ok = false;
    }
    if (ok) {
      matches.push({
        addr: cell.addr,
        region: cell.region,
        bytes: cell.aobHex,
        label: cell.label,
      });
    }
  }
  return matches;
}
