// @vitest-environment jsdom
import { useState } from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import FlipCard from './FlipCard';

// A card that keeps its own flipped state, like the panels that use it.
function Card() {
  const [flipped, setFlipped] = useState(false);
  return <FlipCard front="Chlorophyll" back="The green pigment that absorbs light." flipped={flipped} onFlip={() => setFlipped((v) => !v)} label="Card 1 of 6" />;
}

// Pretends the system's "reduce motion" setting is on or off (jsdom has no matchMedia).
function fakeMotionSetting(reduce: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({ matches: reduce && query === '(prefers-reduced-motion: reduce)' }));
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('FlipCard', () => {
  it('shows the front first and names it for screen readers', () => {
    render(<Card />);
    const card = screen.getByRole('button', { name: /Card 1 of 6\. Front: Chlorophyll/ });
    expect(card.getAttribute('aria-pressed')).toBe('false');
  });

  it('turns over on click and announces the back', () => {
    render(<Card />);
    fireEvent.click(screen.getByRole('button'));
    const card = screen.getByRole('button', { name: /Back: The green pigment/ });
    expect(card.getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByText('Back: The green pigment that absorbs light.', { selector: '[aria-live]' })).toBeTruthy();
    fireEvent.click(card);
    expect(screen.getByRole('button', { name: /Front: Chlorophyll/ })).toBeTruthy();
  });

  it('is a real button, so Space and Enter flip it from the keyboard', () => {
    render(<Card />);
    const card = screen.getByRole('button');
    expect(card.tagName).toBe('BUTTON');
    expect(card.getAttribute('type')).toBe('button');
  });

  it('turns in 3D normally, with only the side on screen given to screen readers', () => {
    fakeMotionSetting(false);
    const { container } = render(<Card />);
    expect(container.querySelector('[class*="rotateY"]')).toBeTruthy();
  });

  it('just swaps the side when motion is reduced', () => {
    fakeMotionSetting(true);
    const { container } = render(<Card />);
    expect(container.querySelector('[class*="rotateY"]')).toBeNull();
    expect(screen.getByText('Chlorophyll')).toBeTruthy();
    expect(screen.queryByText('The green pigment that absorbs light.', { selector: 'span' })).toBeNull();
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('The green pigment that absorbs light.', { selector: 'span' })).toBeTruthy();
  });

  it('shows model text as plain text, never as HTML', () => {
    render(<FlipCard front="<b>bold</b>" back="<img src=x onerror=alert(1)>" flipped={false} onFlip={() => {}} />);
    expect(screen.getByText('<b>bold</b>', { selector: 'span' })).toBeTruthy();
    expect(document.querySelector('img')).toBeNull();
  });
});
