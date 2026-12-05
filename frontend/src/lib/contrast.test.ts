import { describe, expect, it } from 'vitest';
import { contrastRatio, linearToSrgb255, oklchToLinearSrgb, parseOklch, relativeLuminance, themeTokens } from './contrast';

const color = (value: string) => parseOklch(value)!;
const srgb = (value: string) => linearToSrgb255(oklchToLinearSrgb(color(value)));

describe('parseOklch', () => {
  it('reads L, C and H', () => {
    expect(parseOklch('oklch(0.52 0.2 262)')).toEqual({ l: 0.52, c: 0.2, h: 262 });
  });

  it('reads L as a percentage too', () => {
    expect(parseOklch('oklch(52% 0.2 262)')!.l).toBeCloseTo(0.52);
  });

  it('returns null for other color formats', () => {
    expect(parseOklch('#ffffff')).toBeNull();
    expect(parseOklch('var(--primary)')).toBeNull();
  });
});

describe('oklchToLinearSrgb', () => {
  it('turns white and black into white and black', () => {
    expect(srgb('oklch(1 0 0)')).toEqual([255, 255, 255]);
    expect(srgb('oklch(0 0 0)')).toEqual([0, 0, 0]);
  });

  it('matches known colors', () => {
    // CSS red, green and blue as converted by the CSS Color 4 spec's sample code
    expect(srgb('oklch(0.62796 0.25768 29.234)')).toEqual([255, 0, 0]);
    expect(srgb('oklch(0.51975 0.17686 142.495)')).toEqual([0, 128, 0]);
    expect(srgb('oklch(0.45201 0.31321 264.052)')).toEqual([0, 0, 255]);
    // a mid gray
    expect(srgb('oklch(0.59987 0 0)')).toEqual([128, 128, 128]);
  });

  it('clamps colors outside sRGB instead of returning values past 0-1', () => {
    for (const channel of oklchToLinearSrgb(color('oklch(0.7 0.4 150)'))) {
      expect(channel).toBeGreaterThanOrEqual(0);
      expect(channel).toBeLessThanOrEqual(1);
    }
  });
});

describe('contrastRatio', () => {
  it('is 21 for black on white and 1 for a color on itself', () => {
    expect(contrastRatio(color('oklch(0 0 0)'), color('oklch(1 0 0)'))).toBeCloseTo(21, 5);
    expect(contrastRatio(color('oklch(0.5 0.1 200)'), color('oklch(0.5 0.1 200)'))).toBeCloseTo(1, 5);
  });

  it('gives the same answer either way round', () => {
    const a = color('oklch(0.3 0.05 265)');
    const b = color('oklch(0.9 0.02 100)');
    expect(contrastRatio(a, b)).toBeCloseTo(contrastRatio(b, a), 10);
  });

  it('matches the WCAG value for #767676 on white (about 4.54)', () => {
    // #767676 is the usual "lightest gray that passes AA" example
    expect(contrastRatio(color('oklch(0.5657 0 0)'), color('oklch(1 0 0)'))).toBeCloseTo(4.54, 1);
    expect(relativeLuminance(color('oklch(1 0 0)'))).toBeCloseTo(1, 5);
  });
});

describe('themeTokens', () => {
  const css = `
:root {
  --background: oklch(0.9 0 0);
  /* --card: oklch(0 0 0); */
  --card: oklch(1 0 0);
}
.dark {
  --background: oklch(0.2 0 0);
}`;

  it('reads the custom properties of one rule', () => {
    expect(themeTokens(css, ':root')).toEqual({ background: 'oklch(0.9 0 0)', card: 'oklch(1 0 0)' });
    expect(themeTokens(css, '.dark')).toEqual({ background: 'oklch(0.2 0 0)' });
  });

  it('fails loudly when the rule is missing', () => {
    expect(() => themeTokens(css, '.light')).toThrow();
  });
});
