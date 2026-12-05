import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { contrastRatio, parseOklch, themeTokens, type Oklch } from '../lib/contrast';

// Checks the real theme in index.css against WCAG 2.2 AA, in both themes. The professor's note was
// "too much white in light mode, too much dark in dark mode", so besides text contrast this also
// checks that cards, borders and fields stand apart from the page.
const css = readFileSync(fileURLToPath(new URL('./index.css', import.meta.url)), 'utf8');

// AA for normal text (1.4.3), and for borders, focus rings and other parts of a control (1.4.11).
const TEXT = 4.5;
const NON_TEXT = 3;

// [text, surface] pairs that appear in the app and must reach 4.5:1.
const TEXT_PAIRS: [string, string][] = [
  ['foreground', 'background'],
  ['foreground', 'header'],
  ['foreground', 'sidebar'],
  ['foreground', 'muted'],
  ['foreground', 'accent'],
  ['foreground', 'primary-soft'],
  ['card-foreground', 'card'],
  ['popover-foreground', 'popover'],
  ['secondary-foreground', 'secondary'],
  ['accent-foreground', 'accent'],
  ['muted-foreground', 'background'],
  ['muted-foreground', 'card'],
  ['muted-foreground', 'muted'],
  ['muted-foreground', 'sidebar'],
  ['muted-foreground', 'popover'],
  ['muted-foreground', 'primary-soft'],
  ['muted-foreground', 'secondary'],
  ['primary-foreground', 'primary'],
  ['primary', 'card'],
  ['primary', 'background'],
  ['primary', 'sidebar'],
  ['primary', 'primary-soft'],
  ['primary', 'accent'],
  ['destructive', 'card'],
  ['destructive', 'popover'],
  ['destructive', 'destructive-soft'],
  ['destructive-foreground', 'destructive'],
  ['success', 'card'],
  ['success', 'success-soft'],
];

// [part, surface] pairs that show where a control or focus is and must reach 3:1.
const NON_TEXT_PAIRS: [string, string][] = [
  ['input', 'card'],
  ['input', 'background'],
  ['ring', 'background'],
  ['ring', 'card'],
  ['ring', 'sidebar'],
  // the selected chip / liked button outline and the quiz answer outlines
  ['primary', 'card'],
  ['success', 'card'],
  ['destructive', 'card'],
];

function tokensOf(selector: string): Record<string, Oklch> {
  const tokens: Record<string, Oklch> = {};
  for (const [name, value] of Object.entries(themeTokens(css, selector))) {
    const parsed = parseOklch(value);
    if (parsed) tokens[name] = parsed;
  }
  return tokens;
}

describe.each([
  ['light', ':root'],
  ['dark', '.dark'],
])('the %s theme', (_name, selector) => {
  const tokens = tokensOf(selector);
  const ratio = (a: string, b: string) => {
    expect(tokens[a], `--${a} is missing or not oklch()`).toBeDefined();
    expect(tokens[b], `--${b} is missing or not oklch()`).toBeDefined();
    return contrastRatio(tokens[a], tokens[b]);
  };

  it.each(TEXT_PAIRS)('has readable %s text on %s (4.5:1)', (text, surface) => {
    expect(ratio(text, surface)).toBeGreaterThanOrEqual(TEXT);
  });

  it.each(NON_TEXT_PAIRS)('shows %s clearly against %s (3:1)', (part, surface) => {
    expect(ratio(part, surface)).toBeGreaterThanOrEqual(NON_TEXT);
  });

  it('keeps cards apart from the page', () => {
    // The old light theme had 1.04:1 here (white cards on near-white) and the old dark one 1.13:1.
    expect(ratio('card', 'background')).toBeGreaterThanOrEqual(1.15);
    expect(Math.abs(tokens.card.l - tokens.background.l)).toBeGreaterThanOrEqual(0.06);
  });

  it('draws borders you can see on cards and on the page', () => {
    expect(ratio('border', 'card')).toBeGreaterThanOrEqual(1.5);
    expect(ratio('border', 'background')).toBeGreaterThanOrEqual(1.3);
  });

  it('makes the header, sidebar, muted panels and selected fills differ from cards', () => {
    expect(ratio('header', 'background')).toBeGreaterThanOrEqual(1.1);
    expect(ratio('sidebar', 'background')).toBeGreaterThanOrEqual(1.04);
    expect(ratio('muted', 'card')).toBeGreaterThanOrEqual(1.1);
    expect(ratio('accent', 'card')).toBeGreaterThanOrEqual(1.2);
    expect(ratio('primary-soft', 'card')).toBeGreaterThanOrEqual(1.2);
    expect(ratio('success-soft', 'card')).toBeGreaterThanOrEqual(1.05);
    expect(ratio('destructive-soft', 'card')).toBeGreaterThanOrEqual(1.05);
  });

  it('gives the soft fills some color instead of plain gray', () => {
    for (const name of ['primary-soft', 'success-soft', 'destructive-soft', 'accent']) {
      expect(tokens[name].c, `--${name} chroma`).toBeGreaterThanOrEqual(0.03);
    }
  });
});

describe('the theme rules', () => {
  it('defines the same tokens in light and dark', () => {
    expect(Object.keys(tokensOf('.dark')).sort()).toEqual(Object.keys(tokensOf(':root')).sort());
  });

  it('makes every new token usable as a Tailwind color', () => {
    for (const name of ['header', 'sidebar', 'primary-soft', 'success-soft', 'destructive-soft', 'destructive-foreground']) {
      expect(css).toContain(`--color-${name}: var(--${name});`);
    }
  });
});
