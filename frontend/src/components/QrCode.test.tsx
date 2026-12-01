// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import QrCode from './QrCode';

afterEach(() => {
  cleanup();
});

describe('QrCode', () => {
  it('draws each run of dark squares as one rectangle, inside a 4-square margin', () => {
    render(<QrCode rows={['110', '011', '101']} label="QR code for your authenticator app" />);
    const svg = screen.getByRole('img', { name: 'QR code for your authenticator app' });
    expect(svg.getAttribute('viewBox')).toBe('0 0 11 11');
    const squares = Array.from(screen.getByTestId('qr-squares').querySelectorAll('rect')).map((r) => [
      r.getAttribute('x'),
      r.getAttribute('y'),
      r.getAttribute('width'),
    ]);
    expect(squares).toEqual([
      ['4', '4', '2'],
      ['5', '5', '2'],
      ['4', '6', '1'],
      ['6', '6', '1'],
    ]);
  });

  it('is black on a white background in any theme', () => {
    const { container } = render(<QrCode rows={['1']} label="QR code" />);
    expect(container.querySelector('svg > rect')!.getAttribute('fill')).toBe('#ffffff');
    expect(screen.getByTestId('qr-squares').getAttribute('fill')).toBe('#000000');
  });

  it('only ever draws squares, whatever the rows contain', () => {
    const { container } = render(<QrCode rows={['<script>1</script>']} label="QR code" />);
    expect(container.querySelector('script')).toBeNull();
    // only the '1' inside the text counts as a dark square
    expect(screen.getByTestId('qr-squares').querySelectorAll('rect')).toHaveLength(1);
  });
});
