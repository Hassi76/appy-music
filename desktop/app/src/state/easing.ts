import { create } from 'zustand';

/** Full keeps every effect, Light drops the blurs, and Auto starts full and goes light when this computer can't keep up. */
export type Effects = 'auto' | 'full' | 'light';

interface Easing {
  effects: Effects;
  /** What Auto has come to for this session. */
  slow: boolean;
  setEffects: (effects: Effects) => void;
  /** Only the songs saved on this computer: nothing from the internet is shown. */
  localOnly: boolean;
  setLocalOnly: (on: boolean) => void;
}

const EFFECTS_KEY = 'appy:effects';
const LOCAL_KEY = 'appy:local-only';

const saved = localStorage.getItem(EFFECTS_KEY);
export const useEasing = create<Easing>()((set) => ({
  effects: saved === 'full' || saved === 'light' ? saved : 'auto',
  slow: false,
  setEffects: (effects) => {
    localStorage.setItem(EFFECTS_KEY, effects);
    set({ effects, slow: false });
  },
  localOnly: localStorage.getItem(LOCAL_KEY) === '1',
  setLocalOnly: (localOnly) => {
    localStorage.setItem(LOCAL_KEY, localOnly ? '1' : '0');
    set({ localOnly });
  },
}));

const isLight = (s: Easing) => s.effects === 'light' || (s.effects === 'auto' && s.slow);

/** Pages that work without the internet. */
export const worksLocally = (path: string) => /^\/(downloads|settings)(\/|$)/.test(path);

/** Late when the usual gap between frames is over 28 ms, about 35 a second. */
export function isLate(gaps: number[]): boolean {
  const middle = [...gaps].sort((a, b) => a - b)[Math.floor(gaps.length / 2)];
  return gaps.length >= 20 && middle! > 28;
}

const EVERY = 15_000;
const LOOK = 1_500;

/** Puts the setting on the page, and has Auto look at the frames for a moment now and then. Three late looks in a row decide. */
export function startEasing(): () => void {
  const apply = (s: Easing) => {
    document.documentElement.dataset.effects = isLight(s) ? 'light' : 'full';
  };
  apply(useEasing.getState());
  const stop = useEasing.subscribe(apply);
  let late = 0;
  let frame = 0;
  const timer = setInterval(() => {
    const { effects, slow } = useEasing.getState();
    if (effects !== 'auto' || slow || document.hidden || !document.hasFocus()) return void (late = 0);
    const gaps: number[] = [];
    const from = performance.now();
    let last = from;
    const step = (now: number) => {
      gaps.push(now - last);
      last = now;
      if (now - from < LOOK) frame = requestAnimationFrame(step);
      else if ((late = isLate(gaps) ? late + 1 : 0) >= 3) useEasing.setState({ slow: true });
    };
    frame = requestAnimationFrame(step);
  }, EVERY);
  return () => {
    stop();
    clearInterval(timer);
    cancelAnimationFrame(frame);
  };
}
