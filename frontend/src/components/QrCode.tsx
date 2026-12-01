import type { ReactElement } from 'react';

interface Props {
  /** One string per row from the backend, '1' for a dark square. */
  rows: string[];
  /** What the code is, for screen readers. */
  label: string;
}

// QR readers need a light border four squares wide around the code.
const MARGIN = 4;

/**
 * Draws a QR code as SVG squares. The backend does the encoding (ZXing), so no QR package is
 * needed here, and since it's plain SVG elements there's no image or HTML string to inject.
 * Always black on white, whatever the theme, because that's what phone cameras read best.
 */
export default function QrCode({ rows, label }: Props) {
  const size = rows.length + MARGIN * 2;
  const squares: ReactElement[] = [];
  // Each run of dark squares in a row is one rectangle, which keeps the SVG small.
  for (let y = 0; y < rows.length; y++) {
    const row = rows[y];
    let x = 0;
    while (x < row.length) {
      if (row[x] !== '1') {
        x++;
        continue;
      }
      let end = x;
      while (end < row.length && row[end] === '1') end++;
      squares.push(<rect key={`${y}-${x}`} x={x + MARGIN} y={y + MARGIN} width={end - x} height={1} />);
      x = end;
    }
  }
  return (
    <svg
      role="img"
      aria-label={label}
      viewBox={`0 0 ${size} ${size}`}
      shapeRendering="crispEdges"
      className="size-48 rounded-md border"
    >
      <rect width={size} height={size} fill="#ffffff" />
      <g fill="#000000" data-testid="qr-squares">
        {squares}
      </g>
    </svg>
  );
}
