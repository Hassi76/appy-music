// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest';
import { isLate, startEasing, useEasing, worksLocally } from './easing';

describe('easing', () => {
  it('calls a computer slow only on a steady run of late frames', () => {
    expect(isLate(Array(60).fill(16.7))).toBe(false);
    expect(isLate([...Array(40).fill(16.7), ...Array(10).fill(200)])).toBe(false);
    expect(isLate(Array(30).fill(45))).toBe(true);
    expect(isLate([400])).toBe(false);
  });
  it('drops the blurs when asked, or when Auto found it slow, and Full keeps them', () => {
    const stop = startEasing();
    const now = () => document.documentElement.dataset.effects;
    expect(now()).toBe('full');
    useEasing.setState({ slow: true });
    expect(now()).toBe('light');
    useEasing.getState().setEffects('full');
    expect(now()).toBe('full');
    useEasing.getState().setEffects('light');
    expect(now()).toBe('light');
    stop();
  });
  it('knows which pages need no internet', () => {
    expect(['/downloads', '/settings/playback', '/settings'].every(worksLocally)).toBe(true);
    expect(['/home', '/import', '/downloadsx'].some(worksLocally)).toBe(false);
  });
});
