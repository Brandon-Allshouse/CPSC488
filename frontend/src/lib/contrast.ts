// WCAG contrast math for the theme colors in styles/index.css. Only the tests use it: they read the
// CSS, turn each oklch() token into sRGB and check the ratios, so a color change that makes text
// hard to read fails the build instead of reaching a projector.

export interface Oklch {
  l: number;
  c: number;
  h: number;
}

/** Reads "oklch(0.52 0.2 262)" (L as 0-1 or a percentage). Returns null for anything else. */
export function parseOklch(value: string): Oklch | null {
  const match = /^oklch\(\s*([\d.]+)(%?)\s+([\d.]+)\s+([\d.]+)\s*\)$/.exec(value.trim());
  if (!match) return null;
  const l = Number(match[1]) / (match[2] ? 100 : 1);
  return { l, c: Number(match[3]), h: Number(match[4]) };
}

/**
 * OKLCH to linear sRGB, each channel clamped to 0-1 (what a browser shows for a color outside
 * sRGB). Matrices from Björn Ottosson's OKLab definition.
 */
export function oklchToLinearSrgb({ l, c, h }: Oklch): [number, number, number] {
  const rad = (h * Math.PI) / 180;
  const a = c * Math.cos(rad);
  const b = c * Math.sin(rad);

  const l_ = (l + 0.3963377774 * a + 0.2158037573 * b) ** 3;
  const m_ = (l - 0.1055613458 * a - 0.0638541728 * b) ** 3;
  const s_ = (l - 0.0894841775 * a - 1.291485548 * b) ** 3;

  const rgb: [number, number, number] = [
    4.0767416621 * l_ - 3.3077115913 * m_ + 0.2309699292 * s_,
    -1.2684380046 * l_ + 2.6097574011 * m_ - 0.3413193965 * s_,
    -0.0041960863 * l_ - 0.7034186147 * m_ + 1.707614701 * s_,
  ];
  return rgb.map((v) => Math.min(1, Math.max(0, v))) as [number, number, number];
}

/** Linear sRGB to the usual 0-255 values, handy for checking against known colors. */
export function linearToSrgb255(rgb: [number, number, number]): [number, number, number] {
  return rgb.map((v) => Math.round(255 * (v <= 0.0031308 ? 12.92 * v : 1.055 * v ** (1 / 2.4) - 0.055))) as [
    number,
    number,
    number,
  ];
}

/** WCAG relative luminance (0 for black, 1 for white). */
export function relativeLuminance(color: Oklch): number {
  const [r, g, b] = oklchToLinearSrgb(color);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

/** WCAG contrast ratio, from 1 (same color) to 21 (black on white). Order doesn't matter. */
export function contrastRatio(a: Oklch, b: Oklch): number {
  const la = relativeLuminance(a);
  const lb = relativeLuminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/**
 * The custom properties set directly in one rule of a stylesheet, e.g. themeTokens(css, ':root')
 * gives { background: 'oklch(...)', ... }. Only handles the flat rules index.css uses.
 */
export function themeTokens(css: string, selector: string): Record<string, string> {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const block = new RegExp(`(?:^|\\n)${escaped}\\s*\\{([^}]*)\\}`).exec(css);
  if (!block) throw new Error(`No ${selector} rule found`);
  const tokens: Record<string, string> = {};
  // Drop comments first so a commented-out line can't count.
  for (const line of block[1].replace(/\/\*[\s\S]*?\*\//g, '').split(';')) {
    const match = /^\s*--([\w-]+)\s*:\s*(.+?)\s*$/.exec(line);
    if (match) tokens[match[1]] = match[2];
  }
  return tokens;
}
